package com.terracontinental.client;

import com.mojang.logging.LogUtils;
import com.terracontinental.atlas.ContinentAtlas;
import com.terracontinental.atlas.PregenJob;
import com.terracontinental.atlas.PregenMask;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Single-player pregen benchmark (dev only: {@code -Dterra_continental.smokeMode=pregen}, user,
 * 2026-11-28: "find ways a player can AFK and let the game use all its compute on the pregen").
 * Starts a pregen of {@code terra_continental.bench.continent} (default johto) on the open world,
 * applies the variant named by the other {@code bench.*} properties, lets it warm up, then
 * measures chunks/s and where the CPU went (by thread group) and quits. Run it on a throwaway copy.
 *
 * <ul>
 *   <li>{@code bench.dh=threads:ratio} - Distant Horizons' threads during the run (e.g. 1:0.1)</li>
 *   <li>{@code bench.rd=n} - render and simulation distance</li>
 *   <li>{@code bench.fps=n} - frame-rate limit</li>
 *   <li>{@code bench.inflight=n} - chunks in flight</li>
 *   <li>{@code bench.afk=true} - the AFK pregen screen (world not drawn)</li>
 *   <li>{@code bench.pause=true} - the game paused (Esc menu) for the whole run</li>
 *   <li>{@code bench.warm=s}, {@code bench.secs=s} - warm-up and measuring time</li>
 * </ul>
 */
final class PregenBench {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static int startedAt = -1, measureAt = -1, endAt = -1;
    private static long d0, wall0, cpu0, ticks0;
    private static Map<String, Long> groups0;

    private PregenBench() {
    }

    private static String prop(String k, String def) {
        return System.getProperty("terra_continental.bench." + k, def);
    }

