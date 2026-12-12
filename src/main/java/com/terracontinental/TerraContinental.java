package com.terracontinental;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import com.terracontinental.commands.BiomeMapCommand;
import com.terracontinental.commands.DumpBiomesCommand;
import com.terracontinental.config.TerraConfig;
import com.terracontinental.config.TerraStructureConfig;
import com.terracontinental.density.CaveDepthFunction;
import com.terracontinental.density.SpawnClimateMask;
import com.terracontinental.density.RadialFalloffFunction;
import com.terracontinental.density.ScaledWeirdnessFunction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

@Mod(TerraContinental.MOD_ID)
public class TerraContinental {

    public static final String MOD_ID = "terra_continental";
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final DeferredRegister<MapCodec<? extends DensityFunction>> DENSITY_FUNCTION_TYPES =
            DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, MOD_ID);

    public static final Supplier<MapCodec<RadialFalloffFunction>> RADIAL_FALLOFF =
            DENSITY_FUNCTION_TYPES.register("radial_falloff", () -> RadialFalloffFunction.CODEC);

    public static final Supplier<MapCodec<ScaledWeirdnessFunction>> SCALED_WEIRDNESS =
            DENSITY_FUNCTION_TYPES.register("scaled_weirdness", () -> ScaledWeirdnessFunction.CODEC);

    public static final Supplier<MapCodec<CaveDepthFunction>> CAVE_DEPTH =
            DENSITY_FUNCTION_TYPES.register("cave_depth_scale", () -> CaveDepthFunction.CODEC);

    public static final Supplier<MapCodec<SpawnClimateMask>> SPAWN_CLIMATE_MASK =
            DENSITY_FUNCTION_TYPES.register("spawn_climate_mask", () -> SpawnClimateMask.CODEC);

    // The climate hook: TC's own climate unless a climate mod (Terra Climate) sets a provider.
    public static final Supplier<MapCodec<com.terracontinental.api.ClimateHookFunction>> CLIMATE_HOOK =
            DENSITY_FUNCTION_TYPES.register("climate_hook", () -> com.terracontinental.api.ClimateHookFunction.CODEC);

    public static final Supplier<MapCodec<com.terracontinental.density.GiantPeaksFunction>> GIANT_PEAKS =
            DENSITY_FUNCTION_TYPES.register("giant_peaks", () -> com.terracontinental.density.GiantPeaksFunction.CODEC);

    // From Tectonic (MIT, (c) the Tectonic authors); used by resourcepacks/terrain.
    public static final Supplier<MapCodec<com.terracontinental.terrain.InvertFunction>> INVERT =
            DENSITY_FUNCTION_TYPES.register("invert", () -> com.terracontinental.terrain.InvertFunction.CODEC);

    public static final Supplier<MapCodec<com.terracontinental.terrain.ClampBetweenFunction>> CLAMP_BETWEEN =
            DENSITY_FUNCTION_TYPES.register("clamp_between", () -> com.terracontinental.terrain.ClampBetweenFunction.CODEC);

    public static final Supplier<MapCodec<com.terracontinental.terrain.AtYFunction>> AT_Y =
            DENSITY_FUNCTION_TYPES.register("at_y", () -> com.terracontinental.terrain.AtYFunction.CODEC);

    public static final DeferredRegister<net.minecraft.world.level.levelgen.feature.Feature<?>> FEATURES =
            DeferredRegister.create(Registries.FEATURE, MOD_ID);

    /** Snow pack, bare rock and glaciers around the snow line (playtest 2026-10-31). */
    public static final Supplier<com.terracontinental.alpine.AlpineSurfaceFeature> ALPINE_SURFACE =
            FEATURES.register("alpine_surface", () -> new com.terracontinental.alpine.AlpineSurfaceFeature(
                    net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration.CODEC));

    public static final DeferredRegister<net.minecraft.world.level.levelgen.placement.PlacementModifierType<?>> PLACEMENT_MODIFIERS =
            DeferredRegister.create(Registries.PLACEMENT_MODIFIER_TYPE, MOD_ID);

    public static final Supplier<net.minecraft.world.level.levelgen.placement.PlacementModifierType<com.terracontinental.terrain.HeightStabilizedCount>> HEIGHT_STABILIZED_COUNT =
            PLACEMENT_MODIFIERS.register("height_stabilized_count", () -> () -> com.terracontinental.terrain.HeightStabilizedCount.CODEC);

    public static final DeferredRegister<net.minecraft.world.level.levelgen.structure.placement.StructurePlacementType<?>> PLACEMENT_TYPES =
            DeferredRegister.create(Registries.STRUCTURE_PLACEMENT, MOD_ID);

    /** Spawn-continent villages placed by plan, not by grid (village audit, 2026-10-18). */
    public static final Supplier<net.minecraft.world.level.levelgen.structure.placement.StructurePlacementType<com.terracontinental.spawn.SpawnVillagePlacement>> SPAWN_VILLAGE_PLACEMENT =
            PLACEMENT_TYPES.register("spawn_village", () -> () -> com.terracontinental.spawn.SpawnVillagePlacement.CODEC);

    /** A few sites on every continent: the abandoned villages, Forgotten villages and Pumpkin Patches. */
    public static final Supplier<net.minecraft.world.level.levelgen.structure.placement.StructurePlacementType<com.terracontinental.spawn.PerContinentPlacement>> PER_CONTINENT_PLACEMENT =
            PLACEMENT_TYPES.register("per_continent", () -> () -> com.terracontinental.spawn.PerContinentPlacement.CODEC);

    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    /** The World Atlas: the whole world's continents, for admins (/terracontinental world-atlas). */
    public static final net.neoforged.neoforge.registries.DeferredItem<com.terracontinental.atlas.WorldAtlasItem> WORLD_ATLAS =
            ITEMS.register("world_atlas", () -> new com.terracontinental.atlas.WorldAtlasItem(false));
    /** The Admin Atlas: the World Atlas plus every village and hamlet, teleports and map layers (/terracontinental admin-atlas). */
    public static final net.neoforged.neoforge.registries.DeferredItem<com.terracontinental.atlas.WorldAtlasItem> ADMIN_ATLAS =
            ITEMS.register("admin_atlas", () -> new com.terracontinental.atlas.WorldAtlasItem(true));

    public TerraContinental(IEventBus modEventBus, ModContainer modContainer) {
        ITEMS.register(modEventBus);
        modEventBus.addListener((net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent e) -> {
            var r = e.registrar("3").optional();
            boolean client = net.neoforged.fml.loading.FMLEnvironment.dist.isClient();
            r.playToClient(com.terracontinental.atlas.WorldMapPayload.TYPE, com.terracontinental.atlas.WorldMapPayload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.open(payload);
                    }));
            r.playToClient(com.terracontinental.atlas.AtlasStatus.Payload.TYPE, com.terracontinental.atlas.AtlasStatus.Payload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.status(payload.status());
                    }));
            r.playToClient(com.terracontinental.atlas.ContinentDetailPayload.TYPE, com.terracontinental.atlas.ContinentDetailPayload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.detail(payload);
                    }));
            r.playToClient(com.terracontinental.atlas.AtlasVillagesPayload.TYPE, com.terracontinental.atlas.AtlasVillagesPayload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.villages(payload);
                    }));
            r.playToClient(com.terracontinental.atlas.AtlasLayerPayload.TYPE, com.terracontinental.atlas.AtlasLayerPayload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.layer(payload);
                    }));
            r.playToClient(com.terracontinental.atlas.AtlasChartPayload.TYPE, com.terracontinental.atlas.AtlasChartPayload.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> {
                        if (client) com.terracontinental.client.WorldMapClient.chart(payload.progress());
                    }));
            r.playToServer(com.terracontinental.atlas.AtlasStatus.Action.TYPE, com.terracontinental.atlas.AtlasStatus.Action.CODEC,
                    (payload, ctx) -> ctx.enqueueWork(() -> com.terracontinental.atlas.AtlasServer.handle(payload, ctx)));
        });
        DENSITY_FUNCTION_TYPES.register(modEventBus);
        PLACEMENT_TYPES.register(modEventBus);
        PLACEMENT_MODIFIERS.register(modEventBus);
        FEATURES.register(modEventBus);
        adoptLegacyConfig("terra_incognita-common.toml", "terra_continental-common.toml");
        modContainer.registerConfig(ModConfig.Type.COMMON, TerraConfig.SPEC, "terra_continental-common.toml");
        // COMMON, not SERVER (0.8.2): a server config loads per world as the server starts, after
        // the world's structure placements are built, so the spacing multipliers read "not
        // loaded" and never applied (TI-102). A common config is loaded before any world.
        modContainer.registerConfig(ModConfig.Type.COMMON, TerraStructureConfig.SPEC, "terra_continental-structures.toml");
        modContainer.registerConfig(ModConfig.Type.CLIENT, com.terracontinental.config.TerraClientConfig.SPEC, "terra_continental-client.toml");
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) com.terracontinental.client.ClientSetup.init();
        if (net.neoforged.fml.ModList.get().isLoaded("distanthorizons")) {
            try {
                com.terracontinental.atlas.HorizonLods.register();
            } catch (Throwable t) {
                LOGGER.warn("[horizon] Distant Horizons' API isn't usable: {}", t.toString());
            }
        }
        modEventBus.addListener(TerraContinental::addPackFinders);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.atlas.AtlasServer::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(DumpBiomesCommand::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(BiomeMapCommand::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.CaveCensusCommand::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.VillagesCommand::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.VillagesCommand::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.atlas.AtlasServer::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.spawn.VillagePoolCheck::onServerStarted);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.ContinentsCommand::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.ContinentsCommand::onServerTick);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.ContinentsCommand::onServerStarted);
        NeoForge.EVENT_BUS.addListener(com.terracontinental.commands.ContinentsCommand::onServerStopping);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerAboutToStartEvent e) -> {
            com.terracontinental.plan.WorldCache.forgetInstall();
            com.terracontinental.worldtype.WorldTypeCheck.run(e.getServer());
        });
        // Start the world plan as the overworld loads, before the spawn area generates: the loading
        // screen draws it, and the village planner reads its land from it.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Load e) -> {
            if (e.getLevel() instanceof net.minecraft.server.level.ServerLevel sl
                    && sl.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
                // First: the plan's own sampling reaches the giants, which the solver measures.
                com.terracontinental.density.GiantRange.register(sl);
                com.terracontinental.plan.WorldPlan.get(sl);
                com.terracontinental.alpine.Alpine.load(sl);
                com.terracontinental.structure.DryStarts.load(sl);
                com.terracontinental.terrain.BeachLine.load(sl);
            }
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.LevelEvent.Unload e) -> {
            if (e.getLevel() instanceof net.minecraft.server.level.ServerLevel sl
                    && sl.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
                com.terracontinental.density.GiantRange.unregisterAll();
                com.terracontinental.terrain.BeachLine.unload();
            }
        });
        // Plan the spawn villages off-thread as soon as the server is up (or read the plan kept in the
        // world), so the first new chunk doesn't wait for it.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStartedEvent e) ->
                java.util.concurrent.CompletableFuture.runAsync(() -> com.terracontinental.spawn.SpawnVillagePlanner.get(e.getServer().overworld())));
    }

    /**
     * This mod was called terra_incognita until 0.8.0 (renamed so it no longer shares a name
     * with the modpack). Without this, an instance upgrading from 0.7.x would silently fall back
     * to default config values and lose its tuning. Copies, never moves: the old file stays as
     * a backup, and once the new file exists it wins. The structures config is per-world and
     * its one setting is inert (TI-102), so it is not carried over.
     */
    private static void adoptLegacyConfig(String legacyName, String name) {
        Path dir = FMLPaths.CONFIGDIR.get();
        Path legacy = dir.resolve(legacyName);
        Path current = dir.resolve(name);
        if (Files.exists(current) || !Files.exists(legacy)) return;
        try {
            Files.copy(legacy, current);
            LOGGER.info("Carried {} over to {} (mod renamed from terra_incognita)", legacyName, name);
        } catch (IOException e) {
            LOGGER.warn("Could not carry {} over to {}; using defaults", legacyName, name, e);
        }
    }

    /**
     * Registers the terrain as an always-active BUILT-IN datapack: resourcepacks/terrain, Terra
     * Continental's own terrain (absorbed from Tectonic, MIT, 2026-10-30; one pack since 0.10.0).
     * Built in and on TOP so its overrides of minecraft:overworld's noise router win over other
     * mods' data; mod data in the jar would load below them.
     */
    private static void addPackFinders(AddPackFindersEvent event) {
        if (event.getPackType() == PackType.SERVER_DATA) {
            event.addPackFinders(
                    ResourceLocation.fromNamespaceAndPath(MOD_ID, "resourcepacks/terrain"),
                    PackType.SERVER_DATA,
                    Component.literal("Terra Continental terrain"),
                    PackSource.BUILT_IN,
                    true,
                    Pack.Position.TOP);
            // Raised tree canopies (horse clearance). This lived only as the world datapack
            // "terra_forests" in one Goofball Haven save, so every other world -- including
            // every new test world -- silently generated vanilla-height trees. Built in and
            // always active now, stacked above the biome mods' own data so its overrides of
            // minecraft: and biomeswevegone: tree features win. Source of truth is still
            // build-bigtrees-datapack.ps1; re-copy its output here when retuning.
            event.addPackFinders(
                    ResourceLocation.fromNamespaceAndPath(MOD_ID, "resourcepacks/big_trees"),
                    PackType.SERVER_DATA,
                    Component.literal("Terra Continental big trees"),
                    PackSource.BUILT_IN,
                    true,
                    Pack.Position.TOP);
            // Sparse villages: both village grids (vanilla's and BWG's) widened 3.8x, which
            // measured ~10 villages on the Goofball Haven spawn continent. This too existed only
            // as a world datapack ("terra_distant_towns") in that one save, so every other
            // world got vanilla density - denser, in fact, since this jar's own
            // structure_set/villages.json was 32/8 for the (dead) spacing mixin. Source of truth
            // is build-village-spacing-datapack.ps1; re-copy its output here when retuning.
            event.addPackFinders(
                    ResourceLocation.fromNamespaceAndPath(MOD_ID, "resourcepacks/distant_towns"),
                    PackType.SERVER_DATA,
                    Component.literal("Terra Continental distant towns"),
                    PackSource.BUILT_IN,
                    true,
                    Pack.Position.TOP);
            // BWG's open grasslands accept plains villages (village audit, 2026-10-18: coconino
            // meadow, prairie, allium shrubland and amaranth grassland cover 10-20% of a spawn
            // continent and took no village; tagging them lifted grid success from 14% to 21%).
            // The tag entries are optional, so the pack is harmless without BWG. (Not a load
            // condition: a failed condition on a tag file empties the whole tag, vanilla plains
            // villages included.)
            event.addPackFinders(
                    ResourceLocation.fromNamespaceAndPath(MOD_ID, "resourcepacks/village_biomes"),
                    PackType.SERVER_DATA,
                    Component.literal("Terra Continental village biomes"),
                    PackSource.BUILT_IN,
                    true,
                    Pack.Position.TOP);
            // End biome variety. A world made with a non-BetterX world type keeps vanilla's
            // TheEndBiomeSource, which WorldWeaver patches to pick BetterEnd biomes from the
            // climate sampler's TEMPERATURE -- a constant 0 in vanilla's End router, so every
            // pick landed mid-list: all highlands/midlands glowing_grasslands, all small
            // islands flower_islets (world 67, 2026-09-29). This pack gives the End router a
            // real 2D temperature noise; nothing else in the End reads temperature, so terrain
            // is unchanged. Harmless on BetterX worlds (WoverEndBiomeSource ignores it).
            event.addPackFinders(
                    ResourceLocation.fromNamespaceAndPath(MOD_ID, "resourcepacks/end_biomes"),
                    PackType.SERVER_DATA,
                    Component.literal("Terra Continental End biomes"),
                    PackSource.BUILT_IN,
                    true,
                    Pack.Position.TOP);
        }
    }
}
