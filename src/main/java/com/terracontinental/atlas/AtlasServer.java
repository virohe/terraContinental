package com.terracontinental.atlas;

import com.mojang.logging.LogUtils;
import com.terracontinental.config.TerraConfig;
import com.terracontinental.plan.WorldPlan;
import net.minecraft.ChatFormatting;
import net.minecraft.core.QuartPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

/**
 * The server side of the World Atlas book (user, 2026-11-28): opening it, answering the open
 * book's polls and buttons ({@link AtlasStatus.Action}), each continent's finer map page, its
 * tallest peak, the Terra Towns settlements, and the atlas on a lectern.
 *
 * <p>Pregens started here say nothing in chat: the book's status page is where they show.</p>
 */
public final class AtlasServer {
    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * Detail pages stay under this many points (~600 KB raw, a few hundred KB sent). Sinnoh's
     * 271k points took 19.5 s while a world was loading (smoke test, 2026-11-28), so a page is
     * drawn once per world and kept in its data folder.
     */
    private static final int DETAIL_POINTS = 200_000;
    private static final int PAGE_VERSION = 1;
    /** Sea shown round a continent on its page, in blocks. */
    private static final int DETAIL_PAD = 2048;
    /** Ground this far from sea level is land or sea by its height alone; nearer, the biome decides. */
    private static final int COAST_DOUBT = 24;

    private static final Map<String, CompletableFuture<ContinentDetailPayload>> DETAIL = new ConcurrentHashMap<>();
    private static final Map<Long, List<int[]>> PEAKS = new ConcurrentHashMap<>();
    private static volatile long detailSeed;

    private AtlasServer() {
    }

    // -- opening ----------------------------------------------------------------------------------

    /** Sends the atlas to an admin's screen (building it first if this world has none yet). */
    public static void open(ServerPlayer sp) {
        MinecraftServer server = sp.getServer();
        if (server == null) return;
        if (!sp.hasPermissions(2)) {
            sp.displayClientMessage(Component.literal("Only an admin can read the World Atlas")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        ServerLevel level = server.overworld();
        if (ContinentAtlas.ifReady(level) == null) {
            sp.displayClientMessage(Component.literal("Charting the world... (about 15 s)")
                    .withStyle(ChatFormatting.GRAY), true);
        }
        List<Object[]> towns = TownsHook.settlements(level);
        AtlasStatus status = AtlasStatus.of(server, "");
        ContinentAtlas.get(level).thenApplyAsync(atlas -> {
            List<WorldMapPayload.Village> villages = new ArrayList<>();
            for (Object[] r : towns) {
                int x = (Integer) r[1], z = (Integer) r[2];
                ContinentAtlas.Continent c = atlas.continentAt(x, z);
                villages.add(new WorldMapPayload.Village((String) r[0], x, z, (String) r[3], (Boolean) r[4],
                        (Boolean) r[5], c == null ? -1 : c.id()));
            }
            return WorldMapPayload.of(atlas, border(), peaks(level, atlas), villages, status);
        }, net.minecraft.Util.backgroundExecutor()).whenCompleteAsync((payload, err) -> {
            if (err != null) {
                LOGGER.error("[atlas] couldn't draw the World Atlas", err);
                sp.displayClientMessage(Component.literal("The World Atlas couldn't be drawn: " + err.getMessage())
                        .withStyle(ChatFormatting.RED), true);
                return;
            }
            if (!sp.hasDisconnected()) PacketDistributor.sendToPlayer(sp, payload);
            // Start the page the reader will most likely turn to: the continent they're on.
            ContinentAtlas a = ContinentAtlas.ifReady(level);
            ContinentAtlas.Continent here = a == null ? null : a.continentAt(sp.getBlockX(), sp.getBlockZ());
            if (here != null) detail(level, here.key());
        }, server);
    }

    private static int border() {
        try {
            if (TerraConfig.SPEC.isLoaded()) return TerraConfig.BORDER_RADIUS.get();
        } catch (Throwable ignored) {
        }
        return 150_000;
    }

    // -- the open book's requests ------------------------------------------------------------------

    public static void handle(AtlasStatus.Action a, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer sp) || !sp.hasPermissions(2)) return;
        MinecraftServer server = sp.getServer();
        if (server == null) return;
        ServerLevel level = server.overworld();
        PregenJob job = PregenJob.active();
        switch (a.action()) {
            case "detail" -> {
                detail(level, a.arg()).whenCompleteAsync((p, err) -> {
                    if (err != null) LOGGER.warn("[atlas] couldn't draw {}'s page: {}", a.arg(), err.toString());
                    else if (p != null && !sp.hasDisconnected()) PacketDistributor.sendToPlayer(sp, p);
                }, server);
                return;
            }
            case "start" -> {
                start(server, level, sp, a.arg());
                return;
            }
            case "pause" -> {
                if (job != null) job.setPaused(true);
            }
            case "resume" -> {
                if (job != null) job.setPaused(false);
            }
            case "cancel" -> {
                if (job != null) job.cancel();
            }
            default -> {
            }
        }
        sendStatus(sp, "");
    }

