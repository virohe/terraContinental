package com.terracontinental.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.terracontinental.TerraContinental;
import com.terracontinental.plan.LoadingStatus;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * Plays the loading steps' pictures ({@link LoadingStatus.Stage}) before the world plan's map: each
 * stage for at least {@link #MIN_STAGE} ms, its snapshots one every {@link #FRAME_MS} ms, then the
 * next. The steps run faster than that on a quick machine (the climate model takes ~2 s), so the
 * screen trails the server a little, as the map's zooms do (TI-106, the user 2026-12-12: "show the
 * model simulating").
 */
final class StageRenderer {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(TerraContinental.MOD_ID, "load_stage");
    static final long MIN_STAGE = 1800, FRAME_MS = 110;
    private static final int EMPTY = 0xFF101418;

    private static DynamicTexture texture;
    private static int texW, texH;
    private static LoadingStatus.Stage uploaded;
    private static int uploadedVersion = -1, uploadedFrame = -2;
    private static long uploadedAt;

    private static int index = -1, frame;
    /** Every stage has been played and the plan's map took over: the stages stay off. */
    private static boolean over;
    private static long since, frameSince;
    private static final long VIEW_MS = 900;
    private static LoadingStatus.Stage viewOf;
    private static double vx, vz, vs, fromX, fromZ, fromS;
    private static int toX = -1, toZ = -1, toS = -1;
    private static long viewSince;

    private StageRenderer() {}

    /** The stage on screen's title, or null when no stage is shown. */
    static String title() {
        LoadingStatus.Stage s = shown();
        if (s == null) return null;
        for (float[] m : s.marks.values()) {
            if (m[4] == 0 && !s.title.contains("giant")) return s.title + " while the giant peaks rise";
        }
        return s.title;
    }

    private static LoadingStatus.Stage shown() {
        List<LoadingStatus.Stage> st = LoadingStatus.stages();
        return index >= 0 && index < st.size() ? st.get(index) : null;
    }

    /**
     * Whether the stages still have the screen: some exist and they haven't all been played, or the
     * world plan's map isn't there to take over yet.
     */
    static boolean active(boolean planReady) {
        List<LoadingStatus.Stage> st = LoadingStatus.stages();
        if (st.isEmpty()) {
            index = -1;
            over = false;
            return false;
        }
        if (over) return false;
        long now = Util.getMillis();
        if (index < 0 || index >= st.size()) {
            index = 0;
            frame = 0;
            since = frameSince = now;
        }
        LoadingStatus.Stage s = st.get(index);
        if (frame < s.frames.size() && now - frameSince >= FRAME_MS) {
            frame++;
            frameSince = now;
        }
        boolean played = s.finished && now - since >= MIN_STAGE && frame >= s.frames.size();
        if (played && index < st.size() - 1) {
            index++;
            frame = 0;
            since = frameSince = now;
            return true;
        }
        if (played && index == st.size() - 1 && planReady) {
            over = true;
            return false;
        }
        return true;
    }

    /** Whether the stages have all been played and handed over to the plan's map. */
    static boolean over() {
        return over;
    }

    /** Draws the shown stage into the map's square at (left, top), w across. */
    static void draw(GuiGraphics g, int left, int top, int w) {
        LoadingStatus.Stage s = shown();
        g.fill(left - 1, top - 1, left + w + 1, top + w + 1, EMPTY);
        if (s == null) return;
        upload(s);
        // A new view eases in over VIEW_MS: the zoom from the whole grid onto the land.
        long now = Util.getMillis();
        if (s != viewOf) {
            viewOf = s;
            if (vs <= 0) {
                vx = s.viewX;
                vz = s.viewZ;
                vs = s.viewSize;
            }
        }
        if (s.viewX != toX || s.viewZ != toZ || s.viewSize != toS) {
            fromX = vx;
            fromZ = vz;
            fromS = vs;
            toX = s.viewX;
            toZ = s.viewZ;
            toS = s.viewSize;
            viewSince = now;
        }
        double t = Math.min(1, (now - viewSince) / (double) VIEW_MS);
        t = t * t * (3 - 2 * t);
        vx = fromX + (toX - fromX) * t;
        vz = fromZ + (toZ - fromZ) * t;
        vs = fromS + (toS - fromS) * t;
        g.blit(TEXTURE, left, top, w, w, (float) vx, (float) vz, (int) Math.round(vs), (int) Math.round(vs), s.w, s.h);
        // Marks: a cross, and a gauge filling toward its goal (green once done).
        for (float[] m : s.marks.values()) {
            double fx = ((m[0] - s.x0) / (double) s.step - vx) / vs, fz = ((m[1] - s.z0) / (double) s.step - vz) / vs;
            if (fx < 0 || fz < 0 || fx > 1 || fz > 1) continue;
            int mx = left + (int) Math.round(fx * w), mz = top + (int) Math.round(fz * w);
            boolean done = m[4] > 0;
            int col = done ? 0xFF7CE07C : 0xFFFFC857;
            g.fill(mx - 3, mz, mx + 4, mz + 1, col);
            g.fill(mx, mz - 3, mx + 1, mz + 4, col);
            int bh = 18, bx = mx + 6, by = mz - bh / 2;
            double frac = m[3] > 0 ? Math.max(0, Math.min(1, m[2] / m[3])) : 0;
            g.fill(bx - 1, by - 1, bx + 4, by + bh + 1, 0xC0000000);
            int fill = (int) Math.round(frac * bh);
            g.fill(bx, by + bh - fill, bx + 3, by + bh, col);
        }
    }

    private static void upload(LoadingStatus.Stage s) {
        int f = frame < s.frames.size() ? frame : -1;
        long now = Util.getMillis();
        boolean same = s == uploaded && f == uploadedFrame && (f >= 0 || s.version == uploadedVersion);
        if (same || (s == uploaded && f == uploadedFrame && now - uploadedAt < 100)) return;
        if (texture == null || texW != s.w || texH != s.h) {
            if (texture != null) texture.close();
            texture = new DynamicTexture(s.w, s.h, true);
            texW = s.w;
            texH = s.h;
            Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
        }
        NativeImage img = texture.getPixels();
        if (img == null) return;
        int[] px = f >= 0 ? s.frames.get(f) : s.live;
        for (int z = 0; z < s.h; z++) {
            for (int x = 0; x < s.w; x++) {
                int c = px[z * s.w + x];
                if (c == 0) c = EMPTY;
                // NativeImage takes ABGR.
                img.setPixelRGBA(x, z, (c & 0xFF00FF00) | ((c >> 16) & 0xFF) | ((c & 0xFF) << 16));
            }
        }
        texture.upload();
        uploaded = s;
        uploadedFrame = f;
        uploadedVersion = s.version;
        uploadedAt = now;
    }

    /** A new world (or a retry): forget what was played. */
    static void reset() {
        viewOf = null;
        vs = 0;
        toX = toZ = toS = -1;
        index = -1;
        over = false;
        frame = 0;
        uploaded = null;
    }
}
