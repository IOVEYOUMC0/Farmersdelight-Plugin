package com.huidu.farmersdelight.util.compat;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the wiring of the optional Kaleidoscope Cookery integration: the knife rule consults the imported ids,
 * the registries are refreshed before recipes publish, and shutdown releases the other plugin's entries.
 */
class KaleidoscopeIntegrationTest {

    private static final Path PLUGIN = Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
            "FarmersDelightPlugin.java");
    private static final Path CONFIG_ACCESS = Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
            "PluginConfigAccess.java");
    private static final Path COORDINATOR = Path.of("src", "main", "java", "com", "huidu", "farmersdelight",
            "CraftEngineReadinessCoordinator.java");
    private static final Path COMPAT = Path.of("src", "main", "java", "com", "huidu", "farmersdelight", "util",
            "compat", "KaleidoscopeCompat.java");
    private static final Path BRIDGE = Path.of("src", "main", "java", "com", "huidu", "farmersdelight", "util",
            "compat", "KaleidoscopeStockpotBridge.java");
    private static final Path CONFIG = Path.of("src", "main", "resources", "config.yml");

    @Test
    void theKnifeRuleAcceptsImportedKnives() throws IOException {
        String configAccess = Files.readString(CONFIG_ACCESS);
        assertTrue(configAccess.contains("KaleidoscopeCompat.isImportedKnife(id)"),
                "the shared knife rule has to consult the ids the other plugin registered");
    }

    @Test
    void theOtherRegistriesAreReadBeforeRecipesPublish() throws IOException {
        String coordinator = Files.readString(COORDINATOR);
        int sync = coordinator.indexOf("KaleidoscopeCompat.sync(plugin);");
        int load = coordinator.indexOf("plugin.loadRecipeManagers(logKey);");
        assertTrue(sync >= 0, "the readiness pass has to refresh the other plugin's registries");
        assertTrue(load > sync, "and do it before the recipe managers build their tag index");
    }

    @Test
    void shutdownReleasesTheTagSourceAndTheContributedKnives() throws IOException {
        String plugin = Files.readString(PLUGIN);
        int disable = plugin.indexOf("public void onDisable()");
        int shutdown = plugin.indexOf("KaleidoscopeCompat.shutdown();", disable);
        assertTrue(shutdown > disable, "onDisable has to drop the external registrations");
        String compat = Files.readString(COMPAT);
        assertTrue(compat.contains("CommonTagResolver.unregisterSource(TAG_SOURCE)"),
                "the imported tag source is removed");
        assertTrue(compat.contains("unregisterContributedKnives()"), "and the contributed knives are withdrawn");
    }

    @Test
    void theStockpotBridgeDoesNotRegisterIntoTheOtherPluginsRecipeRegistry() throws IOException {
        String bridge = Files.readString(BRIDGE);
        String compat = Files.readString(COMPAT);
        assertFalse(bridge.contains("foodRecipes"), "the bridge matches through its event, not the recipe registry");
        assertFalse(bridge.contains("registerFlex"), "and never adds a KC flex recipe");
        assertFalse(bridge.contains("registerAccurate"), "and never adds a KC accurate recipe");
        assertFalse(compat.contains("foodRecipes"), "the compatibility layer never writes KC recipes");
        assertTrue(bridge.contains("if (rawOutput.invoke(event) != null)"),
                "a recipe registry match from Kaleidoscope always wins over the FarmersDelight fallback");
    }

    @Test
    void theStockpotBridgeUsesTheOtherPluginsRecipeEvent() throws IOException {
        String coordinator = Files.readString(COORDINATOR);
        int load = coordinator.indexOf("plugin.loadRecipeManagers(logKey);");
        int refresh = coordinator.indexOf("KaleidoscopeCompat.refreshStockpotFoods(plugin);", load);
        assertTrue(refresh > load, "the stockpot whitelist is built from the loaded recipe set");
        String compat = Files.readString(COMPAT).replace("\r\n", "\n");
        assertTrue(compat.contains("KaleidoscopeStockpotBridge.sync(plugin, other, stockpotRecipes)"),
                "the stockpot bridge has to follow the same lifecycle as the tag and knife registries");
        assertTrue(compat.contains("KaleidoscopeStockpotBridge.refreshAllowedFoods(plugin)"),
                "the published recipes feed the other plugin's ingredient whitelist");
        String bridge = Files.readString(BRIDGE);
        assertTrue(bridge.contains("StockpotMatchRecipeEvent$Post"),
                "the bridge listens to the merged Kaleidoscope recipe event");
        assertTrue(compat.contains("HeatSources.of(plugin).addCustomBlock(KC_STOVE_HEAT_SOURCE)"),
                "the lit Kaleidoscope stove heats FarmersDelight stations");
        assertTrue(compat.contains("stove-heat-source"), "and the heat bridge follows a config switch");
        assertTrue(compat.contains("private static void clearRegistrations() {\n        removeStoveHeatSource();"),
                "disabling the integration must also drop the heat-source declaration");
        assertTrue(compat.contains("!stockpotRecipes && !stoveHeatSource"),
                "a heat-only setup still reaches heat registration instead of the empty-integration return");
        assertTrue(bridge.contains("recipeGeneration"),
                "the ingredient whitelist is rebuilt only when the published recipe set changes");
        assertTrue(bridge.contains("registerAll"), "the whitelist first tries the KC batch API");
        assertTrue(bridge.contains("registerFoodsBatch.invoke"), "and applies the whole allow-list in one call");
        assertTrue(bridge.contains("registerFood.invoke"),
                "with a per-item fallback for newer Kaleidoscope builds");
        assertTrue(bridge.contains("applianceFoods"), "and registers the ingredients KC lets into the pot");
        assertTrue(bridge.contains("setOutput"), "and hands the matched recipe back to that event");
        assertTrue(bridge.contains("findMatchingRecipeByItemIds"),
                "FarmersDelight owns the recipe match, Kaleidoscope only receives the converted recipe");
    }

    @Test
    void theSwitchesGateEveryImportedFeature() throws IOException {
        String config = Files.readString(CONFIG);
        for (String key : new String[]{"item-tags:", "knives:", "knife-tags:", "stockpot-recipes:",
                "stove-heat-source:"}) {
            assertTrue(config.contains(key), "config.yml has to document " + key);
        }
        String compat = Files.readString(COMPAT);
        assertFalse(compat.contains("getPlugin(\"" + "KaleidoscopeCookeryPlugin" + "\").getClass().getName()"),
                "the other plugin is reached by its public API, not by its plugin class");
    }
}