    static void sendStatus(ServerPlayer sp, String message) {
        if (!sp.hasDisconnected()) {
            PacketDistributor.sendToPlayer(sp, new AtlasStatus.Payload(AtlasStatus.of(sp.server, message)));
        }
    }

    private static void start(MinecraftServer server, ServerLevel level, ServerPlayer sp, String key) {
        if (PregenJob.active() != null) {
            sendStatus(sp, "Another pregen is running");
            return;
        }
        ContinentAtlas.get(level).thenApplyAsync(atlas -> {
            ContinentAtlas.Continent c = atlas.byKey(key);
            if (c == null) throw new IllegalArgumentException("No continent called " + key);
            return PregenMask.build(level, atlas, c);
        }, net.minecraft.Util.backgroundExecutor()).whenCompleteAsync((mask, err) -> {
            if (err != null) {
                Throwable t = err.getCause() != null ? err.getCause() : err;
                LOGGER.warn("[pregen] couldn't start from the atlas: {}", t.toString());
                sendStatus(sp, "Couldn't start: " + t.getMessage());
                return;
            }
            if (PregenJob.active() != null) {
                sendStatus(sp, "Another pregen is running");
                return;
            }
            PregenJob.start(server, level, mask, true, com.terracontinental.commands.ContinentsCommand.defaultInFlight());
            sendStatus(sp, "");
        }, server);
        sendStatus(sp, "Drawing the pregen border...");
    }

    // -- a continent's page -----------------------------------------------------------------------

