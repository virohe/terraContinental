package com.terracontinental.atlas;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The live half of the World Atlas: the running pregen, which continents are done, and the
 * chunks/s the pregen estimate uses. Sent inside {@link WorldMapPayload} when the book opens and
 * on its own ({@link Payload}) while it stays open, so progress shows in the book and never in chat
 * (user, 2026-11-28).
 *
 * @param cps      chunks/s for estimates: this world's last measured pregen rate, else a typical one
 * @param measured whether {@code cps} was measured in this world
 * @param message  a one-off note for the reader (a refused start), or ""
 */
public record AtlasStatus(@Nullable Job job, List<String> pregenerated, float cps, boolean measured, String message) {

    /** A running pregen. {@code phase} is chunks or lods. */
    public record Job(String key, String name, String phase, int done, int total, float rate, long etaSecs,
                      boolean paused) {
    }

    /** Typical rates: the Sinnoh pregen on a dedicated server ran 16-30 chunks/s, single-player ~5. */
    static final float DEDICATED_CPS = 21f, SINGLE_PLAYER_CPS = 5f;

    public static AtlasStatus of(MinecraftServer server, String message) {
        PregenJob j = PregenJob.active();
        Set<String> done = PregenJob.pregenerated(server);
        float[] measured = PregenJob.measuredRate(server);
        float cps = measured != null ? measured[0] : server.isDedicatedServer() ? DEDICATED_CPS : SINGLE_PLAYER_CPS;
        return new AtlasStatus(j == null ? null : j.snapshot(), new ArrayList<>(done), cps, measured != null, message);
    }

    public static final StreamCodec<ByteBuf, AtlasStatus> CODEC = StreamCodec.of(
            (buf, s) -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                f.writeBoolean(s.job != null);
                if (s.job != null) {
                    Job j = s.job;
                    f.writeUtf(j.key);
                    f.writeUtf(j.name);
                    f.writeUtf(j.phase);
                    f.writeVarInt(j.done);
                    f.writeVarInt(j.total);
                    f.writeFloat(j.rate);
                    f.writeVarLong(Math.max(0, j.etaSecs));
                    f.writeBoolean(j.paused);
                }
                f.writeVarInt(s.pregenerated.size());
                for (String k : s.pregenerated) f.writeUtf(k);
                f.writeFloat(s.cps);
                f.writeBoolean(s.measured);
                f.writeUtf(s.message);
            },
            buf -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                Job job = f.readBoolean() ? new Job(f.readUtf(), f.readUtf(), f.readUtf(), f.readVarInt(), f.readVarInt(),
                        f.readFloat(), f.readVarLong(), f.readBoolean()) : null;
                int n = f.readVarInt();
                List<String> keys = new ArrayList<>(n);
                for (int i = 0; i < n; i++) keys.add(f.readUtf());
                return new AtlasStatus(job, keys, f.readFloat(), f.readBoolean(), f.readUtf());
            });

    /** The status on its own, answering the open book's polls and actions. */
    public record Payload(AtlasStatus status) implements CustomPacketPayload {
        public static final Type<Payload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_status"));
        public static final StreamCodec<ByteBuf, Payload> CODEC = AtlasStatus.CODEC.map(Payload::new, Payload::status);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * What the open book asks of the server: {@code status}, {@code detail} (arg: continent key),
     * {@code start} (arg: continent key), {@code pause}, {@code resume}, {@code cancel}.
     */
    public record Action(String action, String arg) implements CustomPacketPayload {
        public static final Type<Action> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_action"));
        public static final StreamCodec<ByteBuf, Action> CODEC = StreamCodec.of(
                (buf, a) -> {
                    FriendlyByteBuf f = new FriendlyByteBuf(buf);
                    f.writeUtf(a.action, 32);
                    f.writeUtf(a.arg, 64);
                },
                buf -> {
                    FriendlyByteBuf f = new FriendlyByteBuf(buf);
                    return new Action(f.readUtf(32), f.readUtf(64));
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
