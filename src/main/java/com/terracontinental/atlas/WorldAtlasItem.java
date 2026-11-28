package com.terracontinental.atlas;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;

/**
 * The World Atlas: a book (it sits on a lectern, through {@code #minecraft:lectern_books}) that
 * opens the whole world's simulated land with its named continents, a page spread per continent,
 * and from there an admin can pregenerate one. Admin-only: anyone else who holds one is told so.
 * Given by /continental world-map. The book screen is {@code client.AtlasBookScreen}, the server
 * side {@link AtlasServer}.
 */
public final class WorldAtlasItem extends Item {

    public WorldAtlasItem() {
        super(new Item.Properties().stacksTo(1).rarity(Rarity.EPIC));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer sp)) return InteractionResultHolder.success(stack);
        level.playSound(null, sp.getX(), sp.getY(), sp.getZ(), SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 1f, 1f);
        AtlasServer.open(sp);
        return InteractionResultHolder.consume(stack);
    }

    /** Opens the atlas for a player (kept for callers of the old entry point). */
    public static void open(ServerPlayer sp) {
        AtlasServer.open(sp);
    }
}
