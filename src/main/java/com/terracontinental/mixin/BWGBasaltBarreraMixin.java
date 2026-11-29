package com.terracontinental.mixin;

import com.terracontinental.terrain.StoredBiomes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.function.Function;

/** BWG's Basalt Barrera pass reads the stored biomes instead of re-sampling them (see {@link StoredBiomes}). */
@Pseudo
@Mixin(targets = "net.potionstudios.biomeswevegone.world.level.levelgen.customterrain.BasaltBarreraExtension", remap = false)
public class BWGBasaltBarreraMixin {
    @ModifyVariable(method = "runBasaltBarreraExtension", at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false)
    private static Function<BlockPos, Holder<Biome>> terra_continental$storedBiomes(Function<BlockPos, Holder<Biome>> biomes,
                                                                                  Function<BlockPos, Holder<Biome>> same,
                                                                                  ChunkAccess chunk, WorldGenRegion region) {
        return StoredBiomes.lookup(biomes, chunk, region, region.getSeed());
    }
}
