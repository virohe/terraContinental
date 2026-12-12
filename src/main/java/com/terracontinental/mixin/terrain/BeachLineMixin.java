package com.terracontinental.mixin.terrain;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.terracontinental.terrain.BeachLine;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Beaches along the real waterline ({@link BeachLine}): the lookup's continentalness is moved before
 * the router picks. Wraps the whole method, as {@link CaveBiomeContainmentMixin} does, so TerraBlender's
 * region lookup inside it and Terra Climate's wrapper outside it both see the moved pick.
 */
@Mixin(MultiNoiseBiomeSource.class)
public abstract class BeachLineMixin {

    @WrapMethod(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;")
    private Holder<Biome> terraContinental$beachLine(int x, int y, int z, Climate.Sampler sampler,
                                                     Operation<Holder<Biome>> original) {
        return original.call(x, y, z, BeachLine.adjust(this, x, y, z, sampler));
    }
}
