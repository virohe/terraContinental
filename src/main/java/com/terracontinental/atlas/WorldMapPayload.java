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
 * The atlas, sent to an admin who opens the World Atlas book. Per point one byte of height
 * (8 blocks a step from sea level) and one of owner (0 sea, 255 island, else continent + 1),
 * deflated: ~440k points come to a few hundred KB, under the 1 MB custom-payload limit.
 */
public record WorldMapPayload(int half, int step, int sea, int border, byte[] packed, List<Entry> continents,
                              List<Village> villages, AtlasStatus status, boolean admin) implements CustomPacketPayload {

    public static final Type<WorldMapPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("terra_continental", "world_map"));

    public record Entry(String name, String key, float areaKm2, int centerX, int centerZ,
                        int minX, int minZ, int maxX, int maxZ, int peakX, int peakZ, int peakY) {
    }

    /**
     * A settlement. {@code continent} is its index in {@link #continents}, or -1; {@code tier} is
     * hamlet, village, town or city. {@code kind} is "" for a Terra Towns settlement, else the
     * structure id of a village the world generates (the admin atlas lists those too).
     */
    public record Village(String name, int x, int z, String tier, boolean gymCleared, boolean discovered,
                          int continent, String kind) {
        public boolean hamlet() {
            return "hamlet".equals(tier);
        }

        public void write(FriendlyByteBuf f) {
            f.writeUtf(name);
            f.writeInt(x);
            f.writeInt(z);
            f.writeUtf(tier);
            f.writeBoolean(gymCleared);
            f.writeBoolean(discovered);
            f.writeVarInt(continent + 1);
            f.writeUtf(kind);
        }

        public static Village read(FriendlyByteBuf f) {
            return new Village(f.readUtf(), f.readInt(), f.readInt(), f.readUtf(), f.readBoolean(), f.readBoolean(),
                    f.readVarInt() - 1, f.readUtf());
        }
    }

    public static final StreamCodec<ByteBuf, WorldMapPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                f.writeVarInt(p.half);
                f.writeVarInt(p.step);
                f.writeVarInt(p.sea);
                f.writeVarInt(p.border);
                f.writeByteArray(p.packed);
                f.writeVarInt(p.continents.size());
                for (Entry e : p.continents) {
                    f.writeUtf(e.name);
                    f.writeUtf(e.key);
                    f.writeFloat(e.areaKm2);
                    f.writeInt(e.centerX);
                    f.writeInt(e.centerZ);
                    f.writeInt(e.minX);
                    f.writeInt(e.minZ);
                    f.writeInt(e.maxX);
                    f.writeInt(e.maxZ);
                    f.writeInt(e.peakX);
                    f.writeInt(e.peakZ);
                    f.writeInt(e.peakY);
                }
                f.writeVarInt(p.villages.size());
                for (Village v : p.villages) v.write(f);
                AtlasStatus.CODEC.encode(buf, p.status);
                f.writeBoolean(p.admin);
            },
            buf -> {
                FriendlyByteBuf f = new FriendlyByteBuf(buf);
                int half = f.readVarInt(), step = f.readVarInt(), sea = f.readVarInt(), border = f.readVarInt();
                byte[] packed = f.readByteArray(4 << 20);
                int count = f.readVarInt();
                List<Entry> list = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    list.add(new Entry(f.readUtf(), f.readUtf(), f.readFloat(), f.readInt(), f.readInt(),
                            f.readInt(), f.readInt(), f.readInt(), f.readInt(), f.readInt(), f.readInt(), f.readInt()));
                }
                int nv = f.readVarInt();
                List<Village> villages = new ArrayList<>(nv);
                for (int i = 0; i < nv; i++) villages.add(Village.read(f));
                AtlasStatus status = AtlasStatus.CODEC.decode(buf);
                return new WorldMapPayload(half, step, sea, border, packed, list, villages, status, f.readBoolean());
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public int n() {
        return 2 * half + 1;
    }

    public static WorldMapPayload of(ContinentAtlas a, int border, List<int[]> peaks, List<Village> villages,
                                     AtlasStatus status, boolean admin) {
        int nn = a.n * a.n;
        byte[] raw = new byte[2 * nn];
        for (int i = 0; i < nn; i++) {
            raw[i] = (byte) Math.max(-127, Math.min(127, Math.floorDiv(a.height[i] - a.sea, 8)));
            int l = a.label[i];
            raw[nn + i] = l == 0 ? 0 : a.componentContinent[l - 1] < 0 ? (byte) 255 : (byte) (a.componentContinent[l - 1] + 1);
        }
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 4);
        byte[] chunk = new byte[65536];
        while (!d.finished()) out.write(chunk, 0, d.deflate(chunk));
        d.end();
        List<Entry> list = new ArrayList<>();
        for (ContinentAtlas.Continent c : a.continents) {
            int[] pk = peaks.get(c.id());
            list.add(new Entry(c.name(), c.key(), (float) c.areaKm2(), c.centerX(), c.centerZ(),
                    c.minX(), c.minZ(), c.maxX(), c.maxZ(), pk[0], pk[1], pk[2]));
        }
        byte[] packed = out.toByteArray();
        com.mojang.logging.LogUtils.getLogger().info("[atlas] world map payload: {} KB for {} points", packed.length / 1024, nn);
        return new WorldMapPayload(a.half, ContinentAtlas.STEP, a.sea, border, packed, list, villages, status, admin);
    }

    /** {heights, owners}, each n x n. */
    public byte[][] unpack() {
        int nn = n() * n();
        byte[] raw = new byte[2 * nn];
        Inflater inf = new Inflater();
        inf.setInput(packed);
        try {
            int off = 0;
            while (off < raw.length && !inf.finished()) off += inf.inflate(raw, off, raw.length - off);
        } catch (DataFormatException e) {
            throw new IllegalStateException("bad world map payload", e);
        } finally {
            inf.end();
        }
        byte[] h = new byte[nn], o = new byte[nn];
        System.arraycopy(raw, 0, h, 0, nn);
        System.arraycopy(raw, nn, o, 0, nn);
        return new byte[][]{h, o};
    }
}
