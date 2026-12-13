package com.terracontinental.plan;

import com.mojang.logging.LogUtils;
import com.terracontinental.config.TerraConfig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * The world's water, coarse: the ground estimate ({@link WorldPlan#groundFunction}) on a 512-block
 * grid 300 km across, and which water is sea and which is lake. A lake is a body of water under
 * {@code lake_km2} that the sea does not reach. It is worked out once, here, for everything that
 * asks: Terra Climate builds its climate on these heights and counts the lakes as land, and
 * {@link com.terracontinental.terrain.BeachLine} gives inland water lake biomes instead of the ocean
 * the noise router picks where the ground dips under the sea (world 98, a pond just south of -2638 -871).
 *
 * <p>Built on the first request as the overworld loads (the caller waits), painted on the loading
 * screen as it is measured, and kept in the world ({@code data/terra_continental/water_map.dat}).
 */
public final class WaterMap {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** World radius the grid covers (the border) and its cell size. */
    public static final int RADIUS = 150_000;
    public static final int STEP = 512;

    public final int n;
    /** Block coordinate of cell 0 on both axes. */
    public final int origin;
    public final int sea;
    public final double lakeKm2;
    /** Ground height (blocks) per cell, row-major. */
    private final double[] height;
    private final boolean[] lake;

    private static volatile WaterMap current;
    private static volatile Object currentFor;

    private WaterMap(int n, int origin, int sea, double lakeKm2, double[] height) {
        this.n = n;
        this.origin = origin;
        this.sea = sea;
        this.lakeKm2 = lakeKm2;
        this.height = height;
        this.lake = lakes(height, n, sea, lakeKm2);
    }

    /** This world's map, built (or read from the world) on the first call; null without TC's terrain. */
    public static WaterMap get(ServerLevel level) {
        Object key = level.getChunkSource().getGeneratorState();
        WaterMap m = current;
        if (m != null && currentFor == key) return m;
        synchronized (WaterMap.class) {
            if (current != null && currentFor == key) return current;
            if (WorldPlan.get(level) == null) return null;
            current = build(level);
            currentFor = key;
            return current;
        }
    }

    /** Ground height per cell (a copy), row-major from ({@link #origin}, {@link #origin}). */
    public double[] heights() {
        return height.clone();
    }

    /** Whether cell i is water in a lake (under {@link #lakeKm2}, not reached by the sea). */
    public boolean isLake(int i) {
        return lake[i];
    }

    /**
     * Open sea at block (x, z): all four cells around it are water and none is a lake. Water this
     * far from any land is the sea's for certain; nearer the shore the caller looks closer.
     */
    public boolean openSea(int x, int z) {
        int ix = Math.floorDiv(x - origin, STEP), iz = Math.floorDiv(z - origin, STEP);
        if (ix < 0 || iz < 0 || ix + 1 >= n || iz + 1 >= n) return false;
        return seaCell(iz * n + ix) && seaCell(iz * n + ix + 1) && seaCell((iz + 1) * n + ix) && seaCell((iz + 1) * n + ix + 1);
    }

    /** Whether block (x, z) is inside the map (the world border and a little beyond). */
    public boolean covers(int x, int z) {
        int ix = Math.floorDiv(x - origin, STEP), iz = Math.floorDiv(z - origin, STEP);
        return ix >= 0 && iz >= 0 && ix + 1 < n && iz + 1 < n;
    }

    /** Whether block (x, z) is one of the map's points, and water of the sea (not a lake). */
    public boolean seaPoint(int x, int z) {
        if (Math.floorMod(x - origin, STEP) != 0 || Math.floorMod(z - origin, STEP) != 0) return false;
        int ix = (x - origin) / STEP, iz = (z - origin) / STEP;
        return ix >= 0 && iz >= 0 && ix < n && iz < n && seaCell(iz * n + ix);
    }

    private boolean seaCell(int i) {
        return height[i] <= sea && !lake[i];
    }

