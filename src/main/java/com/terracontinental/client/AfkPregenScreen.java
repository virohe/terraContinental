package com.terracontinental.client;

import com.terracontinental.atlas.AtlasStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

/**
 * Leave the game pregenerating (user, 2026-11-28: "a player or server admin can basically AFK and
 * let the game use all of its compute on the pregen"). A plain screen with the pregen's progress;
 * while it's up the world isn't drawn ({@code GameRendererAfkMixin}) and, not being a pause screen,
 * single-player keeps running even when the window loses focus. Esc or E goes back to the game.
 */
public final class AfkPregenScreen extends Screen {
    private static final int BG = 0xFF0E1114, TEXT = 0xFFD8DEE2, MUTED = 0xFF8A949A, BAR = 0xFF4CAF50, TRACK = 0xFF2A3238;

    private AtlasStatus status;
    private int ticks;

    public AfkPregenScreen() {
        super(Component.literal("Pregenerating"));
    }

    /** Is the world hidden right now? */
    public static boolean hidesWorld() {
        return Minecraft.getInstance().screen instanceof AfkPregenScreen;
    }

    void status(AtlasStatus s) {
        this.status = s;
    }

    @Override
    protected void init() {
        PacketDistributor.sendToServer(new AtlasStatus.Action("status", ""));
    }

    @Override
    public void tick() {
        if (++ticks % 20 == 0) PacketDistributor.sendToServer(new AtlasStatus.Action("status", ""));
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, BG);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        int cx = width / 2, y = height / 2 - 40;
        AtlasStatus.Job j = status == null ? null : status.job();
        if (j == null) {
            g.drawCenteredString(font, status == null ? "..." : "No pregen running", cx, y, TEXT);
        } else {
            g.drawCenteredString(font, Component.literal("Pregenerating " + j.name()).withStyle(s -> s.withBold(true)), cx, y, TEXT);
            y += 18;
            int w = Math.min(300, width - 40), x0 = cx - w / 2;
            double f = (double) j.done() / Math.max(1, j.total());
            g.fill(x0, y, x0 + w, y + 6, TRACK);
            g.fill(x0, y, x0 + (int) (w * f), y + 6, BAR);
            y += 12;
            String line = "lods".equals(j.phase()) ? "Distant Horizons is building the LODs"
                    : String.format(Locale.ROOT, "%.1f%%  ·  %s of %s chunks  ·  %.1f chunks/s%s", 100 * f,
                    AtlasBookScreen.count(j.done()), AtlasBookScreen.count(j.total()), j.rate(), j.paused() ? "  ·  paused" : "");
            g.drawCenteredString(font, line, cx, y, TEXT);
            y += 12;
            if (j.etaSecs() >= 0 && !j.paused() && !"lods".equals(j.phase())) {
                g.drawCenteredString(font, "About " + AtlasBookScreen.duration(j.etaSecs()) + " left", cx, y, MUTED);
            }
        }
        g.drawCenteredString(font, "The world isn't drawn while this is open, so the pregen gets the computer.", cx, height - 40, MUTED);
        g.drawCenteredString(font, "Esc or E to go back", cx, height - 28, MUTED);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE || Minecraft.getInstance().options.keyInventory.matches(key, scan)) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
