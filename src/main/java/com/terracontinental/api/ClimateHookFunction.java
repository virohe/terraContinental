package com.terracontinental.api;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * {@code terra_continental:climate_hook}: {@code fallback}, unless a {@link ClimateHook.Provider} is
 * set, in which case the provider's value for {@code channel}. Wraps the router's temperature and
 * the vegetation base, so a climate mod replaces TC's noise climate without overriding data files.
 * Biome selection only: terrain never reads these channels.
 */
public final class ClimateHookFunction implements DensityFunction {

    public static final MapCodec<ClimateHookFunction> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Codec.STRING.fieldOf("channel").forGetter(ClimateHookFunction::channel),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("fallback").forGetter(ClimateHookFunction::fallback)
    ).apply(i, ClimateHookFunction::new));

    private final String channel;
    private final DensityFunction fallback;
    // Hashed once: NoiseChunk keys a map on every node it wraps (see ClampBetweenFunction).
    private final int hash;

    public ClimateHookFunction(String channel, DensityFunction fallback) {
        this.channel = channel;
        this.fallback = fallback;
        this.hash = 31 * channel.hashCode() + fallback.hashCode();
    }

    public String channel() { return channel; }

    public DensityFunction fallback() { return fallback; }

    @Override
    public double compute(FunctionContext ctx) {
        ClimateHook.Provider p = ClimateHook.provider();
        if (p == null) {
            return fallback.compute(ctx);
        }
        if (!p.wantsFallback()) {
            double v = p.sample(channel, ctx.blockX(), ctx.blockY(), ctx.blockZ(), Double.NaN);
            return Double.isNaN(v) ? fallback.compute(ctx) : v;
        }
        double own = fallback.compute(ctx);
        double v = p.sample(channel, ctx.blockX(), ctx.blockY(), ctx.blockZ(), own);
        return Double.isNaN(v) ? own : v;
    }

    @Override
    public void fillArray(double[] densities, ContextProvider context) {
        context.fillAllDirectly(densities, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new ClimateHookFunction(channel, fallback.mapAll(visitor)));
    }

    @Override
    public double minValue() { return Math.min(-1.5, fallback.minValue()); }

    @Override
    public double maxValue() { return Math.max(1.5, fallback.maxValue()); }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof ClimateHookFunction c && hash == c.hash
                && channel.equals(c.channel) && fallback.equals(c.fallback);
    }

    @Override
    public int hashCode() { return hash; }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return KeyDispatchDataCodec.of(CODEC);
    }
}
