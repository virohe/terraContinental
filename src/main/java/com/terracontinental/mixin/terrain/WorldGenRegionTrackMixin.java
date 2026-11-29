package com.terracontinental.mixin.terrain;

import com.terracontinental.terrain.StoredBiomes;
import net.minecraft.server.level.WorldGenRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Remembers the generation region each worker thread built last, for {@link StoredBiomes}. */
@Mixin(WorldGenRegion.class)
public class WorldGenRegionTrackMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void terra_continental$track(CallbackInfo ci) {
        StoredBiomes.regionBuilt((WorldGenRegion) (Object) this);
    }
}
