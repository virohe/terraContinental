package com.terracontinental.atlas;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * How far the world's first chart has got, 0 to 1, or below 0 once it's done. The atlas books in
 * the reader's hotbar draw their cooldown sweep from it, so the sweep is the chart's real progress
 * rather than a guess at how long it takes (TI-107: world 98's chart outlasted the guessed sweep
 * and the book could be used again before the map was ready).
 */
public record AtlasChartPayload(float progress) implements CustomPacketPayload {

    public static final Type<AtlasChartPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_chart"));

    public static final StreamCodec<ByteBuf, AtlasChartPayload> CODEC =
            ByteBufCodecs.FLOAT.map(AtlasChartPayload::new, AtlasChartPayload::progress);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
