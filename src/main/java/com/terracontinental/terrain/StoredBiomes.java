package com.terracontinental.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/**
 * Biome lookups for Biomes We've Gone's two terrain passes (Crag Gardens, Basalt Barrera) that read
 * the biomes the chunks already hold.
 *
 * <p>BWG looks every column's biome up again with the biome source and the plain climate sampler,
 * past the per-chunk caches that make biome sampling cheap during generation. On this terrain a
 * plain climate sample costs milliseconds (the offset spline, the giants), so at 256 columns a
 * chunk the two passes took 78% of the generation threads' time (pregen profile, 2026-11-28).</p>
 *
 * <p>The answer is the same: the same fuzzy zoom ({@link BiomeManager} with the level's zoom seed)
 * over the same cells, each read from the chunk (or its generated neighbour in the region) that
 * stored it from the same biome source. Only a cell in no available chunk falls back to BWG's own
 * lookup.</p>
 */
public final class StoredBiomes {
    private static final java.util.concurrent.atomic.AtomicLong CHECKED = new java.util.concurrent.atomic.AtomicLong(),
            MISMATCHED = new java.util.concurrent.atomic.AtomicLong(), FALLBACKS = new java.util.concurrent.atomic.AtomicLong();

    /**
     * The generation region this thread built last. BWG's Crag Gardens pass isn't handed the
     * region, but it runs on the thread that just built it, so its neighbours are read from there.
     * Weak, so a region is never kept past its use.
     */
    private static final ThreadLocal<java.lang.ref.WeakReference<WorldGenRegion>> LAST_REGION = new ThreadLocal<>();

    public static void regionBuilt(WorldGenRegion r) {
        LAST_REGION.set(new java.lang.ref.WeakReference<>(r));
    }

    private StoredBiomes() {
    }

    public static boolean enabled() {
        return !"false".equals(System.getProperty("terra_continental.bench.storedBiomes"));
    }

    private static final boolean VERIFY = Boolean.getBoolean("terra_continental.bench.verifyBiomes");

    /** In verify mode (a bench run), checks a stored answer against the original lookup. */
    public static <T> void verify(String path, Object where, T stored, java.util.function.Supplier<T> original) {
        if (!VERIFY) return;
        long n = CHECKED.incrementAndGet();
        T o = original.get();
        if (!o.equals(stored)) {
            long m = MISMATCHED.incrementAndGet();
            if (m <= 60) com.mojang.logging.LogUtils.getLogger().warn("[stored-biomes] mismatch in {} at {}: stored {} vs {}",
                    path, where, name(stored), name(o));
        }
        if (n % 100000 == 0) com.mojang.logging.LogUtils.getLogger().info("[stored-biomes] checked {}, mismatched {}, fell back {}",
                n, MISMATCHED.get(), FALLBACKS.get());
    }

    private static String name(Object o) {
        return o instanceof Holder<?> h ? h.getRegisteredName() : String.valueOf(o);
    }

    /**
     * The biome a chunk stored for this cell, or null where it can't answer for the biome source:
     * a chunk clamps heights to its own range, the source doesn't, so cells above or below the
     * world (the zoom's blur reaches one cell past it) go to the source.
     */
    @Nullable
    static Holder<Biome> stored(ChunkAccess c, int qx, int qy, int qz) {
        int lo = QuartPos.fromBlock(c.getMinBuildHeight()), hi = QuartPos.fromBlock(c.getMaxBuildHeight() - 1);
        return qy < lo || qy > hi ? null : c.getNoiseBiome(qx, qy, qz);
    }

    /** The stored cell (qx, qy, qz): from {@code own} when it's in that chunk, else from the region. */
    @Nullable
    private static Holder<Biome> cell(@Nullable ChunkAccess own, @Nullable WorldGenRegion region, int qx, int qy, int qz) {
        int cx = QuartPos.toSection(qx), cz = QuartPos.toSection(qz);
        ChunkAccess c = own != null && own.getPos().x == cx && own.getPos().z == cz ? own
                : region == null ? null : withBiomes(region, cx, cz);
        return c == null ? null : stored(c, qx, qy, qz);
    }

