package com.terracontinental.client;

import com.mojang.logging.LogUtils;
import com.terracontinental.atlas.WorldAtlasItem;
import com.terracontinental.client.maps.MapReveal;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * A self-driving client check for the map features (dev only: {@code -Dterra_continental.smoke=<world>},
 * the {@code smokeClient} Gradle run). Opens the world, flies up, lets the reveal sketch, opens
 * Xaero's map, the World Atlas and JourneyMap, takes a screenshot of each into
 * {@code run-smoke/screenshots/}, logs what it found ("[smoke]") and quits. Written because the
 * features need a real client and nobody was at the keyboard to drive one (2026-11-16).
 */
public final class SmokeTest {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static String world;
    private static boolean opened;
    private static int t = -1;
    private static int waited;

    private SmokeTest() {
    }

    public static void init() {
        world = System.getProperty("terra_continental.smoke");
        if (world == null || world.isEmpty()) return;
        LOGGER.info("[smoke] client smoke test for world '{}'", world);
        NeoForge.EVENT_BUS.addListener(SmokeTest::onScreen);
        NeoForge.EVENT_BUS.addListener(SmokeTest::onTick);
        if (world.startsWith("new:")) NeoForge.EVENT_BUS.addListener(SmokeTest::onLoadingRender);
    }

    // -- new-world mode (-Dterra_continental.smoke=new:<name>) ----------------------------------
    // Creates a world on the pack's default world type and screenshots the loading screen every
    // two seconds, logging each stage picture as it comes up, then halts once the world plan's map
    // has been up a while: the TI-106 loading pictures, which only a new world shows.

    private static long lastShot;
    private static int shots;
    private static String lastTitle;
    private static long mapSince = -1;