    /** Every water body under lakeKm2 cells' worth (4-connected); land is ground above the sea. */
    static boolean[] lakes(double[] h, int n, int sea, double lakeKm2) {
        double cellKm2 = (STEP / 1000.0) * (STEP / 1000.0);
        boolean[] out = new boolean[n * n];
        int[] lab = new int[n * n];
        int next = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        int[] body = new int[n * n];
        for (int s = 0; s < lab.length; s++) {
            if (h[s] > sea || lab[s] != 0) continue;
            lab[s] = ++next;
            q.add(s);
            int size = 0;
            while (!q.isEmpty()) {
                int c = q.poll();
                body[size++] = c;
                int z = c / n, x = c % n;
                if (x > 0) visit(h, sea, lab, q, c - 1, next);
                if (x < n - 1) visit(h, sea, lab, q, c + 1, next);
                if (z > 0) visit(h, sea, lab, q, c - n, next);
                if (z < n - 1) visit(h, sea, lab, q, c + n, next);
            }
            if (size * cellKm2 < lakeKm2) for (int k = 0; k < size; k++) out[body[k]] = true;
        }
        return out;
    }

    private static void visit(double[] h, int sea, int[] lab, ArrayDeque<Integer> q, int i, int l) {
        if (h[i] <= sea && lab[i] == 0) {
            lab[i] = l;
            q.add(i);
        }
    }

    // -- building ------------------------------------------------------------------------------------

    private static final String FILE = "water_map.dat";
    /** Bump when what the file holds or how it is sampled changes: older files are measured again. */
    private static final int VERSION = 1;

    private static WaterMap build(ServerLevel level) {
        long t0 = System.nanoTime();
        int n = 2 * (RADIUS / STEP) + 1;
        int origin = -(RADIUS / STEP) * STEP;
        int sea = level.getChunkSource().getGenerator().getSeaLevel();
        double lakeKm2 = TerraConfig.LAKE_KM2.get();
        var server = level.getServer();
        java.nio.file.Path file = WorldCache.file(server, FILE);
        long fp = WorldCache.fingerprint(server, level.getSeed());
        double[] saved = WorldCache.read(file, VERSION, fp, in -> {
            if (in.readInt() != n || in.readInt() != STEP) return null;
            double[] h = new double[n * n];
            for (int i = 0; i < h.length; i++) h[i] = in.readDouble();
            return h;
        });
        if (saved != null) {
            LOGGER.info("[water-map] read from the world in {} ms", (System.nanoTime() - t0) / 1_000_000L);
            return new WaterMap(n, origin, sea, lakeKm2, saved);
        }
        LoadingStatus.message("Measuring the land");
        Painter painter = new Painter(n, origin, sea);
        double[] h = sampleGround(WorldPlan.groundFunction(level), n, origin, painter);
        WorldCache.write(file, VERSION, fp, out -> {
            out.writeInt(n);
            out.writeInt(STEP);
            for (double v : h) out.writeDouble(v);
        });
        WaterMap m = new WaterMap(n, origin, sea, lakeKm2, h);
        int lakes = 0;
        for (boolean b : m.lake) if (b) lakes++;
        LOGGER.info("[water-map] {}x{} ({} km across) measured in {} ms; {} lake cells under {} km2",
                n, n, 2 * RADIUS / 1000, (System.nanoTime() - t0) / 1_000_000L, lakes, lakeKm2);
        return m;
    }

