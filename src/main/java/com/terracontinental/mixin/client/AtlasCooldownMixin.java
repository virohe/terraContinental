package com.terracontinental.mixin.client;

import com.terracontinental.atlas.WorldAtlasItem;
import com.terracontinental.client.WorldMapClient;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * While the world is first charted, an atlas book's cooldown sweep shows the chart's progress
 * ({@link com.terracontinental.atlas.AtlasChartPayload}); the server holds the book on cooldown
 * until the chart is done, so the sweep and the lock end together.
 */
@Mixin(ItemCooldowns.class)
public abstract class AtlasCooldownMixin {
    @Inject(method = "getCooldownPercent", at = @At("HEAD"), cancellable = true)
    private void terraContinental$chartSweep(Item item, float partialTick, CallbackInfoReturnable<Float> cir) {
        float p = WorldMapClient.chartProgress;
        if (p >= 0 && item instanceof WorldAtlasItem) cir.setReturnValue(Math.max(0f, Math.min(1f, 1f - p)));
    }
}