    private static void createWorld(Minecraft mc, String name) {
        var settings = new net.minecraft.world.level.LevelSettings(name, net.minecraft.world.level.GameType.CREATIVE, false,
                net.minecraft.world.Difficulty.PEACEFUL, true, new net.minecraft.world.level.GameRules(),
                net.minecraft.world.level.WorldDataConfiguration.DEFAULT);
        String preset = System.getProperty("terra_continental.smokePreset", "terra_continental:large_biomes");
        var options = new net.minecraft.world.level.levelgen.WorldOptions(
                net.minecraft.world.level.levelgen.WorldOptions.randomSeed(), true, false);
        mc.createWorldOpenFlows().createFreshLevel(name, settings, options, ra -> ra
                .registryOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                .getHolderOrThrow(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.WORLD_PRESET,
                        net.minecraft.resources.ResourceLocation.parse(preset)))
                .value().createWorldDimensions(), mc.screen);
    }

    private static void onLoadingRender(ScreenEvent.Render.Post e) {
        if (!(e.getScreen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen)) return;
        Minecraft mc = Minecraft.getInstance();
        long now = net.minecraft.Util.getMillis();
        String title = StageRenderer.title();
        if (title != null && !title.equals(lastTitle)) {
            LOGGER.info("[smoke] loading stage: {} ({} stages posted)", title,
                    com.terracontinental.plan.LoadingStatus.stages().size());
            lastTitle = title;
        }
        boolean map = StageRenderer.over();
        if (map && mapSince < 0) {
            mapSince = now;
            LOGGER.info("[smoke] the world plan's map took over");
        }
        if (now - lastShot >= 2000 && shots < 80) {
            lastShot = now;
            String file = String.format("smoke-load-%02d.png", shots++);
            net.minecraft.client.Screenshot.grab(mc.gameDirectory, file, mc.getMainRenderTarget(), msg -> {});
        }
        if (mapSince >= 0 && now - mapSince > 20_000) {
            LOGGER.info("[smoke] done: {} screenshots", shots);
            Runtime.getRuntime().halt(0);
        }
    }

    private static void onScreen(ScreenEvent.Opening e) {
        if (!opened && e.getNewScreen() instanceof TitleScreen) {
            opened = true;
            Minecraft mc = Minecraft.getInstance();
            if (world.startsWith("new:")) {
                mc.execute(() -> createWorld(mc, world.substring(4)));
                return;
            }
            mc.execute(() -> mc.createWorldOpenFlows().openWorld(world, () -> {
                LOGGER.error("[smoke] couldn't open world {}", world);
                mc.stop();
            }));
        } else if (opened && t < 0 && e.getNewScreen() != null) {
            LOGGER.info("[smoke] screen while loading: {}", e.getNewScreen().getClass().getName());
        }
    }

    private static void onTick(ClientTickEvent.Post e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        t++;
        try {
            // Distant Horizons' work in hand every 10 s: a pregenerated world should open with none.
            if (t % 200 == 1 && net.neoforged.fml.ModList.get().isLoaded("distanthorizons")) {
                LOGGER.info("[smoke] t={} distant horizons work: {}", t, com.terracontinental.atlas.DhWork.snapshot());
            }
            step(mc);
        } catch (Throwable ex) {
            LOGGER.error("[smoke] step at t={} failed", t, ex);
        }
    }

    private static void step(Minecraft mc) {
        if ("pregen".equals(System.getProperty("terra_continental.smokeMode"))) {
            PregenBench.step(mc, t);
            return;
        }
        if ("admin-atlas".equals(System.getProperty("terra_continental.smokeMode"))) {
            try {
                adminAtlasStep(mc);
            } finally {
                t++; // this mode steps t twice a tick; a step that throws must keep that parity
            }
            return;
        }
        if ("atlas".equals(System.getProperty("terra_continental.smokeMode"))) {
            atlasStep(mc);
            return;
        }
        switch (t) {
            case 0 -> {
                LOGGER.info("[smoke] in world at {}", mc.player.blockPosition());
                // A world made on a server has cheats off: make the player an admin for the checks.
                var server = mc.getSingleplayerServer();
                if (server != null) server.execute(() -> server.getPlayerList().getPlayers()
                        .forEach(sp -> server.getPlayerList().op(sp.getGameProfile())));
            }
            case 200 -> {
                LOGGER.info("[smoke] xaero using world save: {}", xaeroUsingWorldSave());
                command(mc, "gamemode spectator @s");
                command(mc, "time set noon");
                command(mc, "gamerule doDaylightCycle false");
                // Over the land with LODs (terra_continental.smokeAt="x z"), high up.
                String at = System.getProperty("terra_continental.smokeAt", "~ ~");
                command(mc, "tp @s " + at.split(" ")[0] + " 450 " + at.split(" ")[1]);
                shot(mc, "smoke-0-ground");
            }
            case 3700 -> {
                LOGGER.info("[smoke] reveal: {}", MapReveal.debugStatus());
                shot(mc, "smoke-1-view");
            }
            case 3720 -> MapReveal.debugSpyglass();
            case 3900 -> {
                LOGGER.info("[smoke] after spyglass: {}", MapReveal.debugStatus());
                press(mc, "gui.xaero_open_map");
            }
            case 3940, 3945, 3950, 3955, 3960, 3965 -> {
                if (mc.screen != null) mc.screen.mouseScrolled(mc.getWindow().getGuiScaledWidth() / 2.0,
                        mc.getWindow().getGuiScaledHeight() / 2.0, 0, -1);
            }
            case 4020 -> shot(mc, "smoke-2-xaero");
            case 4030 -> mc.setScreen(null);
            case 4040 -> {
                var server = mc.getSingleplayerServer();
                if (server != null) server.execute(() -> {
                    ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
                    WorldAtlasItem.open(sp);
                });
            }
            case 4340 -> {
                LOGGER.info("[smoke] screen with the atlas: {}", mc.screen == null ? null : mc.screen.getClass().getName());
                shot(mc, "smoke-3-atlas");
            }
            case 4350 -> mc.setScreen(null);
            case 4360 -> press(mc, "key.journeymap.map_toggle_alt");
            case 4560 -> shot(mc, "smoke-4-journeymap");
            case 4570 -> mc.setScreen(null);
            case 4580 -> {
                LOGGER.info("[smoke] final reveal: {}", MapReveal.debugStatus());
                LOGGER.info("[smoke] done; quitting");
                mc.level.disconnect();
                mc.disconnect();
                mc.stop();
            }
            default -> {
            }
        }
    }

    /**
     * The World Atlas book only (-Dterra_continental.smokeMode=atlas): the world spread, the
     * player's continent with its village tracker open, the pregen estimate, then E to close.
     * Changes nothing in the world but making the player an admin.
     */
    private static void atlasStep(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        switch (t) {
            case 0 -> {
                LOGGER.info("[smoke] in world at {}", mc.player.blockPosition());
                if (server != null) server.execute(() -> server.getPlayerList().getPlayers()
                        .forEach(sp -> server.getPlayerList().op(sp.getGameProfile())));
                LOGGER.info("[smoke] atlas is a lectern book: {}", new net.minecraft.world.item.ItemStack(
                        com.terracontinental.TerraContinental.WORLD_ATLAS.get()).is(net.minecraft.tags.ItemTags.LECTERN_BOOKS));
            }
            case 60 -> {
                if (server != null) server.execute(() -> WorldAtlasItem.open(server.getPlayerList().getPlayers().get(0)));
            }
            case 400 -> {
                LOGGER.info("[smoke] screen with the atlas: {}", mc.screen == null ? null : mc.screen.getClass().getName());
                if (mc.screen instanceof AtlasBookScreen book) LOGGER.info("[smoke] atlas: {}", book.debug("summary"));
                shot(mc, "atlas-0-world");
            }
            case 410 -> {
                if (mc.screen instanceof AtlasBookScreen book) LOGGER.info("[smoke] atlas: {}", book.debug("here"));
            }
            case 700 -> shot(mc, "atlas-1-continent");
            case 710 -> {
                if (mc.screen instanceof AtlasBookScreen book) LOGGER.info("[smoke] atlas: {}", book.debug("villages"));
            }
            case 740 -> shot(mc, "atlas-2-villages");
            case 750 -> {
                if (mc.screen instanceof AtlasBookScreen book) LOGGER.info("[smoke] atlas: {}", book.debug("popup"));
            }
            case 780 -> shot(mc, "atlas-3-popup");
            case 790 -> {
                if (mc.screen != null) {
                    var key = mc.options.keyInventory.getKey();
                    mc.screen.keyPressed(key.getValue(), 0, 0); // closes the estimate
                    mc.screen.keyPressed(key.getValue(), 0, 0); // closes the book
                }
            }
            case 800 -> LOGGER.info("[smoke] screen after E twice: {}", mc.screen == null ? null : mc.screen.getClass().getName());
            case 820 -> {
                // The atlas on a lectern beside the player: a right-click opens the book.
                if (server != null) server.execute(() -> {
                    ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
                    var level = sp.serverLevel();
                    var pos = sp.blockPosition().east(2);
                    level.setBlockAndUpdate(pos, net.minecraft.world.level.block.Blocks.LECTERN.defaultBlockState());
                    boolean placed = net.minecraft.world.level.block.LecternBlock.tryPlaceBook(sp, level, pos, level.getBlockState(pos),
                            new net.minecraft.world.item.ItemStack(com.terracontinental.TerraContinental.WORLD_ATLAS.get()));
                    LOGGER.info("[smoke] atlas placed on a lectern: {}", placed);
                    sp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY);
                    sp.gameMode.useItemOn(sp, level, net.minecraft.world.item.ItemStack.EMPTY, net.minecraft.world.InteractionHand.MAIN_HAND,
                            new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false));
                });
            }
            case 1000 -> {
                LOGGER.info("[smoke] screen after using the lectern: {}", mc.screen == null ? null : mc.screen.getClass().getName());
                shot(mc, "atlas-4-lectern");
                mc.setScreen(null);
                if (server != null) server.execute(() -> {
                    ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
                    var level = sp.serverLevel();
                    var pos = sp.blockPosition().east(2);
                    sp.setShiftKeyDown(true);
                    sp.gameMode.useItemOn(sp, level, net.minecraft.world.item.ItemStack.EMPTY, net.minecraft.world.InteractionHand.MAIN_HAND,
                            new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false));
                    sp.setShiftKeyDown(false);
                    LOGGER.info("[smoke] after a sneak-click: lectern has a book {}, player holds an atlas {}",
                            level.getBlockState(pos).getValue(net.minecraft.world.level.block.LecternBlock.HAS_BOOK),
                            sp.getInventory().contains(new net.minecraft.world.item.ItemStack(com.terracontinental.TerraContinental.WORLD_ATLAS.get())));
                });
            }
            case 1040 -> {
                LOGGER.info("[smoke] done; quitting");
                mc.level.disconnect();
                mc.disconnect();
                mc.stop();
            }
            default -> {
            }
        }
    }

    /**
     * The Admin Atlas (-Dterra_continental.smokeMode=admin-atlas): used from the hand (the hotbar
     * cooldown while the world is charted), the player's continent with both lists, the climate and
     * biome layers, then a teleport to the first listed settlement. Moves the player; nothing else.
     */
    private static void adminAtlasStep(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        var admin = com.terracontinental.TerraContinental.ADMIN_ATLAS.get();
        AtlasBookScreen book = mc.screen instanceof AtlasBookScreen b ? b : null;
        switch (t) {
            case 0 -> {
                LOGGER.info("[smoke] in world at {}", mc.player.blockPosition());
                if (server != null) server.execute(() -> server.getPlayerList().getPlayers()
                        .forEach(sp -> server.getPlayerList().op(sp.getGameProfile())));
            }
            case 60 -> {
                if (server != null) server.execute(() -> {
                    ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
                    sp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(admin));
                    sp.getMainHandItem().use(sp.serverLevel(), sp, net.minecraft.world.InteractionHand.MAIN_HAND);
                    LOGGER.info("[smoke] admin atlas used; on cooldown (server): {}", sp.getCooldowns().isOnCooldown(admin));
                });
            }
            case 70 -> LOGGER.info("[smoke] cooldown sweep on the client: {}", mc.player.getCooldowns().getCooldownPercent(admin, 0));
            case 400 -> {
                LOGGER.info("[smoke] screen with the admin atlas: {}", mc.screen == null ? null : mc.screen.getClass().getName());
                LOGGER.info("[smoke] cooldown after the atlas opened: {}", mc.player.getCooldowns().getCooldownPercent(admin, 0));
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("summary"));
                shot(mc, "admin-0-world");
            }
            case 410 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("here"));
            }
            case 700 -> shot(mc, "admin-1-continent");
            case 710 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("villages"));
            }
            case 1100 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas lists: {}", book.debug("lists"));
                shot(mc, "admin-2-lists");
            }
            case 1110 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("layer:climate"));
            }
            case 1700 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("layer-state"));
                shot(mc, "admin-3-climate");
            }
            case 1710 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("layer:biome"));
            }
            case 2500 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("layer-state"));
                shot(mc, "admin-4-biome");
            }
            case 2510 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("tp"));
            }
            case 2540 -> shot(mc, "admin-5-teleport");
            case 2550 -> {
                if (book != null) LOGGER.info("[smoke] admin atlas: {}", book.debug("confirm"));
            }
            case 2800 -> {
                LOGGER.info("[smoke] after the teleport: player at {}, screen {}", mc.player.blockPosition(),
                        mc.screen == null ? null : mc.screen.getClass().getName());
                shot(mc, "admin-6-arrived");
            }
            case 2820 -> {
                // -Dterra_continental.smokeCommands="cmd one;cmd two": other mods' commands to try in the same run
                for (String cmd : System.getProperty("terra_continental.smokeCommands", "").split(";")) {
                    if (cmd.isBlank()) continue;
                    LOGGER.info("[smoke] running /{}", cmd.strip());
                    mc.player.connection.sendCommand(cmd.strip());
                }
            }
            case 2830 -> shot(mc, "admin-7-commands");
            case 2840 -> {
                if (com.terracontinental.commands.VillagesCommand.searching() && waited++ < 20 * 60 * 8) {
                    t -= 2; // this mode steps t twice a tick: stay on this case while the village search runs (up to eight minutes)
                    return;
                }
                LOGGER.info("[smoke] done; quitting (village search still running: {})",
                        com.terracontinental.commands.VillagesCommand.searching());
                mc.level.disconnect();
                mc.disconnect();
                mc.stop();
            }
            default -> {
            }
        }
    }

    private static void command(Minecraft mc, String cmd) {
        mc.player.connection.sendCommand(cmd);
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, name + ".png", mc.getMainRenderTarget(),
                c -> LOGGER.info("[smoke] screenshot {}: {}", name, c.getString()));
    }

    /** Presses the key binding with this name (opening a mod's map). */
    private static void press(Minecraft mc, String name) {
        for (KeyMapping k : mc.options.keyMappings) {
            if (k.getName().equals(name) && !k.isUnbound()) {
                LOGGER.info("[smoke] pressing {} ({})", k.getName(), k.getKey().getName());
                KeyMapping.click(k.getKey());
                return;
            }
        }
        LOGGER.warn("[smoke] no key binding {}", name);
    }

    private static Object xaeroUsingWorldSave() {
        try {
            Class<?> s = Class.forName("xaero.map.WorldMapSession");
            Object session = s.getMethod("getCurrentSession").invoke(null);
            Object mp = s.getMethod("getMapProcessor").invoke(session);
            Object mw = mp.getClass().getMethod("getMapWorld").invoke(mp);
            Object dim = mw.getClass().getMethod("getCurrentDimension").invoke(mw);
            return dim.getClass().getMethod("isUsingWorldSave").invoke(dim);
        } catch (Throwable ex) {
            return "unknown (" + ex + ")";
        }
    }
}