    static void step(Minecraft mc, int t) {
        var server = mc.getSingleplayerServer();
        if (server == null) return;
        if (t == 0) {
            server.execute(() -> server.getPlayerList().getPlayers()
                    .forEach(sp -> server.getPlayerList().op(sp.getGameProfile())));
        }
        if (t == 200) {
            String variant = System.getProperties().stringPropertyNames().stream()
                    .filter(k -> k.startsWith("terra_continental.bench.")).sorted()
                    .map(k -> k.substring(24) + "=" + System.getProperty(k)).toList().toString();
            LOGGER.info("[bench] variant {} on {} cpus", variant, Runtime.getRuntime().availableProcessors());
            String rd = prop("rd", "");
            if (!rd.isEmpty()) {
                mc.options.renderDistance().set(Integer.parseInt(rd));
                mc.options.simulationDistance().set(Math.max(5, Integer.parseInt(rd)));
            }
            String fps = prop("fps", "");
            if (!fps.isEmpty()) mc.options.framerateLimit().set(Integer.parseInt(fps));
            int inFlight = Integer.parseInt(prop("inflight", "0"));
            String dh = prop("dh", "");
            String key = prop("continent", "johto");
            server.execute(() -> {
                ServerLevel level = server.overworld();
                ContinentAtlas.get(level).thenApplyAsync(a -> PregenMask.build(level, a, a.byKey(key)),
                        net.minecraft.Util.backgroundExecutor()).thenAcceptAsync(mask -> {
                    PregenJob job = PregenJob.start(server, level, mask, true,
                            inFlight > 0 ? inFlight : com.terracontinental.commands.ContinentsCommand.defaultInFlight());
                    if (!dh.isEmpty()) job.setDhThrottle(dh);
                    LOGGER.info("[bench] pregen of {} started", key);
                }, server);
            });
            if (Boolean.parseBoolean(prop("afk", "false"))) mc.setScreen(new AfkPregenScreen());
            if (Boolean.parseBoolean(prop("pause", "false"))) mc.pauseGame(false);
        }
        PregenJob job = PregenJob.active();
        if (startedAt >= 0 && (t - startedAt) % 1200 == 0 && job != null) {
            Runtime rt = Runtime.getRuntime();
            LOGGER.info("[bench] minute {}: {} chunks, heap {} of {} MB, distant horizons {}", (t - startedAt) / 1200,
                    job.snapshot().done(), (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20,
                    net.neoforged.fml.ModList.get().isLoaded("distanthorizons") ? com.terracontinental.atlas.DhWork.snapshot() : "-");
        }
        if (startedAt < 0 && job != null) {
            startedAt = t;
            measureAt = t + 20 * Integer.parseInt(prop("warm", "60"));
            endAt = measureAt + 20 * Integer.parseInt(prop("secs", "180"));
        }
        if (t == measureAt && job != null && Boolean.parseBoolean(prop("profile", "false"))) {
            Profiler.start(20L * Integer.parseInt(prop("secs", "180")) * 50);
        }
        if (t == measureAt && job != null) {
            d0 = job.snapshot().done();
            wall0 = System.nanoTime();
            cpu0 = processCpu();
            ticks0 = server.getTickCount();
            groups0 = groups();
        }
        if (t == endAt && job != null) {
            double secs = (System.nanoTime() - wall0) / 1e9;
            long d1 = job.snapshot().done();
            Map<String, Long> g1 = groups();
            StringBuilder sb = new StringBuilder();
            for (var e : g1.entrySet()) {
                long before = groups0.getOrDefault(e.getKey(), 0L);
                sb.append(String.format(Locale.ROOT, " %s=%.2f", e.getKey(), (e.getValue() - before) / 1e9 / secs));
            }
            LOGGER.info(String.format(Locale.ROOT,
                    "[bench] RESULT %.2f chunks/s over %.0f s; process %.2f cores; server %.1f tps, %.1f mspt; cores by thread:%s",
                    (d1 - d0) / secs, secs, (processCpu() - cpu0) / 1e9 / secs,
                    (server.getTickCount() - ticks0) / secs, server.getAverageTickTimeNanos() / 1e6, sb));
            LOGGER.info("[bench] distant horizons work: {}", net.neoforged.fml.ModList.get().isLoaded("distanthorizons")
                    ? com.terracontinental.atlas.DhWork.snapshot() : "-");
        }
        if (endAt > 0 && t == endAt + 20) {
            LOGGER.info("[smoke] done; quitting");
            mc.setScreen(null);
            mc.level.disconnect();
            mc.disconnect();
            mc.stop();
        }
    }

    /**
     * A sampling profiler for the generation threads: every 20 ms, each c2me worker's stack is
     * put in a stage bucket (by the outermost recognised worldgen call) and its top frame counted.
     */
    static final class Profiler {
        private static final String[][] STAGES = {
                {"bwg terrain passes", "CragGardenExtension", "BasaltBarreraExtension"},
                {"lighting", "LightEngine", "LevelLightEngine", "ThreadedLevelLightEngine", "starlight", "Starlight"},
                {"io/serialize", "ChunkSerializer", "RegionFile", "IOWorker", "NbtIo", "StorageIoWorker"},
                {"features", "applyBiomeDecoration", "PlacedFeature", "ConfiguredFeature"},
                {"structures", "createStructures", "StructureStart", "createReferences", "JigsawPlacement"},
                {"carvers", "applyCarvers", "WorldCarver"},
                {"surface", "buildSurface", "SurfaceRules", "SurfaceSystem"},
                {"noise (terrain)", "fillFromNoise", "doFill", "NoiseChunk", "DensityFunction"},
                {"biomes", "createBiomes", "doCreateBiomes", "fillBiomesFromNoise", "MultiNoiseBiomeSource"},
                {"entities/full", "postLoadProtoChunk", "LevelChunk.<init>", "promoteChunk", "runPostLoad"},
        };

        static void start(long millis) {
            Thread th = new Thread(() -> run(millis), "terra-continental bench profiler");
            th.setDaemon(true);
            th.start();
        }

        private static void run(long millis) {
            ThreadMXBean tm = ManagementFactory.getThreadMXBean();
            Map<String, Integer> stages = new java.util.HashMap<>(), tops = new java.util.HashMap<>(), tc = new java.util.HashMap<>();
            int samples = 0;
            java.util.List<String> examples = new java.util.ArrayList<>();
            long end = System.currentTimeMillis() + millis;
            while (System.currentTimeMillis() < end) {
                for (ThreadInfo ti : tm.dumpAllThreads(false, false, 400)) {
                    if (!ti.getThreadName().toLowerCase(Locale.ROOT).contains("c2me") || ti.getThreadState() != Thread.State.RUNNABLE) continue;
                    StackTraceElement[] st = ti.getStackTrace();
                    if (st.length == 0) continue;
                    samples++;
                    String stage = "other";
                    // Outermost recognised call wins: features call noise, but the time is the feature's.
                    outer:
                    for (int i = st.length - 1; i >= 0; i--) {
                        String f = st[i].getClassName() + "." + st[i].getMethodName();
                        for (String[] s : STAGES) {
                            for (int k = 1; k < s.length; k++) {
                                if (f.contains(s[k])) {
                                    stage = s[0];
                                    break outer;
                                }
                            }
                        }
                    }
                    stages.merge(stage, 1, Integer::sum);
                    if (stage.equals(prop("exampleStage", "biomes")) && examples.size() < 4 && samples % 997 == 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < Math.min(st.length, 60); i++) sb.append(System.lineSeparator()).append("    ").append(st[i]);
                        examples.add(sb.toString());
                    }
                    tops.merge(st[0].getClassName() + "." + st[0].getMethodName(), 1, Integer::sum);
                    // First Terra Continental frame from the top, if any: our own code's share.
                    for (StackTraceElement e : st) {
                        if (e.getClassName().startsWith("com.terracontinental")) {
                            tc.merge(e.getClassName().substring(21) + "." + e.getMethodName(), 1, Integer::sum);
                            break;
                        }
                    }
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
            LOGGER.info("[bench] profile: {} running-thread samples", samples);
            log("stage", stages, samples, 12);
            log("top frame", tops, samples, 25);
            log("terra_continental frame", tc, samples, 15);
            for (String ex : examples) LOGGER.info("[bench] example stack:{}", ex);
        }

        private static void log(String what, Map<String, Integer> m, int n, int limit) {
            m.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(limit).forEach(e ->
                    LOGGER.info(String.format(Locale.ROOT, "[bench] %s %5.1f%% %s", what, 100.0 * e.getValue() / Math.max(1, n), e.getKey())));
        }
    }

    private static long processCpu() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean s ? s.getProcessCpuTime() : 0;
    }

    /** CPU nanoseconds so far by thread group (live threads only). */
    private static Map<String, Long> groups() {
        ThreadMXBean tm = ManagementFactory.getThreadMXBean();
        Map<String, Long> out = new LinkedHashMap<>();
        for (String g : new String[]{"server", "render", "c2me", "dh", "sodium", "forkjoin", "worker", "other"}) out.put(g, 0L);
        for (ThreadInfo ti : tm.getThreadInfo(tm.getAllThreadIds())) {
            if (ti == null) continue;
            long c = tm.getThreadCpuTime(ti.getThreadId());
            if (c < 0) continue;
            String n = ti.getThreadName().toLowerCase(Locale.ROOT);
            String g = n.equals("server thread") ? "server" : n.equals("render thread") ? "render"
                    : n.contains("c2me") ? "c2me" : n.contains("dh") || n.contains("distant") ? "dh"
                    : n.contains("chunk render") || n.contains("sodium") ? "sodium"
                    : n.contains("forkjoin") ? "forkjoin" : n.startsWith("worker-") ? "worker" : "other";
            out.merge(g, c, Long::sum);
        }
        return out;
    }
}
