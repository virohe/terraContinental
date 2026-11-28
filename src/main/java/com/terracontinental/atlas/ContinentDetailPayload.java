package com.terracontinental.atlas;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * One continent's map page at a finer step than the atlas's 512 blocks, so its page can zoom in
 * to where coves and valleys show. Per point a ground height (short, blocks) and an owner byte
 * (0 sea, 1 this continent, 2 other land), deflated. Point (i, j) is block (ox + i * step, oz + j * step).
 */
public record ContinentDetailPayload(String key, int ox, int oz, int step, int nx, int nz, byte[] packed)
        implements CustomPacketPayload {

    public static final Type<ContinentDetailPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "continent_detail"));

    public static final StreamCodec<ByteBuf, ContinentDetailPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                f.writeUtf(p.key);
                f.writeInt(p.ox);
                f.writeInt(p.oz);
                f.writeVarInt(p.step);
                f.writeVarInt(p.nx);
                f.writeVarInt(p.nz);
                f.writeByteArray(p.packed);
            },
            buf -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                return new ContinentDetailPayload(f.readUtf(), f.readInt(), f.readInt(), f.readVarInt(), f.readVarInt(),
                        f.readVarInt(), f.readByteArray(4 << 20));
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    static ContinentDetailPayload pack(String key, int ox, int oz, int step, int nx, int nz, short[] h, byte[] owner) {
        int nn = nx * nz;
        byte[] raw = new byte[3 * nn];
        for (int i = 0; i < nn; i++) {
            raw[2 * i] = (byte) (h[i] >> 8);
            raw[2 * i + 1] = (byte) h[i];
            raw[2 * nn + i] = owner[i];
        }
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 4);
        byte[] chunk = new byte[65536];
        while (!d.finished()) out.write(chunk, 0, d.deflate(chunk));
        d.end();
        return new ContinentDetailPayload(key, ox, oz, step, nx, nz, out.toByteArray());
    }

    /** Heights (blocks) and owners, each nx * nz. */
    public Object[] unpack() {
        int nn = nx * nz;
        byte[] raw = new byte[3 * nn];
        Inflater inf = new Inflater();
        inf.setInput(packed);
        try {
            int off = 0;
            while (off < raw.length && !inf.finished()) off += inf.inflate(raw, off, raw.length - off);
        } catch (DataFormatException e) {
            throw new IllegalStateException("bad continent detail payload", e);
        } finally {
            inf.end();
        }
        short[] h = new short[nn];
        byte[] o = new byte[nn];
        for (int i = 0; i < nn; i++) {
            h[i] = (short) ((raw[2 * i] << 8) | (raw[2 * i + 1] & 0xFF));
            o[i] = raw[2 * nn + i];
        }
        return new Object[]{h, o};
    }
}
