package com.terracontinental.mixin.terrain;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The step a generation region serves, for {@link com.terracontinental.terrain.StoredBiomes}. */
@Mixin(WorldGenRegion.class)
public interface WorldGenRegionAccessor {
    @Accessor("generatingStep")
    ChunkStep terra_continental$generatingStep();
}