    private static final int[][] NEIGHBOURS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /**
     * The stored biome of a cell inside a biome, or null on a biome's edge (or where a neighbour
     * isn't available). On an edge the biome source can land on the neighbouring biome where the
     * stored one didn't: the chunk's biomes were filled through generation's cached climate
     * functions, and right at a climate boundary a rounding difference picks the other side
     * (verify run, 2026-11-28: 16 columns in 1.5M lookups, every one on an edge). Edge cells,
     * about 1% of them, go to the biome source as before.
     */
    @Nullable
    public static Holder<Biome> interior(@Nullable ChunkAccess own, @Nullable WorldGenRegion region, int qx, int qy, int qz) {
        Holder<Biome> h = cell(own, region, qx, qy, qz);
        if (h == null) return null;
        for (int[] d : NEIGHBOURS) {
            Holder<Biome> n = cell(own, region, qx + d[0], qy + d[1], qz + d[2]);
            if (n == null || !n.equals(h)) return null;
        }
        return h;
    }

    /**
     * The region's chunk at (cx, cz) if the region guarantees it holds its biomes, else null.
     * {@link WorldGenRegion#getChunk(int, int, ChunkStatus, boolean)} throws for a chunk the step
     * doesn't depend on (whatever its last argument says), so ask only where the step's
     * dependencies promise BIOMES. A throw that slips through would kill the chunk's generation
     * and stall everything waiting on it (pregen benchmark, 2026-11-28).
     */
    @Nullable
    static ChunkAccess withBiomes(WorldGenRegion region, int cx, int cz) {
        var deps = ((com.terracontinental.mixin.terrain.WorldGenRegionAccessor) region).terra_continental$generatingStep()
                .directDependencies();
        int d = region.getCenter().getChessboardDistance(cx, cz);
        if (d >= deps.size() || !ChunkStatus.BIOMES.isOrBefore(deps.get(d))) return null;
        try {
            return region.getChunk(cx, cz, ChunkStatus.BIOMES, false);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A noise-biome source reading the region's stored biomes, falling back to {@code raw}. */
    public static BiomeManager.NoiseBiomeSource source(WorldGenRegion region, BiomeManager.NoiseBiomeSource raw) {
        if (!enabled()) return raw;
        return (qx, qy, qz) -> {
            Holder<Biome> h = interior(null, region, qx, qy, qz);
            if (h == null) {
                FALLBACKS.incrementAndGet();
                return raw.getNoiseBiome(qx, qy, qz);
            }
            verify("carver cell", qx + "," + qy + "," + qz, h, () -> raw.getNoiseBiome(qx, qy, qz));
            return h;
        };
    }

    public static Function<BlockPos, Holder<Biome>> lookup(Function<BlockPos, Holder<Biome>> original, ChunkAccess chunk,
                                                           @Nullable WorldGenRegion region, long seed) {
        if (!enabled()) return original;
        if (region == null) {
            var ref = LAST_REGION.get();
            WorldGenRegion last = ref == null ? null : ref.get();
            if (last != null && last.getCenter().equals(chunk.getPos())) region = last;
        }
        WorldGenRegion reg = region;
        boolean[] fellBack = new boolean[1];
        BiomeManager.NoiseBiomeSource source = (qx, qy, qz) -> {
            Holder<Biome> h = interior(chunk, reg, qx, qy, qz);
            if (h == null) fellBack[0] = true;
            return h;
        };
        BiomeManager zoom = new BiomeManager(source, BiomeManager.obfuscateSeed(seed));
        return pos -> {
            fellBack[0] = false;
            Holder<Biome> h = zoom.getBiome(pos);
            if (fellBack[0] || h == null) {
                FALLBACKS.incrementAndGet();
                return original.apply(pos);
            }
            verify("bwg column", pos.immutable(), h, () -> original.apply(pos));
            return h;
        };
    }
}
