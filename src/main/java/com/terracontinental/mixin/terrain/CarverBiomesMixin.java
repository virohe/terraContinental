package com.terracontinental.mixin.terrain;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.terracontinental.terrain.StoredBiomes;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Supplier;

/**
 * Carving reads stored biomes. Vanilla's applyCarvers looks biomes up through the biome source
 * with the plain climate sampler (each chunk's carver biome, and every carved block's biome),
 * past the caches generation uses; on this terrain that was 37% of the generation threads' time
 * once BWG's passes were fixed (pregen profile, 2026-11-28). The chunks already hold those
 * biomes, from the same source: read them, and fall back to the source only where no chunk is
 * available. See {@link StoredBiomes}.
 */
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class CarverBiomesMixin {

    @WrapOperation(method = "applyCarvers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/BiomeManager;withDifferentSource(Lnet/minecraft/world/level/biome/BiomeManager$NoiseBiomeSource;)Lnet/minecraft/world/level/biome/BiomeManager;"))
    private BiomeManager terra_continental$storedCarverBiomes(BiomeManager manager, BiomeManager.NoiseBiomeSource raw,
                                                             Operation<BiomeManager> op,
                                                             @Local(argsOnly = true) WorldGenRegion region) {
        return op.call(manager, StoredBiomes.source(region, raw));
    }

    @WrapOperation(method = "applyCarvers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;carverBiome(Ljava/util/function/Supplier;)Lnet/minecraft/world/level/biome/BiomeGenerationSettings;"))
    private BiomeGenerationSettings terra_continental$storedCarverBiome(ChunkAccess chunk, Supplier<BiomeGenerationSettings> raw,
                                                                       Operation<BiomeGenerationSettings> op,
                                                                       @Local(argsOnly = true) WorldGenRegion region) {
        if (!StoredBiomes.enabled() || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.BIOMES)) return op.call(chunk, raw);
        NoiseBasedChunkGenerator self = (NoiseBasedChunkGenerator) (Object) this;
        Supplier<BiomeGenerationSettings> stored = () -> {
            var h = StoredBiomes.interior(chunk, region, QuartPos.fromBlock(chunk.getPos().getMinBlockX()), 0,
                    QuartPos.fromBlock(chunk.getPos().getMinBlockZ()));
            if (h == null) return raw.get();
            BiomeGenerationSettings s = self.getBiomeGenerationSettings(h);
            StoredBiomes.verify("carver biome", chunk.getPos(), s, raw);
            return s;
        };
        return op.call(chunk, stored);
    }
}
