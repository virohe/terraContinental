package com.terracontinental.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.terracontinental.atlas.AtlasStatus;
import com.terracontinental.atlas.ContinentDetailPayload;
import com.terracontinental.atlas.WorldMapPayload;
import com.terracontinental.plan.WorldPlan;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.PageButton;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The World Atlas as an open book (user, 2026-11-28): the vanilla book page twice, the left one
 * mirrored, no Done button (E or Esc closes it).
 *
 * <ul>
 *   <li>Spread 0: the world map on the left (drag, scroll to zoom, hover a continent, click one to
 *       turn to it) and the world's facts on the right: land, ocean, the continents, the running
 *       pregen.</li>
 *   <li>Then a spread per continent, alphabetical: its own finer map (zooms out no further than the
 *       whole continent) and its facts, pregen status and discovered-village tracker. Clicking
 *       "Not pregenerated" opens the estimate with Confirm and Cancel.</li>
 * </ul>
 *
 * Text is drawn at the GUI's own scale (crisp) on pages scaled to fill the screen.
 */
public final class AtlasBookScreen extends Screen {
    private static final ResourceLocation BOOK = ResourceLocation.withDefaultNamespace("textures/gui/book.png");
    private static final ResourceLocation WORLD_TEX = ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_world");
    private static final ResourceLocation DETAIL_TEX = ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_detail");

    // The page in book.png: u 20..166 from the spine outward, v 0..182. Text area as in vanilla's reader.
    private static final int PAGE_U0 = 20, PAGE_W = 146, PAGE_H = 182, IN_X0 = 16, IN_X1 = 134, IN_Y0 = 14, IN_Y1 = 166;
    private static final int INK = 0xFF000000, HEAD = 0xFF4A2A10, MUTED = 0xFF6E5A40, LINK = 0xFF1F4F8F,
            LINK_HOVER = 0xFF3F7FD0, GOOD = 0xFF2E6B1F, BAD = 0xFF9B1C1C, PAPER = 0xFFF3E9D2, FRAME = 0xFF5A3A1A;
    private static final int LINE = 10, FOOTER = 16;

    /** Measured on the Sinnoh pregen: 28.7 GB of region files and 14.3 GB of LODs for 1,554,880 chunks. */
    private static final double REGION_BYTES_PER_CHUNK = 18_460, LOD_BYTES_PER_CHUNK = 9_200;

    private final WorldMapPayload data;
    private final int n;
    private final byte[] heights, owners;
    /** Continent indices in alphabetical order: spread k (k >= 1) is order.get(k - 1). */
    private final List<Integer> order = new ArrayList<>();
    private final double landKm2, oceanPct;
    private AtlasStatus status;

    private int spread;
    private boolean villagesOpen;
    private int villageScroll;
    @org.jetbrains.annotations.Nullable
    private String popup;

    // Geometry, set in init().
    private float s, cx, top;
    private DynamicTexture worldTexture;
    private int worldPainted = -2;

    // Detail maps by continent key, and the one on the detail texture.
    private final Map<String, Detail> details = new HashMap<>();
    private final java.util.Set<String> asked = new java.util.HashSet<>();
    private DynamicTexture detailTexture;
    private String detailOn;

    /** A map view per spread: centre block x, z and blocks per screen pixel. */
    private final Map<Integer, double[]> views = new HashMap<>();
    private boolean dragging;
    private double pressX, pressY;
    private int hovered = -1;
    private int ticks;

    private PageButton back, forward;
    private Button confirm, cancel;

    private record Link(int x0, int y0, int x1, int y1, Runnable action) {
    }

    private final List<Link> links = new ArrayList<>();

    private record Detail(ContinentDetailPayload p, short[] h, byte[] o) {
    }

    public AtlasBookScreen(WorldMapPayload data) {
        super(Component.literal("World Atlas"));
        this.data = data;
        this.n = data.n();
        byte[][] u = data.unpack();
        this.heights = u[0];
        this.owners = u[1];
        this.status = data.status();
        for (int i = 0; i < data.continents().size(); i++) order.add(i);
        order.sort(Comparator.comparing(i -> data.continents().get(i).name(), String.CASE_INSENSITIVE_ORDER));
        double cellKm2 = (double) data.step() * data.step() / 1e6;
        long land = 0, inBorder = 0, seaIn = 0;
        long r2 = (long) data.border() * data.border();
        for (int i = 0; i < n * n; i++) {
            boolean isLand = owners[i] != 0;
            if (isLand) land++;
            long x = (long) (i % n - data.half()) * data.step(), z = (long) (i / n - data.half()) * data.step();
            if (x * x + z * z <= r2) {
                inBorder++;
                if (!isLand) seaIn++;
            }
        }
        this.landKm2 = land * cellKm2;
        this.oceanPct = inBorder == 0 ? 0 : 100.0 * seaIn / inBorder;
    }

    // -- from the server --------------------------------------------------------------------------

    void status(AtlasStatus st) {
        this.status = st;
        if (popup != null && st.job() != null && st.job().key().equals(popup)) closePopup();
    }

    void detail(ContinentDetailPayload p) {
        Object[] u = p.unpack();
        details.put(p.key(), new Detail(p, (short[]) u[0], (byte[]) u[1]));
        detailOn = null; // repaint if it's the one on show
    }

    // -- layout -----------------------------------------------------------------------------------

