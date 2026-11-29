package com.terracontinental.mixin.client;

import com.terracontinental.atlas.PregenJob;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A paused single-player game keeps pregenerating (user, 2026-11-28: AFK and let the game use its
 * compute on the pregen). Paused, the integrated server skips the world's tick entirely; this runs
 * only the pregen and the chunk system (tickets, generation hand-off, saving), so mobs, time and
 * redstone stay frozen while the chunks generate.
 */
@Mixin(IntegratedServer.class)
public class IntegratedServerPregenMixin {
    @Inject(method = "tickPaused", at = @At("TAIL"))
    private void terra_continental$pregenWhilePaused(CallbackInfo ci) {
        PregenJob job = PregenJob.active();
        if (job == null || !PregenJob.runsWhilePaused()) return;
        job.tick();
        ((IntegratedServer) (Object) this).overworld().getChunkSource().tick(() -> true, false);
    }
}
