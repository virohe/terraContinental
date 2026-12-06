package com.terracontinental.atlas;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * One of the admin atlas's extra map layers for a continent page (user, 2026-12-06: a three-way
 * switch, default / climate / biome). Point (i, j) is block (ox + i * step, oz + j * step).
 *
 * <ul>
 *   <li>{@code biome}: one byte per point, an index into {@code names} (biome ids).</li>
 *   <li>{@code climate}: two bytes per point, temperature then vegetation (the noise router's
 *       climate, so Terra Climate's when it runs), each -1.5..1.5 mapped to 0..255;
 *       {@code names} is empty.</li>
 * </ul>
 */
public record AtlasLayerPayload(String key, String layer, int ox, int oz, int step, int nx, int nz,
                                List<String> names, byte[] packed) implements CustomPacketPayload {

    public static final Type<AtlasLayerPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "atlas_layer"));

    public static final StreamCodec<ByteBuf, AtlasLayerPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                f.writeUtf(p.key);
                f.writeUtf(p.layer);
                f.writeInt(p.ox);
                f.writeInt(p.oz);
                f.writeVarInt(p.step);
                f.writeVarInt(p.nx);
                f.writeVarInt(p.nz);
                f.writeVarInt(p.names.size());
                for (String n : p.names) f.writeUtf(n);
                f.writeByteArray(p.packed);
            },
            buf -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                String key = f.readUtf(), layer = f.readUtf();
                int ox = f.readInt(), oz = f.readInt(), step = f.readVarInt(), nx = f.readVarInt(), nz = f.readVarInt();
                int nn = f.readVarInt();
                List<String> names = new ArrayList<>(nn);
                for (int i = 0; i < nn; i++) names.add(f.readUtf());
                return new AtlasLayerPayload(key, layer, ox, oz, step, nx, nz, names, f.readByteArray(4 << 20));
            });

    /** Climate values are stored in this range. */
    public static final double CLIMATE_MIN = -1.5, CLIMATE_MAX = 1.5;

    public static byte climateByte(double v) {
        double t = (v - CLIMATE_MIN) / (CLIMATE_MAX - CLIMATE_MIN);
        return (byte) Math.max(0, Math.min(255, Math.round(t * 255)));
    }

    public static double climateValue(byte b) {
        return CLIMATE_MIN + (b & 0xFF) / 255.0 * (CLIMATE_MAX - CLIMATE_MIN);
    }

    static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 4 + 64);
        byte[] chunk = new byte[65536];
        while (!d.finished()) out.write(chunk, 0, d.deflate(chunk));
        d.end();
        return out.toByteArray();
    }

    /** The raw bytes: nx * nz for a biome layer, 2 * nx * nz for climate (temperatures, then vegetation). */
    public byte[] unpack() {
        byte[] raw = new byte[("climate".equals(layer) ? 2 : 1) * nx * nz];
        Inflater inf = new Inflater();
        inf.setInput(packed);
        try {
            int off = 0;
            while (off < raw.length && !inf.finished()) off += inf.inflate(raw, off, raw.length - off);
        } catch (DataFormatException e) {
            throw new IllegalStateException("bad atlas layer payload", e);
        } finally {
            inf.end();
        }
        return raw;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
