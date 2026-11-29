package com.terracontinental.client;

import com.terracontinental.atlas.AtlasStatus;
import com.terracontinental.atlas.PregenJob;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.neoforged.neoforge.client.event.ScreenEvent;

import java.util.Locale;

/**
 * Single-player's pause menu says when a pregen carries on behind it (it does, see
 * {@code IntegratedServerPregenMixin}), so pausing is a way to leave the game generating.
 */
public final class PausePregenOverlay {
    private PausePregenOverlay() {
    }

    public static void onRender(ScreenEvent.Render.Post e) {
        if (!(e.getScreen() instanceof PauseScreen)) return;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.hasSingleplayerServer() || !PregenJob.runsWhilePaused()) return;
        PregenJob job = PregenJob.active();
        if (job == null) return;
        AtlasStatus.Job j = job.snapshot();
        String line = "lods".equals(j.phase())
                ? "Pregenerating " + j.name() + ": Distant Horizons is building the LODs"
                : String.format(Locale.ROOT, "Pregenerating %s: %.1f%%, %.1f chunks/s%s", j.name(),
                100.0 * j.done() / Math.max(1, j.total()), j.rate(), j.paused() ? " (paused)" : ", carrying on while paused");
        var g = e.getGuiGraphics();
        int w = mc.font.width(line);
        int x = (e.getScreen().width - w) / 2, y = e.getScreen().height - 14;
        g.fill(x - 4, y - 3, x + w + 4, y + 10, 0xA0000000);
        g.drawString(mc.font, line, x, y, 0xFFD8DEE2, false);
    }
}
