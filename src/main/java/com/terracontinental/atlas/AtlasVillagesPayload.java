package com.terracontinental.atlas;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * The admin atlas's answer to "every village on this continent": the villages the world generates
 * there (the same search as /terracontinental villages), for the continent page's lists.
 */
public record AtlasVillagesPayload(String key, List<WorldMapPayload.Village> villages) implements CustomPacketPayload {

    public static final Type<AtlasVillagesPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_villages"));

    public static final StreamCodec<ByteBuf, AtlasVillagesPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                f.writeUtf(p.key);
                f.writeVarInt(p.villages.size());
                for (WorldMapPayload.Village v : p.villages) v.write(f);
            },
            buf -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                String key = f.readUtf();
                int n = f.readVarInt();
                List<WorldMapPayload.Village> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(WorldMapPayload.Village.read(f));
                return new AtlasVillagesPayload(key, list);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