    /** The continent's finer map, built once per world and kept in memory. */
    static CompletableFuture<ContinentDetailPayload> detail(ServerLevel level, String key) {
        if (detailSeed != level.getSeed()) {
            DETAIL.clear();
            detailSeed = level.getSeed();
        }
        return DETAIL.computeIfAbsent(key, k -> ContinentAtlas.get(level).thenApplyAsync(atlas -> {
            ContinentAtlas.Continent c = atlas.byKey(k);
            if (c == null) return null;
            MinecraftServer server = level.getServer();
            long fp = com.terracontinental.plan.WorldCache.fingerprint(server, level.getSeed());
            java.nio.file.Path file = com.terracontinental.plan.WorldCache.file(server, "atlas_page_" + k + ".dat");
            ContinentDetailPayload saved = com.terracontinental.plan.WorldCache.read(file, PAGE_VERSION, fp,
                    in -> new ContinentDetailPayload(k, in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(),
                            in.readNBytes(in.readInt())));
            if (saved != null) return saved;
            long t0 = System.nanoTime();
            int w = c.maxX() - c.minX() + 2 * DETAIL_PAD, h = c.maxZ() - c.minZ() + 2 * DETAIL_PAD;
            int step = 32;
            while ((long) (w / step + 1) * (h / step + 1) > DETAIL_POINTS) step += 16;
            int ox = Math.floorDiv(c.minX() - DETAIL_PAD, step) * step, oz = Math.floorDiv(c.minZ() - DETAIL_PAD, step) * step;
            int nx = w / step + 1, nz = h / step + 1, st = step;
            var gen = level.getChunkSource().getGenerator();
            BiomeSource bs = gen.getBiomeSource();
            Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
            int sea = gen.getSeaLevel();
            DensityFunction ground = WorldPlan.groundFunction(level);
            short[] height = new short[nx * nz];
            byte[] owner = new byte[nx * nz];
            IntStream.range(0, nx * nz).parallel().forEach(i -> {
                int x = ox + (i % nx) * st, z = oz + (i / nx) * st;
                double d = ground.compute(new DensityFunction.SinglePointContext(x, 0, z));
                height[i] = (short) Math.max(-2000, Math.min(4000, Math.round(128.0 * d)));
                // The biome test (the atlas's own) costs far more than the height: only near the
                // waterline does the height leave land or sea in doubt.
                boolean land = Math.abs(height[i] - sea) > COAST_DOUBT ? height[i] > sea
                        : !WorldPlan.isOcean(bs.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea),
                        QuartPos.fromBlock(z), sampler));
                owner[i] = (byte) (!land ? 0 : ownedBy(atlas, x, z, c.id()) ? 1 : 2);
            });
            LOGGER.info("[atlas] {}'s page: {} x {} points at {} blocks in {} ms", c.name(), nx, nz, st,
                    (System.nanoTime() - t0) / 1_000_000L);
            ContinentDetailPayload p = ContinentDetailPayload.pack(k, ox, oz, st, nx, nz, height, owner);
            com.terracontinental.plan.WorldCache.write(file, PAGE_VERSION, fp, out -> {
                out.writeInt(p.ox());
                out.writeInt(p.oz());
                out.writeInt(p.step());
                out.writeInt(p.nx());
                out.writeInt(p.nz());
                out.writeInt(p.packed().length);
                out.write(p.packed());
            });
            return p;
        }, net.minecraft.Util.backgroundExecutor()));
    }

    /** Fine land counts as the continent's if its atlas point, or one beside it, is the continent's. */
    private static boolean ownedBy(ContinentAtlas a, int x, int z, int continent) {
        int s = ContinentAtlas.STEP;
        for (int[] d : new int[][]{{0, 0}, {s, 0}, {-s, 0}, {0, s}, {0, -s}}) {
            int i = a.index(x + d[0], z + d[1]);
            if (i < 0 || a.label[i] == 0) continue;
            int c = a.componentContinent[a.label[i] - 1];
            if (d[0] == 0 && d[1] == 0) return c == continent;
            if (c == continent) return true;
        }
        return false;
    }

    // -- tallest peaks ----------------------------------------------------------------------------

    /**
     * {x, z, y} of each continent's highest ground: the atlas's highest points, refined on 64- and
     * 8-block grids round each with the same ground estimate the atlas uses (within a few blocks).
     */
    static List<int[]> peaks(ServerLevel level, ContinentAtlas atlas) {
        return PEAKS.computeIfAbsent(atlas.seed, s -> {
            DensityFunction ground = WorldPlan.groundFunction(level);
            List<int[]> out = new ArrayList<>();
            for (ContinentAtlas.Continent c : atlas.continents) {
                List<Integer> cells = new ArrayList<>();
                for (int i = 0; i < atlas.label.length; i++) {
                    if (atlas.label[i] > 0 && atlas.componentContinent[atlas.label[i] - 1] == c.id()) cells.add(i);
                }
                cells.sort((p, q) -> Short.compare(atlas.height[q], atlas.height[p]));
                int[] best = {c.centerX(), c.centerZ(), Integer.MIN_VALUE};
                for (int k = 0; k < Math.min(6, cells.size()); k++) {
                    int[] p = refine(ground, atlas.blockX(cells.get(k)), atlas.blockZ(cells.get(k)), 64, 8);
                    p = refine(ground, p[0], p[1], 8, 8);
                    if (p[2] > best[2]) best = p;
                }
                out.add(best);
            }
            return out;
        });
    }

    private static int[] refine(DensityFunction ground, int cx, int cz, int step, int reach) {
        int[] best = {cx, cz, Integer.MIN_VALUE};
        for (int dz = -reach; dz <= reach; dz++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int x = cx + dx * step, z = cz + dz * step;
                int y = (int) Math.round(128.0 * ground.compute(new DensityFunction.SinglePointContext(x, 0, z)));
                if (y > best[2]) best = new int[]{x, z, y};
            }
        }
        return best;
    }

    // -- on a lectern -----------------------------------------------------------------------------

    /**
     * A lectern holding the atlas opens the atlas, not the vanilla book reader (which would show
     * blank pages). Sneak with an empty hand to take it back.
     */
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        BlockState state = e.getLevel().getBlockState(e.getPos());
        if (!(state.getBlock() instanceof LecternBlock) || !state.getValue(LecternBlock.HAS_BOOK)) return;
        if (!(e.getLevel().getBlockEntity(e.getPos()) instanceof LecternBlockEntity lectern)
                || !(lectern.getBook().getItem() instanceof WorldAtlasItem)) return;
        e.setCanceled(true);
        e.setCancellationResult(InteractionResult.SUCCESS);
        if (e.getLevel().isClientSide || e.getHand() != InteractionHand.MAIN_HAND
                || !(e.getEntity() instanceof ServerPlayer sp)) return;
        if (sp.isSecondaryUseActive() && sp.getMainHandItem().isEmpty()) {
            if (!sp.mayBuild()) return;
            ItemStack book = lectern.getBook().copy();
            lectern.setBook(ItemStack.EMPTY);
            LecternBlock.resetBookState(sp, e.getLevel(), e.getPos(), state, false);
            if (!sp.getInventory().add(book)) sp.drop(book, false);
            return;
        }
        e.getLevel().playSound(null, e.getPos(), SoundEvents.BOOK_PAGE_TURN, SoundSource.BLOCKS, 1f, 1f);
        open(sp);
    }

    /** Terra Towns' settlements, through its {@code AtlasHook}; empty without Terra Towns. */
    static final class TownsHook {
        private static final MethodHandle SETTLEMENTS;

        static {
            MethodHandle h = null;
            if (net.neoforged.fml.ModList.get().isLoaded("terra_towns")) {
                try {
                    h = MethodHandles.publicLookup().findStatic(Class.forName("com.terraTowns.integration.AtlasHook"),
                            "settlements", MethodType.methodType(List.class, ServerLevel.class));
                } catch (ReflectiveOperationException e) {
                    LOGGER.info("[atlas] this Terra Towns has no AtlasHook; the atlas shows no villages");
                }
            }
            SETTLEMENTS = h;
        }

        @SuppressWarnings("unchecked")
        static List<Object[]> settlements(ServerLevel level) {
            if (SETTLEMENTS == null) return List.of();
            try {
                return (List<Object[]>) SETTLEMENTS.invokeExact(level);
            } catch (Throwable t) {
                LOGGER.warn("[atlas] couldn't read Terra Towns' settlements: {}", t.toString());
                return List.of();
            }
        }
    }
}