    /**
     * The ground estimate on the grid. Evaluating it costs about a tenth of a millisecond, and land
     * is about 2% of the world, so the open sea is read at twice the spacing: every other cell first,
     * then the cells in between only near ground within 150 blocks of sea level (shelves and land);
     * deep sea in between is interpolated. Sampling every cell took 33 s on the rig.
     */
    static double[] sampleGround(DensityFunction ground, int n, int origin, Painter painter) {
        double[] h = new double[n * n];
        boolean[] exact = new boolean[n * n];
        int[] coarse = IntStream.range(0, n * n).filter(i -> (i / n) % 2 == 0 && (i % n) % 2 == 0).toArray();
        IntStream.of(coarse).parallel().forEach(i -> painter.paint(i, h[i] = height(ground, i, n, origin)));
        for (int i : coarse) exact[i] = true;
        painter.viewLand(h, coarse);
        boolean[] near = new boolean[n * n];
        for (int i : coarse) {
            if (h[i] < painter.sea - 150) continue;
            int z = i / n, x = i % n;
            for (int dz = -2; dz <= 2; dz++)
                for (int dx = -2; dx <= 2; dx++) {
                    int zz = z + dz, xx = x + dx;
                    if (zz >= 0 && xx >= 0 && zz < n && xx < n) near[zz * n + xx] = true;
                }
        }
        int[] fine = IntStream.range(0, n * n).filter(i -> near[i] && !exact[i]).toArray();
        IntStream.of(fine).parallel().forEach(i -> painter.paint(i, h[i] = height(ground, i, n, origin)));
        for (int i : fine) exact[i] = true;
        for (int i = 0; i < n * n; i++) {
            if (exact[i]) continue;
            int z = i / n, x = i % n;
            int z0 = z & ~1, x0 = x & ~1, z1 = Math.min(z0 + 2, n - 1), x1 = Math.min(x0 + 2, n - 1);
            double tz = z1 == z0 ? 0 : (z - z0) / (double) (z1 - z0), tx = x1 == x0 ? 0 : (x - x0) / (double) (x1 - x0);
            double a = h[z0 * n + x0] * (1 - tx) + h[z0 * n + x1] * tx;
            double b = h[z1 * n + x0] * (1 - tx) + h[z1 * n + x1] * tx;
            h[i] = a * (1 - tz) + b * tz;
            painter.paint(i, h[i]);
        }
        LOGGER.info("[water-map] ground sampled at {} of {} cells", coarse.length + fine.length, n * n);
        return h;
    }

    private static double height(DensityFunction ground, int i, int n, int origin) {
        int x = origin + (i % n) * STEP, z = origin + (i / n) * STEP;
        return 128.0 * ground.compute(new DensityFunction.SinglePointContext(x, 0, z));
    }

    /** The loading screen's picture of the land as it is measured (TI-106). */
    static final class Painter {
        final int n, origin, sea;
        private volatile boolean started;

        Painter(int n, int origin, int sea) {
            this.n = n;
            this.origin = origin;
            this.sea = sea;
        }

        /**
         * A measured cell, in the map's ground colours. The picture starts with the first cell, not
         * before: the first ground reads wait for the giant peaks to be solved, and starting earlier
         * would cut the giants' picture short and show a blank one for ~40 s.
         */
        void paint(int i, double h) {
            if (!started) {
                synchronized (this) {
                    if (!started) {
                        LoadingStatus.stage("Measuring the land", n, n, origin, origin, STEP);
                        LoadingStatus.prepProgress(0.8f);
                        started = true;
                    }
                }
            }
            LoadingStatus.paint(i, WorldPlan.color(h <= sea, (int) Math.round(h), sea));
        }

        /**
         * Zooms the loading screen's pictures onto the land the coarse pass found, with a margin: at
         * 300 km the continents are specks (TI-106 smoke test, 2026-12-12).
         */
        void viewLand(double[] h, int[] measured) {
            // The middle 90% of the land each way: islets scattered to the grid's edge would otherwise
            // stretch the box over the whole grid.
            int[] xs = new int[measured.length], zs = new int[measured.length];
            int k = 0;
            for (int i : measured) {
                if (h[i] <= sea) continue;
                xs[k] = i % n;
                zs[k++] = i / n;
            }
            if (k < 8) return;
            Arrays.sort(xs, 0, k);
            Arrays.sort(zs, 0, k);
            int x0 = xs[k / 20], x1 = xs[k - 1 - k / 20], z0 = zs[k / 20], z1 = zs[k - 1 - k / 20];
            int size = Math.min(n, Math.max(Math.max(x1 - x0, z1 - z0) * 125 / 100, 96));
            int cx = (x0 + x1) / 2, cz = (z0 + z1) / 2;
            int vx = Math.max(0, Math.min(n - size, cx - size / 2)), vz = Math.max(0, Math.min(n - size, cz - size / 2));
            LoadingStatus.view(vx, vz, size);
        }
    }
}
