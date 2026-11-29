package com.terracontinental.mixin.client;

import com.terracontinental.client.AfkPregenScreen;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While the AFK pregen screen is up the world isn't drawn: the frames' CPU goes to the pregen. */
@Mixin(GameRenderer.class)
public class GameRendererAfkMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true)
    private void terra_continental$skipWorld(DeltaTracker delta, CallbackInfo ci) {
        if (AfkPregenScreen.hidesWorld()) ci.cancel();
    }
}
