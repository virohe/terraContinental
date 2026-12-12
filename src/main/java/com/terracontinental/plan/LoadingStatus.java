package com.terracontinental.plan;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * What the world-loading screen says while the server works after the spawn area is ready: a line
 * of text, the spot being checked right now, the spots that were chosen and built, and the
 * planned villages. Written by the
 * server thread (Terra Towns' spawn-hamlet search posts here through its own bridge, so it needs
 * no compile-time link to this mod), read by the render thread; single player only, same JVM.
 *
 * <p>Plain Java types on purpose: callers reach these methods by reflection.
 */
public final class LoadingStatus {

    private static volatile String message;
    private static volatile int[] probe;
    private static final List<int[]> chosen = new CopyOnWriteArrayList<>();
    private static final List<int[]> built = new CopyOnWriteArrayList<>();
    private static final List<int[]> villages = new CopyOnWriteArrayList<>();
    private static final List<int[]> buildOrder = new CopyOnWriteArrayList<>();
    private static final List<String> warnings = new CopyOnWriteArrayList<>();
    private static final List<int[]> villageCandidates = new CopyOnWriteArrayList<>();
    private static final List<int[]> villageRejected = new CopyOnWriteArrayList<>();
    private static volatile int[] villageProbe;
    private static volatile int villageTarget;
    private static volatile boolean villagesDone;
    private static volatile boolean retry;
    private static volatile boolean savedPlanStale;

    private LoadingStatus() {}

    /** The line shown under the map; null for the default. */
    public static void message(String text) {
        message = text;
    }

    /** The block column being checked now. */
    public static void probe(int x, int z) {
        probe = new int[] {x, z};
    }

    /** A checked column that qualified: drawn as a lasting hollow marker until it's built. */
    public static void chosen(int x, int z) {
        chosen.add(new int[] {x, z});
        probe = null;
    }

    /**
     * A chosen spot now has its hamlet: its marker fills in. Found and built look different (the
     * user, 2026-10-31); a spot that was never reported as chosen is added as built.
     */
    public static void built(int x, int z) {
        chosen.removeIf(c -> c[0] == x && c[1] == z);
        built.add(new int[] {x, z});
        int[] p = probe;
        if (p != null && p[0] == x && p[1] == z) probe = null;
    }

    /**
     * A hamlet is being built here now: the map zooms in on it until it's {@link #built}, then back
     * out (the user, 2026-10-31). Kept in order so the zoom can play them one after another even
     * when the building runs ahead of the animation.
     */
    public static void building(int x, int z) {
        probe = new int[] {x, z};
        buildOrder.add(new int[] {x, z});
    }

    public static List<int[]> buildOrder() {
        return buildOrder;
    }

    public static boolean isBuilt(int x, int z) {
        for (int[] b : built) {
            if (b[0] == x && b[1] == z) return true;
        }
        return false;
    }

    /** A village the spawn-village planner placed. */
    public static void village(int x, int z) {
        villages.add(new int[] {x, z});
    }

    /**
     * A warning for the line under the status: the planners judged this world's spawn continent
     * poorly laid out, so the player may want a new seed (the user, 2026-11-10). Shown once each.
     */
    public static void warn(String text) {
        if (text != null && !warnings.contains(text)) warnings.add(text);
    }

    public static List<String> warnings() {
        return warnings;
    }

    /**
     * A saved world's plan files were made by other mod versions or settings, so this load works
     * them out again (each Terra Continental release does this once per world).
     */
    public static void savedPlanStale() {
        savedPlanStale = true;
    }

    public static boolean isSavedPlanStale() {
        return savedPlanStale;
    }

    /** The player asked to throw this world away and try a new seed. */
    public static void requestRetry() {
        retry = true;
    }

    public static boolean retryRequested() {
        return retry;
    }

    // -- the village planner, shown live (the user, 2026-11-10: "I want to watch and see how the
    // program runs"). Written from a chunk worker, read by the render thread.

    /** The planner is starting: how many villages it aims for. */
    public static void villagePlanStart(int target) {
        villageTarget = target;
        villagesDone = false;
        stages.clear();
        prep = 0;
    }

    /** A spot on the continent that a village type accepts: a faint dot until the plan is done. */
    public static void villageCandidate(int x, int z) {
        villageCandidates.add(new int[] {x, z});
    }

    /** The spot the planner is checking now (steepness, water, structure fit). */
    public static void villageProbe(int x, int z) {
        villageProbe = new int[] {x, z};
    }

    /** A checked spot that failed. */
    public static void villageRejected(int x, int z) {
        villageRejected.add(new int[] {x, z});
    }

    /** The plan is finished (or gave up): the candidates and probe go, the villages stay. */
    public static void villagePlanDone() {
        villageProbe = null;
        villagesDone = true;
    }

    public static List<int[]> villageCandidates() {
        return villageCandidates;
    }

    public static List<int[]> villageRejectedSpots() {
        return villageRejected;
    }

    public static int[] villageProbe() {
        return villageProbe;
    }

    public static int villageTarget() {
        return villageTarget;
    }

    public static boolean villagesDone() {
        return villagesDone;
    }

    /** Nothing is being checked (the search moved on to building). */
    public static void clearProbe() {
        probe = null;
    }

    public static void reset() {
        message = null;
        probe = null;
        chosen.clear();
        built.clear();
        villages.clear();
        buildOrder.clear();
        warnings.clear();
        retry = false;
        savedPlanStale = false;
        villageCandidates.clear();
        villageRejected.clear();
        villageProbe = null;
        villageTarget = 0;
        villagesDone = false;
    }

    public static String message() {
        return message;
    }

    public static int[] currentProbe() {
        return probe;
    }

    public static List<int[]> chosenSpots() {
        return chosen;
    }

