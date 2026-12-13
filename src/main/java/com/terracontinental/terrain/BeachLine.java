package com.terracontinental.terrain;

import com.mojang.logging.LogUtils;
import com.terracontinental.config.TerraConfig;
import com.terracontinental.plan.WaterMap;
import com.terracontinental.plan.WorldPlan;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Beaches along the real waterline. The noise router picks beach (and stony shore) from a band of its
 * continentalness, -0.19 to -0.11, not from where the sea is. Where coastal land is flat that band
 * spans hundreds of blocks: world 98 had a beach 200 blocks deep on a shelf one block above the sea,
 * with a strip of prairie on its seaward lip, where the ground rose two blocks and fell out of the
 * band (TI-117, -3962 -4334), and beach biome laid on the sea floor brought sand and land plants
 * under the water (-4304 -3797). Here each biome lookup's continentalness is moved before the router
 * picks, from the ground estimate ({@link WorldPlan#groundFunction}):
 * <ul>
 *   <li>coast band, land, no sea within the beach width: just inland of the band, so the land's own
 *       biome (or Terra Climate's region) is picked;</li>
 *   <li>coast band, sea floor more than a block down: just seaward, an ocean;</li>
 *   <li>low land (up to 5 blocks above the sea) within the beach width of the sea: picked as a beach,
 *       from the router's coast band at a low-slice weirdness and beach erosion. Inside its band the
 *       router only picks beach at some erosions and weirdnesses and the land's biome elsewhere, which
 *       is how world 98's prairie lip came to sit between the sea and the beach. Where the erosion is
 *       low (rocky) the router's stony shore stays, and its temperature still makes beaches snowy.</li>
 * </ul>
 * Higher land at the sea inside the band keeps the router's own pick (stony shore, cliffs). "Sea" is water
 * whose own continentalness is coastal or oceanic (under -0.11), so rivers and lakes inland don't grow
 * beaches. The beach width wanders 0.6 to 1.4 times {@code beach_width} along a coast.
 *
 * <p>Lakes: where the ground dips under the sea inland, the router's continentalness can fall into
 * its ocean range, and it picks ocean there, with beach and stony-shore rings (world 98, a pond just
 * south of -2638 -871 under a beach fan and a stony rim). Water the router calls ocean that the sea does not
 * reach, in a body under {@code lake_km2}, is picked as land instead, so the land's biome (or Terra
 * Climate's) is picked, and it grows no beach. Sea or lake is decided by flood fill on a 32-block
 * grid, stopping at the open sea of the {@link WaterMap}; water within about 64 blocks of other
 * water joins it, so inlets narrower than the grid and lagoons beside the shore stay the sea's.
 */
public final class BeachLine {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final double COAST_LO = -0.19, COAST_HI = -0.11;
    /** Just inside each side of the band: the nearest pick the router would make there. */
    private static final double TO_INLAND = -0.105, TO_COAST = -0.15, TO_OCEAN = -0.20;
    /** A lake: near-inland too, apart from TO_INLAND only so the probe can tell them apart. */
    private static final double TO_LAKE = -0.10;
    /** Column code for "pick a beach here" (any value outside continentalness's range). */
    private static final float BEACH = 9f;
    /**
     * The beach point: vanilla's low slice (weirdness -0.267 to -0.05) gives the coast band a beach at
     * erosion index 3-4 and a stony shore at 0-2 (OverworldBiomeBuilder.addLowSlice).
     */
    private static final double BEACH_WEIRDNESS = -0.15, BEACH_EROSION = 0.25, ROCKY_EROSION = -0.2225;
    /** Lookups outside this continentalness range are never touched (deep ocean, far inland). */
    private static final double TOUCH_LO = -0.45, TOUCH_HI = 0.25;
    private static final int GRID = 4;
    private static final int CACHE_MAX = 1 << 20;
    /** The lake fill's grid, and how many of its cells of land a body reaches across (about 64 blocks). */
    private static final int LAKE_GRID = 32, REACH_CELLS = 2;

    private record State(Object source, Object spawnTarget, DensityFunction cont, DensityFunction erosion, DensityFunction ground,
                         int sea, int width, long seed, WaterMap water, int lakeCells) {
    }

    /** Lookups on threads inside {@link #raw} keep the router's own picks. */
    private static final ThreadLocal<Boolean> RAW = ThreadLocal.withInitial(() -> false);

    private static volatile State state;
    /** Per 4-block grid point: ground height and continentalness, packed as two floats. */
    private static final ConcurrentHashMap<Long, Long> POINTS = new ConcurrentHashMap<>();
    /** Per biome column (quart x, z): the continentalness to pick with, NaN to leave the lookup alone. */
    private static final ConcurrentHashMap<Long, Float> COLUMNS = new ConcurrentHashMap<>();
    /**
     * Lake-grid cells by 16x16 tile (one water-map cell): {@link #DRY}, {@link #WATER} (router-ocean
     * water, body not yet known), {@link #SEA}, {@link #LAKE}, or 0 (not looked at). Kept for the whole
     * session: the atlas reads biomes over the whole world, and a fill thrown away is a fill redone.
     */
    private static final ConcurrentHashMap<Long, byte[]> TILES = new ConcurrentHashMap<>();
    private static final byte DRY = 1, WATER = 2, SEA = 3, LAKE = 4;

    private BeachLine() {
    }

    /** Called as the overworld loads; worlds without Terra Continental's terrain are left alone. */
    public static void load(ServerLevel level) {
        POINTS.clear();
        COLUMNS.clear();
        TILES.clear();
        int width = TerraConfig.BEACH_WIDTH.get();
        double lakeKm2 = TerraConfig.LAKE_KM2.get();
        if ((width <= 0 && lakeKm2 <= 0) || WorldPlan.get(level) == null) {
            state = null;
            return;
        }
        WaterMap water = lakeKm2 > 0 ? WaterMap.get(level) : null;
        int lakeCells = (int) Math.min(Integer.MAX_VALUE, lakeKm2 * 1e6 / (LAKE_GRID * LAKE_GRID));
        // Chunk generation picks biomes through each NoiseChunk's own cached copy of the sampler, never
        // the level's, so the sampler can't identify this world. Its spawn-target list can: every copy
        // takes the overworld noise settings' own list.
        Climate.Sampler s = level.getChunkSource().randomState().sampler();
        state = new State(level.getChunkSource().getGenerator().getBiomeSource(), s.spawnTarget(), s.continentalness(), s.erosion(),
                WorldPlan.groundFunction(level),
                level.getChunkSource().getGenerator().getSeaLevel(), width, level.getSeed(), water, lakeCells);
        probe();
    }

    public static void unload() {
        state = null;
        POINTS.clear();
        COLUMNS.clear();
        TILES.clear();
    }

    /**
     * Runs {@code work} with the router's own biome picks. The world plan samples while the overworld
     * loads, before and after this class is ready; it reads the router alone so it is the same however
     * the two overlap.
     */
    public static <T> T raw(Supplier<T> work) {
        RAW.set(true);
        try {
            return work.get();
        } finally {
            RAW.set(false);
        }
    }

    /**
     * The sampler to pick this lookup's biome with: {@code sampler} itself, or one whose continentalness
     * is moved (see the class comment). Quart coordinates, as {@code getNoiseBiome} takes them.
     */
    public static Climate.Sampler adjust(Object source, int qx, int qy, int qz, Climate.Sampler sampler) {
        State st = state;
        if (st == null || (source != st.source && sampler.spawnTarget() != st.spawnTarget) || RAW.get()) return sampler;
        long key = ((long) qx << 32) ^ (qz & 0xFFFFFFFFL);
        Float c = COLUMNS.get(key);
        if (c == null) {
            c = decide(st, QuartPos.toBlock(qx), QuartPos.toBlock(qz));
            if (COLUMNS.size() > CACHE_MAX) COLUMNS.clear();
            COLUMNS.put(key, c);
        }
        if (Float.isNaN(c)) return sampler;
        if (c == BEACH) {
            int bx = QuartPos.toBlock(qx), bz = QuartPos.toBlock(qz);
            double e = st.erosion.compute(new DensityFunction.SinglePointContext(bx, QuartPos.toBlock(qy), bz));
            return new Climate.Sampler(sampler.temperature(), sampler.humidity(), DensityFunctions.constant(TO_COAST),
                    e < ROCKY_EROSION ? sampler.erosion() : DensityFunctions.constant(BEACH_EROSION), sampler.depth(),
                    DensityFunctions.constant(BEACH_WEIRDNESS), sampler.spawnTarget());
        }
        return new Climate.Sampler(sampler.temperature(), sampler.humidity(), DensityFunctions.constant(c),
                sampler.erosion(), sampler.depth(), sampler.weirdness(), sampler.spawnTarget());
    }

    /** The continentalness to pick with at block (x, z), or NaN for the router's own. */
    static float decide(State st, int x, int z) {
        long p = point(st, x, z);
        double h = Float.intBitsToFloat((int) (p >>> 32)), c = Float.intBitsToFloat((int) p);
        if (h < st.sea - 1 && c < COAST_HI && lake(st, x, z)) return (float) TO_LAKE;
        if (c < TOUCH_LO || c > TOUCH_HI || st.width <= 0) return Float.NaN;
        boolean band = c >= COAST_LO && c <= COAST_HI;
        if (h < st.sea - 1) return band ? (float) TO_OCEAN : Float.NaN;
        boolean near = nearSea(st, x, z, width(st, x, z));
        if (near && h <= st.sea + 5) return BEACH;
        if (band) return near ? Float.NaN : (float) TO_INLAND;
        if (c < COAST_LO) return (float) TO_INLAND; // dry land the router calls sea
        return Float.NaN;
    }

    /** Sea water within r blocks: ground under the sea where the router's continentalness is coastal. */
    private static boolean nearSea(State st, int x, int z, int r) {
        int gx = Math.floorDiv(x, GRID) * GRID, gz = Math.floorDiv(z, GRID) * GRID;
        int cells = r / GRID;
        long r2 = (long) r * r;
        for (int d = 1; d <= cells; d++) {
            // Rings outward, so the usual answer (sea close by, or none) comes early.
            for (int i = -d; i <= d; i++) {
                if (wet(st, gx + i * GRID, gz - d * GRID, x, z, r2) || wet(st, gx + i * GRID, gz + d * GRID, x, z, r2)) return true;
                if (i > -d && i < d && (wet(st, gx - d * GRID, gz + i * GRID, x, z, r2) || wet(st, gx + d * GRID, gz + i * GRID, x, z, r2))) return true;
            }
        }
        return false;
    }

    private static boolean wet(State st, int px, int pz, int x, int z, long r2) {
        long dx = px - x, dz = pz - z;
        if (dx * dx + dz * dz > r2) return false;
        long p = point(st, px, pz);
        return Float.intBitsToFloat((int) (p >>> 32)) < st.sea - 1 && Float.intBitsToFloat((int) p) < COAST_HI && !lake(st, px, pz);
    }

    /** Water the router calls ocean or coast: ground under the sea, continentalness under the band's top. */
    private static boolean oceanWater(State st, int x, int z) {
        long p = point(st, x, z);
        return Float.intBitsToFloat((int) (p >>> 32)) < st.sea - 1 && Float.intBitsToFloat((int) p) < COAST_HI;
    }

    /**
     * Whether the router-ocean water at block (x, z) is a lake. Its body is the nearest lake-grid cell
     * of such water within two cells; water with none that near is a pond too small for the grid, a lake.
     */
    static boolean lake(State st, int x, int z) {
        // Past the map (the world border) there is nothing to tell sea from lake by, and no one lives
        // there: the atlas samples a little beyond, where a fill would run to the size cap every time.
        if (st.water == null || !st.water.covers(x, z) || st.water.openSea(x, z)) return false;
        int cx = Math.round(x / (float) LAKE_GRID), cz = Math.round(z / (float) LAKE_GRID);
        for (int d = 0; d <= REACH_CELLS; d++) {
            for (int dz = -d; dz <= d; dz++)
                for (int dx = -d; dx <= d; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != d) continue;
                    byte s = state(st, cx + dx, cz + dz);
                    if (s == SEA) return false;
                    if (s == LAKE) return true;
                    if (s == WATER) return fill(st, cx + dx, cz + dz);
                }
        }
        return true;
    }

    private static long cell(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    /** A lake-grid cell's state, looking at the ground the first time. */
    private static byte state(State st, int cx, int cz) {
        byte[] t = TILES.computeIfAbsent(cell(cx >> 4, cz >> 4), k -> new byte[256]);
        int i = ((cz & 15) << 4) | (cx & 15);
        byte s = t[i];
        if (s != 0) return s;
        s = oceanWater(st, cx * LAKE_GRID, cz * LAKE_GRID) ? WATER : DRY;
        if (t[i] == 0) t[i] = s;
        return s;
    }

    private static void mark(int cx, int cz, byte v) {
        TILES.computeIfAbsent(cell(cx >> 4, cz >> 4), k -> new byte[256])[((cz & 15) << 4) | (cx & 15)] = v;
    }

    /**
     * Sea or lake for the body holding cell (sx, sz): flood fill over router-ocean water, each cell
     * joining any within {@link #REACH_CELLS}. It is the sea's as soon as it reaches a water-map point
     * of the sea (one every 512 blocks, so along a coast within a few hundred blocks), the open sea,
     * a cell already found to be the sea's, or more than lake_km2; else a lake. Every cell visited
     * gets the answer, and any start in a body gives the same one, whichever chunk asks first. No
     * lock: two threads in one body both work it out, to the same answer, and neither waits.
     */
    private static boolean fill(State st, int sx, int sz) {
        long t0 = System.nanoTime();
        ArrayDeque<Long> queue = new ArrayDeque<>();
        HashSet<Long> seen = new HashSet<>();
        List<Long> body = new ArrayList<>();
        long start = cell(sx, sz);
        queue.add(start);
        seen.add(start);
        boolean lake = true;
        while (!queue.isEmpty()) {
            long c = queue.poll();
            body.add(c);
            int cx = (int) (c >> 32), cz = (int) c;
            byte s = state(st, cx, cz);
            if (s == SEA || s == LAKE) {
                lake = s == LAKE;
                break;
            }
            int bx = cx * LAKE_GRID, bz = cz * LAKE_GRID;
            if (body.size() > st.lakeCells || !st.water.covers(bx, bz) || st.water.seaPoint(bx, bz) || st.water.openSea(bx, bz)) {
                lake = false;
                break;
            }
            for (int dz = -REACH_CELLS; dz <= REACH_CELLS; dz++)
                for (int dx = -REACH_CELLS; dx <= REACH_CELLS; dx++) {
                    long nb = cell(cx + dx, cz + dz);
                    if (seen.add(nb) && state(st, cx + dx, cz + dz) != DRY) queue.add(nb);
                }
        }
        byte v = lake ? LAKE : SEA;
        for (long c : body) mark((int) (c >> 32), (int) c, v);
        for (long c : queue) mark((int) (c >> 32), (int) c, v);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        if (ms > 1000 || (lake && body.size() > 64)) {
            LOGGER.debug("[beach-line] {} of {} cells at {} {} in {} ms", lake ? "lake" : "sea", body.size(),
                    sx * LAKE_GRID, sz * LAKE_GRID, ms);
        }
        return lake;
    }

    private static long point(State st, int x, int z) {
        long key = ((long) x << 32) ^ (z & 0xFFFFFFFFL);
        Long v = POINTS.get(key);
        if (v != null) return v;
        DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(x, st.sea, z);
        float h = (float) (128.0 * st.ground.compute(new DensityFunction.SinglePointContext(x, 0, z)));
        float c = (float) st.cont.compute(ctx);
        long packed = ((long) Float.floatToRawIntBits(h) << 32) | (Float.floatToRawIntBits(c) & 0xFFFFFFFFL);
        if (POINTS.size() > CACHE_MAX) POINTS.clear();
        POINTS.put(key, packed);
        return packed;
    }

    /** The beach width here: beach_width times 0.6 to 1.4, wandering over a few hundred blocks. */
    private static int width(State st, int x, int z) {
        double n = valueNoise(st.seed, x / 240.0, z / 240.0);
        return (int) Math.round(st.width * (0.6 + 0.8 * n));
    }

    private static double valueNoise(long seed, double x, double z) {
        int x0 = (int) Math.floor(x), z0 = (int) Math.floor(z);
        double fx = x - x0, fz = z - z0;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double a = hash(seed, x0, z0), b = hash(seed, x0 + 1, z0), c = hash(seed, x0, z0 + 1), d = hash(seed, x0 + 1, z0 + 1);
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fz;
    }

    private static double hash(long seed, int x, int z) {
        long h = seed ^ 0xB3AC4L ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        h = (h ^ (h >>> 31)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 29)) * 0x94D049BB133111EBL;
        return ((h ^ (h >>> 32)) >>> 11) * 0x1.0p-53;
    }

    /**
     * Dev check ({@code -Dterra_continental.beachProbe="x0 z0 x1 z1 step"}): logs a character map of
     * the decisions over an area, and the ground estimate along its middle row, without generating
     * anything. ~ sea, . land left alone, B band kept (high ground at the sea), b beach, i made
     * inland, o band made ocean, L lake.
     */
    private static void probe() {
        String spec = System.getProperty("terra_continental.beachProbe");
        State st = state;
        if (spec == null || st == null) return;
        Thread t = new Thread(() -> {
            try {
                String[] a = spec.trim().split("\\s+");
                int x0 = Integer.parseInt(a[0]), z0 = Integer.parseInt(a[1]), x1 = Integer.parseInt(a[2]),
                        z1 = Integer.parseInt(a[3]), step = Integer.parseInt(a[4]);
                StringBuilder map = new StringBuilder("[beach-probe] map\n");
                for (int z = z0; z <= z1; z += step) {
                    for (int x = x0; x <= x1; x += step) {
                        long p = point(st, x, z);
                        double h = Float.intBitsToFloat((int) (p >>> 32)), c = Float.intBitsToFloat((int) p);
                        float d = decide(st, x, z);
                        boolean band = c >= COAST_LO && c <= COAST_HI;
                        char ch = Float.isNaN(d) ? (h < st.sea - 1 ? '~' : band ? 'B' : '.')
                                : d == BEACH ? 'b' : d == (float) TO_INLAND ? 'i' : d == (float) TO_LAKE ? 'L' : 'o';
                        map.append(ch);
                    }
                    map.append('\n');
                }
                LOGGER.info(map.toString());
                int zm = (z0 + z1) / 2;
                StringBuilder row = new StringBuilder("[beach-probe] z " + zm + ": x:height:continentalness");
                for (int x = x0; x <= x1; x += step) {
                    long p = point(st, x, zm);
                    row.append(String.format(" %d:%.1f:%.3f", x, Float.intBitsToFloat((int) (p >>> 32)), Float.intBitsToFloat((int) p)));
                }
                LOGGER.info(row.toString());
            } catch (Throwable e) {
                LOGGER.error("[beach-probe] failed", e);
            }
        }, "Terra Continental beach probe");
        t.setDaemon(true);
        t.start();
    }
}
