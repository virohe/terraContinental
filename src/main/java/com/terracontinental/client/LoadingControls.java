package com.terracontinental.client;

import com.terracontinental.TerraContinental;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * The "Try a New Seed" and "New Villages" buttons under the loading map, and their confirmation
 * (the user, 2026-11-10; New Villages 2026-12-06). A click doesn't discard anything yet: the button turns into "Keep This World" where it stands, and
 * the button that really discards appears somewhere else, so a double click, or a second click
 * where the first one was, keeps the world. {@link PlanMapRenderer} places and shows them each frame.
 */
@EventBusSubscriber(modid = TerraContinental.MOD_ID, value = Dist.CLIENT)
public final class LoadingControls {

    static final int BUTTON_H = 20, TRY_W = 120, VILLAGES_W = 110, CONFIRM_W = 150;

    private static final Component TRY = Component.literal("Try a New Seed");
    private static final Component KEEP = Component.literal("Keep This World");
    private static final Component VILLAGES = Component.literal("New Villages");
    private static final Component DISCARD = Component.literal("Discard and Retry").withStyle(ChatFormatting.RED);
    private static final Component REMAKE = Component.literal("Discard and Remake").withStyle(ChatFormatting.RED);

    /** Asking "are you sure?"; kept across re-inits (a window resize builds new buttons). */
    static boolean confirming;
    /** What the confirmation is for: the same seed with new villages, or a new seed. */
    static boolean villagesOnly;
    static Button tryButton, villagesButton, confirmButton;

    private LoadingControls() {}

    @SubscribeEvent
    public static void onInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof LevelLoadingScreen)) return;
        tryButton = Button.builder(TRY, b -> {
            if (!confirming) villagesOnly = false;
            confirming = !confirming;
            sync();
        }).size(TRY_W, BUTTON_H).build();
        villagesButton = Button.builder(VILLAGES, b -> {
            confirming = true;
            villagesOnly = true;
            sync();
        }).size(VILLAGES_W, BUTTON_H).build();
        confirmButton = Button.builder(DISCARD, b -> {
            confirming = false;
            SeedRetry.confirm(villagesOnly);
        }).size(CONFIRM_W, BUTTON_H).build();
        sync();
        tryButton.visible = villagesButton.visible = confirmButton.visible = false; // until the map is drawn
        event.addListener(tryButton);
        event.addListener(villagesButton);
        event.addListener(confirmButton);
    }

    private static void sync() {
        tryButton.setMessage(confirming ? KEEP : TRY);
        confirmButton.setMessage(villagesOnly ? REMAKE : DISCARD);
    }

    /** The screen is gone: forget the buttons and any half-made confirmation. */
    public static void reset() {
        confirming = false;
        villagesOnly = false;
        tryButton = villagesButton = confirmButton = null;
    }
}