    public static List<int[]> builtSpots() {
        return built;
    }

    public static List<int[]> villageSpots() {
        return villages;
    }

    // -- stage pictures (TI-106) ------------------------------------------------------------------
    // The user, 2026-12-12: "as much transparency as possible": the land drawn as it's worked out,
    // in the order it's worked out, and each later step shown doing its work. Each step that takes
    // part posts a stage: a picture on a world grid that it paints as it goes (and, for a step that
    // evolves a whole field, snapshots to play back). The loading screen plays the stages in order,
    // each long enough to see, before the world plan's map.

    /** One step's picture: an ARGB grid over the world from (x0, z0), step blocks a pixel. */
    public static final class Stage {
        public final String title;
        public final int w, h, x0, z0, step;
        /** What has been painted so far; 0 is not painted yet. */
        public final int[] live;
        /** Snapshots of {@link #live} taken as a field evolves, played back in order. */
        public final List<int[]> frames = new CopyOnWriteArrayList<>();
        /** Points of interest: {x, z, value, goal, done (0/1)}, keyed by position. */
        public final java.util.Map<Long, float[]> marks = new java.util.concurrent.ConcurrentHashMap<>();
        public volatile int version;
        public volatile boolean finished;
        /** The part of the picture to show, in pixels: a square from (viewX, viewZ), viewSize across. */
        public volatile int viewX, viewZ, viewSize;

        Stage(String title, int w, int h, int x0, int z0, int step, int[] from) {
            this.title = title;
            this.w = w;
            this.h = h;
            this.x0 = x0;
            this.z0 = z0;
            this.step = step;
            this.live = from != null && from.length == w * h ? from.clone() : new int[w * h];
            this.viewSize = Math.max(w, h);
        }
    }

    /** Snapshots kept per stage: enough to show a field moving, without holding hundreds of MB. */
    public static final int MAX_FRAMES = 24;
    private static final List<Stage> stages = new CopyOnWriteArrayList<>();

    /** Starts a stage: its picture is blank until painted. Its title is the status line while shown. */
    public static void stage(String title, int w, int h, int x0, int z0, int step) {
        begin(new Stage(title, w, h, x0, z0, step, null));
    }

    /** Starts a stage over the last one's picture (same grid): a step that works on what was drawn. */
    public static void stageOverLast(String title) {
        Stage last = current();
        if (last == null) return;
        begin(new Stage(title, last.w, last.h, last.x0, last.z0, last.step, last.live));
    }

    private static void begin(Stage s) {
        // Only a client's loading screen shows them, and only it clears them (reset): a dedicated
        // server would keep every world's pictures and frames, tens of MB, for nothing.
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isDedicatedServer()) return;
        Stage last = current();
        if (last != null) {
            last.finished = true;
            if (last.w == s.w && last.h == s.h && last.x0 == s.x0 && last.z0 == s.z0 && last.step == s.step) {
                s.viewX = last.viewX;
                s.viewZ = last.viewZ;
                s.viewSize = last.viewSize;
            }
            // Steps overlap: the climate starts measuring the land while the giant peaks are still
            // being solved (rig, 2026-12-12: the giants' picture was up 3 s of their 40). Gauges
            // still filling move onto the new picture and keep filling there.
            boolean open = false;
            for (float[] m : last.marks.values()) open |= m[4] == 0;
            if (open) s.marks.putAll(last.marks);
        }
        stages.add(s);
    }

    /** The stage being painted, or null. */
    public static Stage current() {
        return stages.isEmpty() ? null : stages.get(stages.size() - 1);
    }

    /**
     * Shows only a square of the current stage's picture (pixels), and of the stages after it on the
     * same grid: the climate's 300 km grid is mostly sea, its continents specks at full size.
     */
    public static void view(int px, int pz, int size) {
        Stage s = current();
        if (s == null) return;
        s.viewX = px;
        s.viewZ = pz;
        s.viewSize = size;
    }

    public static void paint(int i, int argb) {
        Stage s = current();
        if (s == null || s.finished || i < 0 || i >= s.live.length) return;
        s.live[i] = argb;
        s.version++;
    }

    /** Paints the whole picture at once. */
    public static void paintAll(int[] argb) {
        Stage s = current();
        if (s == null || s.finished || argb.length != s.live.length) return;
        System.arraycopy(argb, 0, s.live, 0, argb.length);
        s.version++;
    }

    /** Keeps the picture as it stands as a frame to play back. */
    public static void snapshot() {
        Stage s = current();
        if (s != null && !s.finished && s.frames.size() < MAX_FRAMES) s.frames.add(s.live.clone());
    }

    /** A point of interest at (x, z) with a gauge: value of goal (a giant's height while it's solved). */
    public static void mark(int x, int z, float value, float goal, boolean done) {
        Stage s = current();
        if (s == null || s.finished) return;
        s.marks.put(((long) x << 32) ^ (z & 0xFFFFFFFFL), new float[] {x, z, value, goal, done ? 1 : 0});
        s.version++;
    }

    /** The last stage is done: the screen moves on once it has been shown. */
    public static void stagesDone() {
        Stage s = current();
        if (s != null) s.finished = true;
    }

    public static List<Stage> stages() {
        return stages;
    }

    private static volatile float prep;

    /**
     * How far the steps before the world plan have got, 0 to 1, as the steps themselves estimate it
     * (rig, 2026-12-12: spawn steering ~4 s, giant peaks ~43 s, climate ~3 s): the percentage above
     * the map counts them, so it no longer sits at 0% through the first minute.
     */
    public static void prepProgress(float p) {
        prep = Math.max(prep, Math.min(1f, p));
    }

    public static float prepProgress() {
        return prep;
    }
}