    @Override
    protected void init() {
        s = Math.max(0.75f, Math.min((width - 16) / (2f * PAGE_W), (height - 12) / (float) PAGE_H));
        cx = width / 2f;
        top = (height - PAGE_H * s) / 2f;
        if (worldTexture == null) {
            worldTexture = new DynamicTexture(n, n, false);
            worldPainted = -2;
            Minecraft.getInstance().getTextureManager().register(WORLD_TEX, worldTexture);
        }
        views.clear();
        int fy = (int) (y1() - 13);
        back = addRenderableWidget(new PageButton((int) lx0(), fy, false, b -> turn(spread - 1), true));
        forward = addRenderableWidget(new PageButton((int) rx1() - 23, fy, true, b -> turn(spread + 1), true));
        int bw = 70;
        confirm = addRenderableWidget(Button.builder(Component.literal("Confirm"), b -> confirmPregen())
                .bounds(width / 2 - bw - 4, height / 2 + 34, bw, 20).build());
        cancel = addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> closePopup())
                .bounds(width / 2 + 4, height / 2 + 34, bw, 20).build());
        updateWidgets();
    }

    private float lx0() { return cx - IN_X1 * s; }
    private float lx1() { return cx - IN_X0 * s; }
    private float rx0() { return cx + IN_X0 * s; }
    private float rx1() { return cx + IN_X1 * s; }
    private float y0() { return top + IN_Y0 * s; }
    private float y1() { return top + IN_Y1 * s; }
    private float mapX0() { return lx0(); }
    private float mapX1() { return lx1(); }
    private float mapY0() { return y0(); }
    private float mapY1() { return y1() - FOOTER; }

    private int spreads() {
        return 1 + order.size();
    }

    private void updateWidgets() {
        if (back == null) return;
        boolean modal = popup != null;
        back.visible = !modal && spread > 0;
        forward.visible = !modal && spread < spreads() - 1;
        confirm.visible = cancel.visible = modal;
    }

    private void turn(int to) {
        to = Mth.clamp(to, 0, spreads() - 1);
        if (to == spread) return;
        spread = to;
        villageScroll = 0;
        hovered = -1;
        updateWidgets();
        if (spread > 0) askDetail(continentKey());
    }

    private void turnWithSound(int to) {
        int was = spread;
        turn(to);
        if (spread != was) {
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BOOK_PAGE_TURN, 1f));
        }
    }

    private int continent() {
        return spread == 0 ? -1 : order.get(spread - 1);
    }

    private String continentKey() {
        return data.continents().get(continent()).key();
    }

    private void askDetail(String key) {
        if (asked.add(key)) PacketDistributor.sendToServer(new AtlasStatus.Action("detail", key));
    }

    // -- the map views ----------------------------------------------------------------------------

    /** {centre x, centre z, blocks per pixel, min, max} for this spread, fitted on first use. */
    private double[] view() {
        return views.computeIfAbsent(spread, k -> {
            double mw = mapX1() - mapX0(), mh = mapY1() - mapY0();
            int minX, minZ, maxX, maxZ, pad;
            if (k == 0) {
                minX = minZ = Integer.MAX_VALUE;
                maxX = maxZ = Integer.MIN_VALUE;
                for (WorldMapPayload.Entry e : data.continents()) {
                    minX = Math.min(minX, e.minX());
                    minZ = Math.min(minZ, e.minZ());
                    maxX = Math.max(maxX, e.maxX());
                    maxZ = Math.max(maxZ, e.maxZ());
                }
                if (minX > maxX) {
                    minX = minZ = -data.half() * data.step();
                    maxX = maxZ = data.half() * data.step();
                }
                pad = 6000;
            } else {
                WorldMapPayload.Entry e = data.continents().get(order.get(k - 1));
                minX = e.minX();
                minZ = e.minZ();
                maxX = e.maxX();
                maxZ = e.maxZ();
                pad = 1000;
            }
            double fit = Math.max((maxX - minX + 2.0 * pad) / mw, (maxZ - minZ + 2.0 * pad) / mh);
            double max = k == 0 ? Math.max(fit, 2.0 * data.half() * data.step() / Math.min(mw, mh)) : fit;
            double min = k == 0 ? data.step() / 8.0 : 4.0;
            return new double[]{(minX + maxX) / 2.0, (minZ + maxZ) / 2.0, fit, min, max};
        });
    }

    private double toScreenX(double bx) {
        double[] v = view();
        return (mapX0() + mapX1()) / 2.0 + (bx - v[0]) / v[2];
    }

    private double toScreenZ(double bz) {
        double[] v = view();
        return (mapY0() + mapY1()) / 2.0 + (bz - v[1]) / v[2];
    }

    private double toWorldX(double sx) {
        double[] v = view();
        return v[0] + (sx - (mapX0() + mapX1()) / 2.0) * v[2];
    }

    private double toWorldZ(double sz) {
        double[] v = view();
        return v[1] + (sz - (mapY0() + mapY1()) / 2.0) * v[2];
    }

    /** On a continent's page the view can't leave the continent. */
    private void clampView() {
        if (spread == 0) return;
        double[] v = view();
        WorldMapPayload.Entry e = data.continents().get(continent());
        v[0] = Mth.clamp(v[0], e.minX(), e.maxX());
        v[1] = Mth.clamp(v[1], e.minZ(), e.maxZ());
    }

    private boolean inMap(double mx, double my) {
        return mx >= mapX0() && mx < mapX1() && my >= mapY0() && my < mapY1();
    }

    /** Owner at a block: -1 outside, 0 sea, 255 island, else continent + 1. */
    private int ownerAt(double bx, double bz) {
        int ix = (int) Math.floor((bx + data.step() / 2.0) / data.step()) + data.half();
        int iz = (int) Math.floor((bz + data.step() / 2.0) / data.step()) + data.half();
        if (ix < 0 || iz < 0 || ix >= n || iz >= n) return -1;
        return owners[iz * n + ix] & 0xFF;
    }

    // -- painting ---------------------------------------------------------------------------------

    /** The world lattice, with {@code hi} (continent + 1, or 0) lifted and the rest dimmed if set. */
    private void paintWorld(int hi) {
        if (worldPainted == hi) return;
        worldPainted = hi;
        NativeImage img = worldTexture.getPixels();
        if (img == null) return;
        int sea = data.sea();
        for (int i = 0; i < n * n; i++) {
            int x = i % n, z = i / n;
            int owner = owners[i] & 0xFF;
            int h = sea + heights[i] * 8;
            int argb = WorldPlan.color(owner == 0, h, sea);
            if (owner != 0) {
                int hn = z > 0 && x > 0 ? heights[i - n - 1] : heights[i];
                argb = scaleRgb(argb, Mth.clamp(1.0 + (heights[i] - hn) * 0.06, 0.75, 1.25));
                if (x > 0 && x < n - 1 && z > 0 && z < n - 1
                        && (owners[i - 1] == 0 || owners[i + 1] == 0 || owners[i - n] == 0 || owners[i + n] == 0)) {
                    argb = scaleRgb(argb, 0.7);
                }
                if (hi > 0) argb = scaleRgb(argb, owner == hi ? 1.15 : 0.8);
            }
            img.setPixelRGBA(x, z, abgr(argb));
        }
        worldTexture.upload();
    }

    private void paintDetail(Detail d) {
        String key = d.p.key();
        if (key.equals(detailOn) && detailTexture != null) return;
        var tm = Minecraft.getInstance().getTextureManager();
        if (detailTexture != null) tm.release(DETAIL_TEX);
        int nx = d.p.nx(), nz = d.p.nz(), sea = data.sea();
        detailTexture = new DynamicTexture(nx, nz, false);
        tm.register(DETAIL_TEX, detailTexture);
        NativeImage img = detailTexture.getPixels();
        double k = 0.0075 * Math.sqrt(512.0 / d.p.step());
        for (int i = 0; i < nx * nz; i++) {
            int x = i % nx, z = i / nx;
            int o = d.o[i];
            int argb = WorldPlan.color(o == 0, d.h[i], sea);
            if (o != 0) {
                int hn = z > 0 && x > 0 ? d.h[i - nx - 1] : d.h[i];
                argb = scaleRgb(argb, Mth.clamp(1.0 + (d.h[i] - hn) * k, 0.7, 1.3));
                if (x > 0 && x < nx - 1 && z > 0 && z < nz - 1
                        && (d.o[i - 1] == 0 || d.o[i + 1] == 0 || d.o[i - nx] == 0 || d.o[i + nx] == 0)) {
                    argb = scaleRgb(argb, 0.7);
                }
                if (o == 2) argb = scaleRgb(argb, 0.75);
            }
            if (img != null) img.setPixelRGBA(x, z, abgr(argb));
        }
        detailTexture.upload();
        detailOn = key;
    }

    private static int abgr(int argb) {
        return (argb & 0xFF00FF00) | (argb & 0xFF) << 16 | (argb >> 16) & 0xFF;
    }

    private static int scaleRgb(int argb, double f) {
        int r = Mth.clamp((int) ((argb >> 16 & 0xFF) * f), 0, 255);
        int g = Mth.clamp((int) ((argb >> 8 & 0xFF) * f), 0, 255);
        int b = Mth.clamp((int) ((argb & 0xFF) * f), 0, 255);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** A textured quad at float coordinates; swapping u0 and u1 mirrors it. */
    private static void quad(GuiGraphics g, ResourceLocation tex, float x0, float y0, float x1, float y1,
                             float u0, float v0, float u1, float v1) {
        RenderSystem.setShaderTexture(0, tex);
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.enableBlend();
        Matrix4f m = g.pose().last().pose();
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        b.addVertex(m, x0, y0, 0).setUv(u0, v0);
        b.addVertex(m, x0, y1, 0).setUv(u0, v1);
        b.addVertex(m, x1, y1, 0).setUv(u1, v1);
        b.addVertex(m, x1, y0, 0).setUv(u1, v0);
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.disableBlend();
    }

    // -- render -----------------------------------------------------------------------------------

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        float w = PAGE_W * s, h = PAGE_H * s;
        // Right page as drawn; left page mirrored so the spines meet in the middle.
        quad(g, BOOK, cx, top, cx + w, top + h, PAGE_U0 / 256f, 0, (PAGE_U0 + PAGE_W) / 256f, PAGE_H / 256f);
        quad(g, BOOK, cx - w, top, cx, top + h, (PAGE_U0 + PAGE_W) / 256f, 0, PAGE_U0 / 256f, PAGE_H / 256f);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        links.clear();
        int mx = popup != null ? -1000 : mouseX, my = popup != null ? -1000 : mouseY;
        List<Component> tip = renderMap(g, mx, my);
        if (spread == 0) renderWorldPage(g, mx, my);
        else renderContinentPage(g, mx, my);
        String page = (spread + 1) + " / " + spreads();
        g.drawString(font, page, (int) ((rx0() + rx1()) / 2 - font.width(page) / 2f), (int) (y1() - 10), MUTED, false);
        if (popup != null) renderPopup(g, mouseX, mouseY, partialTick);
        else if (tip != null) g.renderComponentTooltip(font, tip, mouseX, mouseY);
    }

    /** Draws the left page's map; returns the hover tooltip, if any. */
    private List<Component> renderMap(GuiGraphics g, int mouseX, int mouseY) {
        int x0 = (int) mapX0(), y0 = (int) mapY0(), x1 = (int) mapX1(), y1 = (int) mapY1();
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, FRAME);
        g.fill(x0, y0, x1, y1, WorldPlan.color(true, data.sea() - 200, data.sea()));
        g.enableScissor(x0, y0, x1, y1);
        int c = continent();
        Detail d = c >= 0 ? details.get(continentKey()) : null;
        boolean overviewHover = spread == 0 && inMap(mouseX, mouseY);
        int hi = spread == 0 ? (hovered >= 0 ? hovered + 1 : 0) : c + 1;
        // The world lattice under everything (on a continent's page, until its own map arrives).
        if (d == null) {
            paintWorld(hi);
            double half = data.half(), step = data.step();
            quad(g, WORLD_TEX, (float) toScreenX((-half - 0.5) * step), (float) toScreenZ((-half - 0.5) * step),
                    (float) toScreenX((half + 0.5) * step), (float) toScreenZ((half + 0.5) * step), 0, 0, 1, 1);
        } else {
            paintDetail(d);
            ContinentDetailPayload p = d.p;
            float ax = (float) toScreenX(p.ox() - p.step() / 2.0), az = (float) toScreenZ(p.oz() - p.step() / 2.0);
            float bx = (float) toScreenX(p.ox() + (p.nx() - 0.5) * p.step()), bz = (float) toScreenZ(p.oz() + (p.nz() - 0.5) * p.step());
            quad(g, DETAIL_TEX, ax, az, bx, bz, 0, 0, 1, 1);
        }
        List<Component> tip = null;
        if (spread == 0) {
            // Names, biggest first; a label that would cover another moves a line.
            List<int[]> placed = new ArrayList<>();
            List<Integer> byArea = new ArrayList<>(order);
            byArea.sort((a, b) -> Float.compare(data.continents().get(b).areaKm2(), data.continents().get(a).areaKm2()));
            for (int i : byArea) {
                WorldMapPayload.Entry e = data.continents().get(i);
                String label = e.name();
                int w = font.width(label);
                int sx = (int) toScreenX(e.centerX());
                int sz = freeRow(placed, sx - w / 2 - 2, (int) toScreenZ(e.centerZ()), w + 4, 11);
                g.fill(sx - w / 2 - 2, sz - 6, sx + w / 2 + 2, sz + 5, i == hovered ? 0xE0FFF6DD : 0xB0F3E9D2);
                g.drawString(font, label, sx - w / 2, sz - 4, status.pregenerated().contains(e.key()) ? GOOD : HEAD, false);
            }
        } else if (d == null) {
            String wait = "Drawing the map...";
            g.drawString(font, wait, (x0 + x1) / 2 - font.width(wait) / 2, y1 - 12, PAPER, true);
        }
        // Village markers while the tracker is open.
        if (spread > 0 && villagesOpen) {
            for (WorldMapPayload.Village v : villages(c)) {
                int vx = (int) toScreenX(v.x()), vz = (int) toScreenZ(v.z());
                g.fill(vx - 3, vz - 3, vx + 3, vz + 3, 0xFF000000);
                g.fill(vx - 2, vz - 2, vx + 2, vz + 2, tierColor(v.tier()));
                if (inMap(mouseX, mouseY) && Math.abs(mouseX - vx) <= 3 && Math.abs(mouseY - vz) <= 3) {
                    tip = new ArrayList<>(List.of(Component.literal(villageName(v)),
                            Component.literal(tierName(v.tier()) + (v.gymCleared() ? ", gym beaten" : "")).withColor(0xFFAAAAAA),
                            Component.literal(v.x() + ", " + v.z()).withColor(0xFFAAAAAA)));
                }
            }
        }
        var mc = Minecraft.getInstance();
        if (mc.player != null) {
            int px = (int) toScreenX(mc.player.getX()), pz = (int) toScreenZ(mc.player.getZ());
            g.fill(px - 3, pz - 3, px + 3, pz + 3, 0xFF000000);
            g.fill(px - 2, pz - 2, px + 2, pz + 2, 0xFFFFFFFF);
        }
        g.disableScissor();

        // Scale bar.
        double bpp = view()[2];
        int km = bpp * 60 > 20000 ? 50 : bpp * 60 > 5000 ? 10 : bpp * 60 > 2000 ? 5 : bpp * 60 > 1000 ? 2 : 1;
        int barW = (int) (km * 1000 / bpp);
        String kmLabel = km + " km";
        int by = (int) (mapY1() + 5);
        int bx = (int) mapX1() - barW;
        if (barW <= (int) (mapX1() - mapX0()) - 30) {
            g.fill(bx, by + 2, bx + barW, by + 4, HEAD);
            g.drawString(font, kmLabel, bx - font.width(kmLabel) - 3, by - 1, MUTED, false);
        }

        if (tip == null && inMap(mouseX, mouseY)) {
            double wx = toWorldX(mouseX), wz = toWorldZ(mouseY);
            int owner = ownerAt(wx, wz);
            if (spread == 0) hovered = owner > 0 && owner != 255 ? owner - 1 : -1;
            String what = owner < 0 ? "Beyond the world's edge" : owner == 0 ? "Sea" : owner == 255 ? "Island"
                    : data.continents().get(owner - 1).name();
            tip = new ArrayList<>();
            tip.add(Component.literal(what));
            if (spread == 0 && hovered >= 0) tip.add(Component.literal("Click to turn to it").withColor(0xFFAAAAAA));
            tip.add(Component.literal(String.format(Locale.ROOT, "%d, %d", Math.round(wx), Math.round(wz))).withColor(0xFFAAAAAA));
        } else if (spread == 0 && !overviewHover) {
            hovered = -1;
        }
        return tip;
    }

    private void renderWorldPage(GuiGraphics g, int mx, int my) {
        int x = (int) rx0(), right = (int) rx1(), y = (int) y0();
        g.drawString(font, Component.literal("World Atlas").withStyle(s -> s.withBold(true)), x, y, HEAD, false);
        y += LINE + 4;
        y = row(g, "Land", String.format(Locale.ROOT, "%,.0f km²", landKm2), y);
        y = row(g, "Ocean", String.format(Locale.ROOT, "%.0f%%", oceanPct), y);
        y = row(g, "Continents", Integer.toString(order.size()), y);
        y += 6;
        g.drawString(font, "Continents", x, y, MUTED, false);
        y += LINE + 1;
        int colW = (right - x) / 2, rows = (order.size() + 1) / 2;
        for (int k = 0; k < order.size(); k++) {
            WorldMapPayload.Entry e = data.continents().get(order.get(k));
            int lx = x + (k / rows) * colW, ly = y + (k % rows) * LINE;
            boolean done = status.pregenerated().contains(e.key());
            int w = link(g, font.plainSubstrByWidth(e.name(), colW - 12), lx, ly, mx, my, LINK, k + 1, this::turnWithSound);
            if (done) g.drawString(font, "✔", lx + w + 2, ly, GOOD, false);
            if (order.get(k) == hovered) g.fill(lx, ly + 9, lx + w, ly + 10, LINK_HOVER);
        }
        y += rows * LINE + 6;
        g.drawString(font, "Pregen", x, y, MUTED, false);
        y += LINE + 1;
        y = jobLines(g, x, y, mx, my, null);
        if (!status.message().isEmpty()) {
            for (var line : font.split(Component.literal(status.message()), right - x)) {
                g.drawString(font, line, x, y, MUTED, false);
                y += LINE;
            }
        }
    }

    /** The running pregen, with its controls; {@code only} limits it to one continent's job. */
    private int jobLines(GuiGraphics g, int x, int y, int mx, int my, String only) {
        AtlasStatus.Job j = status.job();
        if (j == null || (only != null && !j.key().equals(only))) {
            if (only == null) {
                g.drawString(font, "Nothing running", x, y, MUTED, false);
                y += LINE;
            }
            return y;
        }
        if ("lods".equals(j.phase())) {
            g.drawString(font, (only == null ? j.name() + ": " : "") + "building LODs", x, y, INK, false);
            y += LINE;
        } else {
            g.drawString(font, String.format(Locale.ROOT, "%s%.1f%%%s", only == null ? j.name() + ": " : "",
                    100.0 * j.done() / Math.max(1, j.total()), j.paused() ? " (paused)" : ""), x, y, INK, false);
            y += LINE;
            // Progress bar.
            int w = (int) rx1() - x;
            g.fill(x, y, x + w, y + 3, 0x40000000);
            g.fill(x, y, x + (int) (w * (double) j.done() / Math.max(1, j.total())), y + 3, GOOD);
            y += 6;
            g.drawString(font, String.format(Locale.ROOT, "%s of %s, %.1f/s", count(j.done()), count(j.total()), j.rate()),
                    x, y, MUTED, false);
            y += LINE;
            if (j.etaSecs() >= 0 && !j.paused()) {
                g.drawString(font, "About " + duration(j.etaSecs()) + " left", x, y, MUTED, false);
                y += LINE;
            }
        }
        int w = 0;
        if ("chunks".equals(j.phase()) && !j.paused()) {
            link(g, "Leave it running ›", x, y, mx, my, LINK, 0, k -> Minecraft.getInstance().setScreen(new AfkPregenScreen()));
            y += LINE;
        }
        if ("chunks".equals(j.phase())) {
            w = link(g, j.paused() ? "Resume" : "Pause", x, y, mx, my, LINK, 0,
                    k -> send(status.job() != null && status.job().paused() ? "resume" : "pause", "")) + 8;
        }
        link(g, "Cancel", x + w, y, mx, my, BAD, 0, k -> send("cancel", ""));
        return y + LINE;
    }

    private void renderContinentPage(GuiGraphics g, int mx, int my) {
        WorldMapPayload.Entry e = data.continents().get(continent());
        int x = (int) rx0(), right = (int) rx1(), y = (int) y0();
        g.drawString(font, Component.literal(e.name()).withStyle(st -> st.withBold(true)), x, y, HEAD, false);
        String home = "World";
        link(g, home, right - font.width(home), y, mx, my, LINK, 0, k -> turnWithSound(0));
        y += LINE + 4;
        y = row(g, "Land", String.format(Locale.ROOT, "%,.0f km²", e.areaKm2()), y);
        y = row(g, "Size", String.format(Locale.ROOT, "%.0f × %.0f km", (e.maxX() - e.minX()) / 1000.0,
                (e.maxZ() - e.minZ()) / 1000.0), y);
        y = row(g, "Centre", e.centerX() + ", " + e.centerZ(), y);
        y = row(g, "Tallest peak", "y " + e.peakY(), y);
        y = row(g, "", e.peakX() + ", " + e.peakZ(), y);
        y += 4;

        // Pregen status.
        g.drawString(font, "Pregen", x, y, MUTED, false);
        y += LINE + 1;
        AtlasStatus.Job j = status.job();
        if (status.pregenerated().contains(e.key())) {
            g.drawString(font, "Pregenerated ✔", x, y, GOOD, false);
            y += LINE;
        } else if (j != null && j.key().equals(e.key())) {
            y = jobLines(g, x, y, mx, my, e.key());
        } else if (j != null) {
            g.drawString(font, "Not pregenerated", x, y, INK, false);
            y += LINE;
            g.drawString(font, font.plainSubstrByWidth("(waiting for " + j.name() + ")", right - x), x, y, MUTED, false);
            y += LINE;
        } else {
            link(g, "Not pregenerated ›", x, y, mx, my, LINK, 0, k -> openPopup(e.key()));
            y += LINE;
        }
        y += 4;

        // Village tracker.
        List<WorldMapPayload.Village> all = villagesAll(continent());
        List<WorldMapPayload.Village> found = villages(continent());
        String head = (villagesOpen ? "▾ " : "▸ ") + "Villages: " + found.size()
                + (all.size() > found.size() ? " of " + all.size() : "") + " found";
        link(g, head, x, y, mx, my, LINK, 0, k -> {
            villagesOpen = !villagesOpen;
            villageScroll = 0;
        });
        y += LINE + 2;
        if (!villagesOpen) return;
        int listTop = y, listBottom = (int) y1() - FOOTER;
        if (found.isEmpty()) {
            g.drawString(font, "None found yet", x, y, MUTED, false);
            return;
        }
        int rowH = 2 * LINE + 2;
        int maxScroll = Math.max(0, found.size() * rowH - (listBottom - listTop));
        villageScroll = Mth.clamp(villageScroll, 0, maxScroll);
        g.enableScissor(x, listTop, right, listBottom);
        int vy = listTop - villageScroll;
        for (WorldMapPayload.Village v : found) {
            if (vy + rowH >= listTop && vy <= listBottom) {
                g.fill(x, vy + 2, x + 5, vy + 7, tierColor(v.tier()));
                boolean over = mx >= x && mx < right && my >= vy && my < vy + rowH && my >= listTop && my < listBottom;
                g.drawString(font, font.plainSubstrByWidth(villageName(v), right - x - 8), x + 8, vy, over ? LINK_HOVER : INK, false);
                String sub = v.x() + ", " + v.z() + " · " + tierName(v.tier()) + (v.gymCleared() ? " · gym ✔" : "");
                g.drawString(font, font.plainSubstrByWidth(sub, right - x - 8), x + 8, vy + LINE, MUTED, false);
                if (my >= listTop && my < listBottom) {
                    links.add(new Link(x, Math.max(vy, listTop), right, Math.min(vy + rowH, listBottom), () -> centreOn(v.x(), v.z())));
                }
            }
            vy += rowH;
        }
        g.disableScissor();
        if (maxScroll > 0) {
            int h = listBottom - listTop, barH = Math.max(8, h * h / (h + maxScroll));
            int barY = listTop + (int) ((h - barH) * (double) villageScroll / maxScroll);
            g.fill(right + 2, barY, right + 4, barY + barH, 0x60000000);
        }
    }

    private void centreOn(int bx, int bz) {
        double[] v = view();
        v[0] = bx;
        v[1] = bz;
        v[2] = Math.max(v[3], Math.min(v[2], 16.0));
        clampView();
    }

    private List<WorldMapPayload.Village> villagesAll(int c) {
        List<WorldMapPayload.Village> out = new ArrayList<>();
        for (WorldMapPayload.Village v : data.villages()) if (v.continent() == c) out.add(v);
        return out;
    }

    private List<WorldMapPayload.Village> villages(int c) {
        List<WorldMapPayload.Village> out = new ArrayList<>();
        for (WorldMapPayload.Village v : villagesAll(c)) if (v.discovered()) out.add(v);
        out.sort(Comparator.comparing(this::villageName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private String villageName(WorldMapPayload.Village v) {
        return v.name().isEmpty() ? "Unnamed " + tierName(v.tier()).toLowerCase(Locale.ROOT) : v.name();
    }

    private static String tierName(String tier) {
        return tier.isEmpty() ? "?" : Character.toUpperCase(tier.charAt(0)) + tier.substring(1);
    }

    private static int tierColor(String tier) {
        return switch (tier) {
            case "hamlet" -> 0xFFB08A50;
            case "town" -> 0xFF3F7FD0;
            case "city" -> 0xFFB050D0;
            default -> 0xFF4CAF50;
        };
    }

    private int row(GuiGraphics g, String k, String v, int y) {
        g.drawString(font, k, (int) rx0(), y, MUTED, false);
        g.drawString(font, v, (int) rx1() - font.width(v), y, INK, false);
        return y + LINE;
    }

    /** Clickable text; returns its width. {@code arg} is handed to the action. */
    private int link(GuiGraphics g, String text, int x, int y, int mx, int my, int color, int arg,
                     java.util.function.IntConsumer action) {
        int w = font.width(text);
        boolean over = mx >= x && mx < x + w && my >= y - 1 && my < y + 9;
        g.drawString(font, text, x, y, over ? (color == BAD ? 0xFFD03030 : LINK_HOVER) : color, false);
        if (over) g.fill(x, y + 9, x + w, y + 10, color == BAD ? 0xFFD03030 : LINK_HOVER);
        links.add(new Link(x, y - 1, x + w, y + 9, () -> action.accept(arg)));
        return w;
    }

    // -- the pregen estimate ----------------------------------------------------------------------

    private void openPopup(String key) {
        popup = key;
        updateWidgets();
    }

    private void closePopup() {
        popup = null;
        updateWidgets();
    }

    private void confirmPregen() {
        if (popup != null) send("start", popup);
        closePopup();
    }

    /**
     * Chunks a pregen would cover: the continent's atlas points and those within one point (512
     * blocks, the sea margin), 32 x 32 chunks each. Islands near it add a little; it's an estimate.
     */
    private long estimateChunks(int c) {
        int id = c + 1, cells = 0;
        for (int i = 0; i < n * n; i++) {
            int x = i % n, z = i / n;
            boolean near = false;
            for (int dz = -1; dz <= 1 && !near; dz++) {
                for (int dx = -1; dx <= 1 && !near; dx++) {
                    int jx = x + dx, jz = z + dz;
                    if (jx >= 0 && jz >= 0 && jx < n && jz < n && (owners[jz * n + jx] & 0xFF) == id) near = true;
                }
            }
            if (near) cells++;
        }
        long perCell = (long) (data.step() / 16) * (data.step() / 16);
        return cells * perCell;
    }

    private long estimateFor = -1;
    private String estimateKey;

    private void renderPopup(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int c = -1;
        for (int i = 0; i < data.continents().size(); i++) if (data.continents().get(i).key().equals(popup)) c = i;
        if (c < 0) {
            closePopup();
            return;
        }
        if (!popup.equals(estimateKey)) {
            estimateKey = popup;
            estimateFor = estimateChunks(c);
        }
        long chunks = estimateFor;
        boolean dh = net.neoforged.fml.ModList.get().isLoaded("distanthorizons");
        double gb = chunks * REGION_BYTES_PER_CHUNK / 1e9, lodGb = chunks * LOD_BYTES_PER_CHUNK / 1e9;
        long secs = (long) (chunks / Math.max(0.1, status.cps()));
        String title = "Pregenerate " + data.continents().get(c).name() + "?";
        String[] lines = {
                "About " + count(chunks) + " chunks, land and sea",
                String.format(Locale.ROOT, "Disk: about %.1f GB%s", gb,
                        dh ? String.format(Locale.ROOT, " + %.1f GB of LODs", lodGb) : ""),
                String.format(Locale.ROOT, "Time: about %s at %.0f chunks/s", duration(secs), status.cps()),
                status.measured() ? "(the rate this world's last pregen ran at)" : "(a typical rate)"};
        int w = font.width(Component.literal(title).withStyle(st -> st.withBold(true)));
        for (String l : lines) w = Math.max(w, font.width(l));
        w = Math.max(w + 16, 2 * 70 + 24);
        int h = 104, x0 = width / 2 - w / 2, y0 = height / 2 - 50;
        g.pose().pushPose();
        g.pose().translate(0, 0, 400);
        g.fill(0, 0, width, height, 0x60000000);
        g.fill(x0 - 2, y0 - 2, x0 + w + 2, y0 + h + 2, FRAME);
        g.fill(x0, y0, x0 + w, y0 + h, PAPER);
        int x = x0 + 8, y = y0 + 8;
        g.drawString(font, Component.literal(title).withStyle(st -> st.withBold(true)), x, y, HEAD, false);
        y += LINE + 5;
        for (int k = 0; k < lines.length; k++) {
            g.drawString(font, lines[k], x, y, k == lines.length - 1 ? MUTED : INK, false);
            y += LINE + (k < lines.length - 2 ? 1 : 0);
        }
        g.pose().popPose();
        // The buttons sit above the panel.
        g.pose().pushPose();
        g.pose().translate(0, 0, 500);
        confirm.render(g, mouseX, mouseY, partialTick);
        cancel.render(g, mouseX, mouseY, partialTick);
        g.pose().popPose();
    }

    // -- input ------------------------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (popup != null) {
            return confirm.mouseClicked(mx, my, button) || cancel.mouseClicked(mx, my, button) || true;
        }
        if (super.mouseClicked(mx, my, button)) return true;
        if (button == 0) {
            for (Link l : List.copyOf(links)) {
                if (mx >= l.x0 && mx < l.x1 && my >= l.y0 && my < l.y1) {
                    Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f));
                    l.action.run();
                    return true;
                }
            }
            if (inMap(mx, my)) {
                dragging = true;
                pressX = mx;
                pressY = my;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragging && button == 0) {
            dragging = false;
            if (spread == 0 && Math.abs(mx - pressX) < 3 && Math.abs(my - pressY) < 3) {
                int owner = ownerAt(toWorldX(mx), toWorldZ(my));
                if (owner > 0 && owner != 255) turnWithSound(order.indexOf(owner - 1) + 1);
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragging && button == 0) {
            double[] v = view();
            v[0] -= dx * v[2];
            v[1] -= dy * v[2];
            clampView();
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (popup != null) return true;
        if (inMap(mx, my)) {
            double[] v = view();
            double bx = toWorldX(mx), bz = toWorldZ(my);
            v[2] = Mth.clamp(v[2] * Math.pow(0.85, sy), v[3], v[4]);
            // Keep the point under the cursor still.
            v[0] = bx - (mx - (mapX0() + mapX1()) / 2.0) * v[2];
            v[1] = bz - (my - (mapY0() + mapY1()) / 2.0) * v[2];
            clampView();
            return true;
        }
        if (spread > 0 && villagesOpen && mx >= rx0() && mx < rx1()) {
            villageScroll -= (int) (sy * LINE * 2);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE || Minecraft.getInstance().options.keyInventory.matches(key, scan)) {
            if (popup != null) closePopup();
            else onClose();
            return true;
        }
        if (popup != null) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) confirmPregen();
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_PAGE_UP, GLFW.GLFW_KEY_LEFT -> {
                turnWithSound(spread - 1);
                return true;
            }
            case GLFW.GLFW_KEY_PAGE_DOWN, GLFW.GLFW_KEY_RIGHT -> {
                turnWithSound(spread + 1);
                return true;
            }
            case GLFW.GLFW_KEY_HOME -> {
                turnWithSound(0);
                return true;
            }
            default -> {
                return super.keyPressed(key, scan, mods);
            }
        }
    }

    @Override
    public void tick() {
        // While open, ask for the pregen's progress every two seconds.
        if (++ticks % 40 == 0) send("status", "");
    }

    private static void send(String action, String arg) {
        PacketDistributor.sendToServer(new AtlasStatus.Action(action, arg));
    }

    @Override
    public boolean isPauseScreen() {
        // A pause screen would stop the single-player server, and with it a pregen.
        return false;
    }

    @Override
    public void removed() {
        var tm = Minecraft.getInstance().getTextureManager();
        tm.release(WORLD_TEX);
        if (detailTexture != null) tm.release(DETAIL_TEX);
        worldTexture = null;
        detailTexture = null;
    }

    // -- helpers ----------------------------------------------------------------------------------

    /** For {@link SmokeTest}: drives the book without a mouse and reports what it shows. */
    String debug(String what) {
        switch (what) {
            case "here" -> {
                var p = Minecraft.getInstance().player;
                int owner = p == null ? 0 : ownerAt(p.getX(), p.getZ());
                turn(owner > 0 && owner != 255 ? order.indexOf(owner - 1) + 1 : 1);
                return "turned to " + data.continents().get(continent()).name();
            }
            case "villages" -> {
                villagesOpen = true;
                return villages(continent()).size() + " found of " + villagesAll(continent()).size()
                        + "; detail map " + (details.containsKey(continentKey()) ? "arrived" : "missing");
            }
            case "popup" -> {
                openPopup(continentKey());
                return "estimate " + estimateChunks(continent()) + " chunks at " + status.cps() + "/s";
            }
            default -> {
                return String.format(Locale.ROOT, "%d continents (%s), %d settlements (%d found), land %.0f km2, ocean %.0f%%, job %s, scale %.2f",
                        order.size(), order.stream().map(i -> data.continents().get(i).name()).toList(),
                        data.villages().size(), data.villages().stream().filter(WorldMapPayload.Village::discovered).count(),
                        landKm2, oceanPct, status.job(), s);
            }
        }
    }

    /** A y near {@code y} where a w x h label centred there overlaps none placed; records it. */
    static int freeRow(List<int[]> placed, int x, int y, int w, int h) {
        int[] tries = {0, h, -h, 2 * h, -2 * h, 3 * h, -3 * h};
        for (int dy : tries) {
            int t = y + dy - h / 2;
            boolean clear = true;
            for (int[] r : placed) {
                if (x < r[0] + r[2] && r[0] < x + w && t < r[1] + r[3] && r[1] < t + h) {
                    clear = false;
                    break;
                }
            }
            if (clear) {
                placed.add(new int[]{x, t, w, h});
                return y + dy;
            }
        }
        placed.add(new int[]{x, y - h / 2, w, h});
        return y;
    }

    static String count(long v) {
        if (v >= 1_000_000) return String.format(Locale.ROOT, "%.2f M", v / 1e6);
        return String.format(Locale.ROOT, "%,d", v);
    }

    static String duration(long secs) {
        long d = secs / 86400, h = secs / 3600 % 24, m = secs / 60 % 60;
        return d > 0 ? d + "d " + h + "h" : h > 0 ? h + "h " + m + "m" : m > 0 ? m + "m" : secs + "s";
    }
}
