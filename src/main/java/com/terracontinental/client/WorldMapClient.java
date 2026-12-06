package com.terracontinental.client;

import com.terracontinental.atlas.AtlasStatus;
import com.terracontinental.atlas.ContinentDetailPayload;
import com.terracontinental.atlas.WorldMapPayload;
import net.minecraft.client.Minecraft;

/** Client side of the World Atlas payloads; only loaded on the client. */
public final class WorldMapClient {
    private WorldMapClient() {
    }

    public static void open(WorldMapPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        // Re-opened while open (a second click on a lectern): keep the reader's page.
        if (mc.screen instanceof AtlasBookScreen book) {
            book.status(payload.status());
            return;
        }
        mc.setScreen(new AtlasBookScreen(payload));
    }

    public static void status(AtlasStatus status) {
        var screen = Minecraft.getInstance().screen;
        if (screen instanceof AtlasBookScreen book) book.status(status);
        else if (screen instanceof AfkPregenScreen afk) afk.status(status);
    }

    public static void detail(ContinentDetailPayload detail) {
        if (Minecraft.getInstance().screen instanceof AtlasBookScreen book) book.detail(detail);
    }

    public static void villages(com.terracontinental.atlas.AtlasVillagesPayload p) {
        if (Minecraft.getInstance().screen instanceof AtlasBookScreen book) book.villages(p);
    }

    public static void layer(com.terracontinental.atlas.AtlasLayerPayload p) {
        if (Minecraft.getInstance().screen instanceof AtlasBookScreen book) book.layer(p);
    }
}
