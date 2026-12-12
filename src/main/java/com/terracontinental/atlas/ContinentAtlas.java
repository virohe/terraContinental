package com.terracontinental.atlas;

import com.mojang.logging.LogUtils;
import com.terracontinental.config.TerraConfig;
import com.terracontinental.plan.WorldPlan;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The whole overworld at a glance: every point on a {@link #STEP}-block lattice out to the soft
 * world border, land or sea, with its ground height, and the land split into named continents.
 *
 * <p>The world is finite in practice: past {@code border_radius} the continent shaping fades the
 * continentalness to deep ocean, so a scan out to the border plus two transition widths sees all
 * the land there is. Land is the loading map's test (the biome at sea level is not an ocean), so
 * the atlas, the loading map and /terracontinental villages agree on where the coast is.</p>
 *
 * <p>A <b>continent</b> is land of at least {@link #CONTINENT_KM2} (see {@link #label}); the
 * names are the Cobblemon starter regions, shuffled by the seed and handed out nearest the
 * origin first, so a world's names never change. Smaller land is an island: shown on the map,
 * pregenerated with a continent whose coast is near ({@link PregenMask}).</p>
 *
 * <p>Built once per world (~15 s on 16 threads) and kept in {@code <world>/data/}.</p>
 */
public final class ContinentAtlas {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final int STEP = 512;
    /** The chart being built: 0 to 1 while its points are sampled, -1 when none is (AtlasServer's sweep). */
    public static volatile float progress = -1f;
    /** Land at least this big is a continent; two of them never merge (the user, 2026-12-12). */
    public static final double CONTINENT_KM2 = 150.0;
    /** Bump when the file layout or the land test changes: older files are rebuilt. */
    private static final int VERSION = 1;
    /** Points (of STEP blocks) of sea across which small land still belongs to a continent: ~1.5 km. */
    static final int BRIDGE = 3;
    private static final String FILE = "terra_continental_atlas.dat";

    /** Placeholder names (user, 2026-11-16): the regions on Cobblemon's starter screen. */
    public static final List<String> NAMES = List.of(
            "Kanto", "Johto", "Hoenn", "Sinnoh", "Unova", "Kalos", "Alola", "Galar", "Paldea", "Hisui");

    public record Continent(int id, String name, double areaKm2, int centerX, int centerZ,
                            int minX, int minZ, int maxX, int maxZ) {
        /** Command-friendly key: the name in lower case ("kanto"). */
        public String key() {
            return name.toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
        }
    }

    public final long seed;
    public final int half, n, sea;
    /** Ground height (blocks) per point; land and sea alike. */
    public final short[] height;
    /** 0 sea, otherwise 1 + index of the land component (continent or island) the point is on. */
    public final int[] label;
    /** Area per component in points, indexed by label - 1. */
    public final int[] componentCells;
    /** Continent index per component (label - 1), or -1 for an island. */
    public final int[] componentContinent;
    public final List<Continent> continents;

    private static volatile ContinentAtlas cached;
    private static volatile CompletableFuture<ContinentAtlas> building;

    private ContinentAtlas(long seed, int half, int sea, short[] height, int[] label, int[] componentCells,
                           int[] componentContinent, List<Continent> continents) {
        this.seed = seed;
        this.half = half;
        this.n = 2 * half + 1;
        this.sea = sea;
        this.height = height;
        this.label = label;
        this.componentCells = componentCells;
        this.componentContinent = componentContinent;
        this.continents = continents;
    }

    // -- access -----------------------------------------------------------------------------------

    /**
     * This world's atlas: from memory, else from the world's data folder, else built in the
     * background. Completes on a worker thread; callers on the server thread hop back themselves.
     */
    public static CompletableFuture<ContinentAtlas> get(ServerLevel level) {
        long seed = level.getSeed();
        int half = extent() / STEP;
        ContinentAtlas a = cached;
        if (a != null && a.seed == seed && a.half == half) return CompletableFuture.completedFuture(a);
        synchronized (ContinentAtlas.class) {
            if (building != null && !building.isDone()) return building;
            Path file = level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE);
            building = CompletableFuture.supplyAsync(() -> {
                ContinentAtlas loaded = read(file, seed, half);
                if (loaded != null) {
                    cached = loaded;
                    return loaded;
                }
                try {
                    ContinentAtlas built = build(level, seed, half);
                    write(file, built);
                    cached = built;
                    return built;
                } finally {
                    progress = -1f;
                }
            }, net.minecraft.Util.backgroundExecutor());
            return building;
        }
    }

    /** The atlas if it's already in memory for this world, else null (and nothing starts). */
    @Nullable
    public static ContinentAtlas ifReady(ServerLevel level) {
        ContinentAtlas a = cached;
        return a != null && a.seed == level.getSeed() && a.half == extent() / STEP ? a : null;
    }

    /** Blocks out from (0, 0) the atlas covers: the soft border plus two of its widths. */
    static int extent() {
        int border = 150_000, width = 10_000;
        try {
            if (TerraConfig.SPEC.isLoaded()) {
                border = TerraConfig.BORDER_RADIUS.get();
                width = TerraConfig.TRANSITION_WIDTH.get();
            }
        } catch (Throwable ignored) {
        }
        return Math.min(400_000, border + 2 * width);
    }

    public int index(int bx, int bz) {
        int ix = Math.floorDiv(bx + STEP / 2, STEP) + half, iz = Math.floorDiv(bz + STEP / 2, STEP) + half;
        return ix < 0 || iz < 0 || ix >= n || iz >= n ? -1 : iz * n + ix;
    }

    public int blockX(int i) {
        return (i % n - half) * STEP;
    }

    public int blockZ(int i) {
        return (i / n - half) * STEP;
    }

    /** The continent at (x, z): on its land, or failing that, the one whose coast is nearest within 4 km. */
    @Nullable
    public Continent continentAt(int bx, int bz) {
        int i = index(bx, bz);
        if (i >= 0 && label[i] > 0) {
            int c = componentContinent[label[i] - 1];
            if (c >= 0) return continents.get(c);
        }
        int ix = Math.floorDiv(bx + STEP / 2, STEP) + half, iz = Math.floorDiv(bz + STEP / 2, STEP) + half;
        int reach = 4000 / STEP;
        Continent best = null;
        long bestD = Long.MAX_VALUE;
        for (int dz = -reach; dz <= reach; dz++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int jx = ix + dx, jz = iz + dz;
                if (jx < 0 || jz < 0 || jx >= n || jz >= n) continue;
                int l = label[jz * n + jx];
                if (l == 0 || componentContinent[l - 1] < 0) continue;
                long d = (long) dx * dx + (long) dz * dz;
                if (d < bestD && d <= (long) reach * reach) {
                    bestD = d;
                    best = continents.get(componentContinent[l - 1]);
                }
            }
        }
        return best;
    }

    @Nullable
    public Continent byKey(String key) {
        for (Continent c : continents) if (c.key().equalsIgnoreCase(key)) return c;
        return null;
    }

    // -- building ---------------------------------------------------------------------------------

    private static ContinentAtlas build(ServerLevel level, long seed, int half) {
        long t0 = System.nanoTime();
        int n = 2 * half + 1;
        var gen = level.getChunkSource().getGenerator();
        BiomeSource bs = gen.getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        int sea = gen.getSeaLevel();
        DensityFunction ground = WorldPlan.groundFunction(level);
        short[] height = new short[n * n];
        boolean[] land = new boolean[n * n];
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        float total = n * (float) n;
        progress = 0f;
        IntStream.range(0, n * n).parallel().forEach(i -> {
            int d = done.incrementAndGet();
            if ((d & 1023) == 0) progress = 0.9f * d / total;
            int x = (i % n - half) * STEP, z = (i / n - half) * STEP;
            double depth = ground.compute(new DensityFunction.SinglePointContext(x, 0, z));
            height[i] = (short) Math.max(-2000, Math.min(4000, Math.round(128.0 * depth)));
            land[i] = !WorldPlan.isOcean(bs.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea),
                    QuartPos.fromBlock(z), sampler));
        });
        long t1 = System.nanoTime();
        progress = 0.9f;
        ContinentAtlas atlas = label(seed, half, sea, height, land);
        LOGGER.info("[atlas] {} points ({} km across) sampled in {} ms; {} continents, {} islands: {}",
                n * n, Math.round(n * (double) STEP / 1000.0), (t1 - t0) / 1_000_000L,
                atlas.continents.size(), atlas.componentCells.length - atlas.continents.size(),
                atlas.continents.stream().map(c -> c.name() + " " + Math.round(c.areaKm2()) + " km2 @ "
                        + c.centerX() + "," + c.centerZ()).toList());
        return atlas;
    }

    /**
     * Splits the land into pieces and names the continents. Pure: the tests call it.
     *
     * <p>The rule (the user, 2026-12-12, after world 98 chained two continent-sized landmasses
     * through the island between them into one "Alola"): land is a continent when it is at least
     * {@link #CONTINENT_KM2}, and two such landmasses never become one. A piece of land joined to
     * the rest only by a neck under ~1 km wide splits there when both sides are continent-sized.
     * Smaller land within {@link #BRIDGE} points of a continent's coast belongs to the nearest one;
     * small land farther out is an island, or with its neighbours an island group, which counts as a
     * continent only if together it reaches the size.</p>
     */
    static ContinentAtlas label(long seed, int half, int sea, short[] height, boolean[] land) {
        int n = 2 * half + 1, nn = n * n;
        double cellKm2 = (double) STEP * STEP / 1e6;
        int bigCells = (int) Math.ceil(CONTINENT_KM2 / cellKm2);

        // 1. Pieces: 4-connected land.
        int[] piece = new int[nn];
        int pieces = flood(land, piece, n);

        // 2. Necks: erode the land by one point; cores are what is left. Each piece's land goes to its
        // nearest core; where two or more cores hold continent-sized land the piece splits between them.
        boolean[] coreLand = new boolean[nn];
        for (int i = 0; i < nn; i++) {
            if (!land[i]) continue;
            int ix = i % n, iz = i / n;
            coreLand[i] = ix > 0 && iz > 0 && ix < n - 1 && iz < n - 1
                    && land[i - 1] && land[i + 1] && land[i - n] && land[i + n];
        }
        int[] core = new int[nn];
        int cores = flood(coreLand, core, n);
        int[] owner = nearest(land, core, n);
        int[] coreCells = new int[cores + 1];
        for (int i = 0; i < nn; i++) if (owner[i] > 0) coreCells[owner[i]]++;
        // The continent-sized cores of each piece.
        int[] bigCoresInPiece = new int[pieces + 1];
        int[] corePiece = new int[cores + 1];
        for (int i = 0; i < nn; i++) if (core[i] > 0) corePiece[core[i]] = piece[i];
        for (int k = 1; k <= cores; k++) if (coreCells[k] >= bigCells) bigCoresInPiece[corePiece[k]]++;
        int[] seedsBig = new int[nn];
        boolean anySplit = false;
        for (int i = 0; i < nn; i++) {
            if (core[i] > 0 && coreCells[core[i]] >= bigCells && bigCoresInPiece[piece[i]] >= 2) {
                seedsBig[i] = core[i];
                anySplit = true;
            }
        }
        // Units: a piece, or a continent-sized part of a split piece.
        int[] unitOf = new int[nn];
        int units;
        {
            int[] splitOwner = anySplit ? nearest(land, seedsBig, n) : new int[nn];
            java.util.Map<Long, Integer> ids = new java.util.HashMap<>();
            for (int i = 0; i < nn; i++) {
                if (!land[i]) continue;
                long key = bigCoresInPiece[piece[i]] >= 2 && splitOwner[i] > 0
                        ? -splitOwner[i] : piece[i];
                Integer id = ids.get(key);
                if (id == null) {
                    id = ids.size() + 1;
                    ids.put(key, id);
                }
                unitOf[i] = id;
            }
            units = ids.size();
        }
        int[] cells = new int[units];
        for (int i = 0; i < nn; i++) if (unitOf[i] > 0) cells[unitOf[i] - 1]++;

        // 3. Groups: every continent-sized unit is its own; small units join the nearest continent
        // within BRIDGE points, else group with the small units near them.
        int[] group = new int[units];
        for (int u = 0; u < units; u++) group[u] = u;
        int[] attach = new int[units];
        long[] attachD = new long[units];
        Arrays.fill(attach, -1);
        Arrays.fill(attachD, Long.MAX_VALUE);
        for (int i = 0; i < nn; i++) {
            int u = unitOf[i] - 1;
            if (u < 0 || cells[u] >= bigCells) continue;
            int ix = i % n, iz = i / n;
            for (int dz = -BRIDGE; dz <= BRIDGE; dz++) {
                int jz = iz + dz;
                if (jz < 0 || jz >= n) continue;
                for (int dx = -BRIDGE; dx <= BRIDGE; dx++) {
                    int jx = ix + dx;
                    if (jx < 0 || jx >= n) continue;
                    int v = unitOf[jz * n + jx] - 1;
                    if (v < 0 || v == u) continue;
                    long d = (long) dx * dx + (long) dz * dz;
                    if (cells[v] >= bigCells) {
                        if (d < attachD[u]) {
                            attachD[u] = d;
                            attach[u] = v;
                        }
                    }
                }
            }
        }
        for (int u = 0; u < units; u++) if (attach[u] >= 0) group[u] = attach[u];
        // Small units with no continent near: union with small neighbours that also have none.
        for (int i = 0; i < nn; i++) {
            int u = unitOf[i] - 1;
            if (u < 0 || cells[u] >= bigCells || attach[u] >= 0) continue;
            int ix = i % n, iz = i / n;
            for (int dz = -BRIDGE; dz <= BRIDGE; dz++) {
                int jz = iz + dz;
                if (jz < 0 || jz >= n) continue;
                for (int dx = -BRIDGE; dx <= BRIDGE; dx++) {
                    int jx = ix + dx;
                    if (jx < 0 || jx >= n) continue;
                    int v = unitOf[jz * n + jx] - 1;
                    if (v < 0 || v == u || cells[v] >= bigCells || attach[v] >= 0) continue;
                    int ru = find(group, u), rv = find(group, v);
                    if (ru != rv) group[Math.max(ru, rv)] = Math.min(ru, rv);
                }
            }
        }
        for (int u = 0; u < units; u++) if (attach[u] < 0) group[u] = find(group, u);

        // 4. Totals per group root.
        long[] gCells = new long[units], gx = new long[units], gz = new long[units];
        int[] gMinX = new int[units], gMinZ = new int[units], gMaxX = new int[units], gMaxZ = new int[units];
        Arrays.fill(gMinX, Integer.MAX_VALUE);
        Arrays.fill(gMinZ, Integer.MAX_VALUE);
        Arrays.fill(gMaxX, Integer.MIN_VALUE);
        Arrays.fill(gMaxZ, Integer.MIN_VALUE);
        for (int i = 0; i < nn; i++) {
            int u = unitOf[i] - 1;
            if (u < 0) continue;
            int g = group[u], ix = i % n, iz = i / n;
            gCells[g]++;
            gx[g] += ix;
            gz[g] += iz;
            gMinX[g] = Math.min(gMinX[g], ix);
            gMaxX[g] = Math.max(gMaxX[g], ix);
            gMinZ[g] = Math.min(gMinZ[g], iz);
            gMaxZ[g] = Math.max(gMaxZ[g], iz);
        }
        List<Integer> big = new ArrayList<>();
        for (int g = 0; g < units; g++) if (group[g] == g && gCells[g] >= bigCells) big.add(g);
        // Nearest the origin first, so the spawn continent is always handed the first name.
        big.sort(Comparator.comparingDouble(g -> {
            double cx = (double) gx[g] / gCells[g] - half, cz = (double) gz[g] / gCells[g] - half;
            return cx * cx + cz * cz;
        }));
        List<String> names = new ArrayList<>(NAMES);
        Collections.shuffle(names, new Random(seed ^ 0x5DEECE66DL ^ 0x7E44A1C0FFEEL));
        List<Continent> continents = new ArrayList<>();
        int[] groupContinent = new int[units];
        Arrays.fill(groupContinent, -1);
        for (int k = 0; k < big.size(); k++) {
            int g = big.get(k);
            String name = k < names.size() ? names.get(k) : "Continent " + (k + 1);
            int cx = (int) Math.round(((double) gx[g] / gCells[g] - half) * STEP);
            int cz = (int) Math.round(((double) gz[g] / gCells[g] - half) * STEP);
            continents.add(new Continent(k, name, gCells[g] * cellKm2, cx, cz,
                    (gMinX[g] - half) * STEP - STEP / 2, (gMinZ[g] - half) * STEP - STEP / 2,
                    (gMaxX[g] - half) * STEP + STEP / 2, (gMaxZ[g] - half) * STEP + STEP / 2));
            groupContinent[g] = k;
        }
        int[] componentContinent = new int[units];
        for (int u = 0; u < units; u++) componentContinent[u] = groupContinent[group[u]];
        return new ContinentAtlas(seed, half, sea, height, unitOf, cells, componentContinent,
                List.copyOf(continents));
    }

    /** 4-connected components of {@code on}, numbered from 1 into {@code out}; returns how many. */
    private static int flood(boolean[] on, int[] out, int n) {
        int count = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int s = 0; s < on.length; s++) {
            if (!on[s] || out[s] != 0) continue;
            out[s] = ++count;
            q.add(s);
            while (!q.isEmpty()) {
                int i = q.poll(), ix = i % n, iz = i / n;
                if (ix > 0) visit(i - 1, on, out, count, q);
                if (ix < n - 1) visit(i + 1, on, out, count, q);
                if (iz > 0) visit(i - n, on, out, count, q);
                if (iz < n - 1) visit(i + n, on, out, count, q);
            }
        }
        return count;
    }

    /** Each land point labelled with the seed label reached first growing over land (4-connected). */
    private static int[] nearest(boolean[] land, int[] seeds, int n) {
        int[] out = new int[land.length];
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int i = 0; i < land.length; i++) {
            if (seeds[i] > 0) {
                out[i] = seeds[i];
                q.add(i);
            }
        }
        while (!q.isEmpty()) {
            int i = q.poll(), ix = i % n, iz = i / n;
            if (ix > 0) visit(i - 1, land, out, out[i], q);
            if (ix < n - 1) visit(i + 1, land, out, out[i], q);
            if (iz > 0) visit(i - n, land, out, out[i], q);
            if (iz < n - 1) visit(i + n, land, out, out[i], q);
        }
        return out;
    }

    private static int find(int[] parent, int u) {
        while (parent[u] != u) {
            parent[u] = parent[parent[u]];
            u = parent[u];
        }
        return u;
    }

    private static void visit(int j, boolean[] on, int[] label, int id, ArrayDeque<Integer> q) {
        if (on[j] && label[j] == 0) {
            label[j] = id;
            q.add(j);
        }
    }

    // -- file -------------------------------------------------------------------------------------

    @Nullable
    private static ContinentAtlas read(Path file, long seed, int half) {
        if (!Files.isRegularFile(file)) return null;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != VERSION || in.readLong() != seed || in.readInt() != half) return null;
            int sea = in.readInt();
            int n = 2 * half + 1;
            short[] height = new short[n * n];
            boolean[] land = new boolean[n * n];
            for (int i = 0; i < n * n; i++) height[i] = in.readShort();
            for (int i = 0; i < n * n; i++) land[i] = in.readBoolean();
            return label(seed, half, sea, height, land);
        } catch (IOException e) {
            LOGGER.warn("[atlas] couldn't read {}, rebuilding: {}", file, e.toString());
            return null;
        }
    }

    private static void write(Path file, ContinentAtlas a) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(FILE + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(VERSION);
                out.writeLong(a.seed);
                out.writeInt(a.half);
                out.writeInt(a.sea);
                for (short h : a.height) out.writeShort(h);
                for (int l : a.label) out.writeBoolean(l > 0);
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.warn("[atlas] couldn't save {}: {}", file, e.toString());
        }
    }
}
