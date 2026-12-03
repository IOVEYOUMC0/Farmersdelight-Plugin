package com.huidu.farmersdelight;

import com.huidu.farmersdelight.config.PetFoodConfig;
import com.huidu.farmersdelight.pack.PackSections;
import com.huidu.farmersdelight.registry.BehaviorRegistrar;
import com.huidu.farmersdelight.resource.ResourceInstaller;
import com.huidu.farmersdelight.tool.ToolRegistry;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.compat.ProtectionChecks;

/**
 * Everything the plugin registers during the load phase, before CraftEngine starts parsing its packs.
 */
final class LoadPhaseRegistrar {

    private final FarmersDelightPlugin plugin;

    LoadPhaseRegistrar(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Runs the whole load phase after the plugin has claimed its data folder and config files.
     *
     * @return the pack sections this plugin owns, to be published on the plugin (null when another plugin
     * already took the section ids)
     */
    PackSections register() {
        // Load before CraftEngine's dependent plugins begin their enable phase, so recipes and advancements
        // read the same family-wide tag map.
        CommonTagResolver.reload(plugin);
        new ResourceInstaller(plugin, plugin.pluginJarFile()).installCraftEngineResourcesOnce();

        BehaviorRegistrar.registerBlockBehaviors(plugin);
        BehaviorRegistrar.registerItemBehaviors();
        BehaviorRegistrar.registerFunctions(plugin);
        BehaviorRegistrar.registerConditions();
        BehaviorRegistrar.registerLootFunctions();
        // Register the farmersdelight:sword settings modifier before CraftEngine parses item YAML files.
        ToolRegistry.register();
        // Register the farmersdelight:pet_food settings modifier before CraftEngine parses item YAML files.
        PetFoodConfig.setLogger(plugin.getLogger());
        PetFoodConfig.registerCraftEngineSetting();

        // Claimed here because CraftEngine hands the sections to the registered parsers during its own
        // onEnable, which runs after this method.
        PackSections sections = PackSections.register();
        // Registered in onLoad because WorldGuard locks its FlagRegistry once it enables; no-op without WG.
        ProtectionChecks.registerFlags();
        return sections;
    }
}
