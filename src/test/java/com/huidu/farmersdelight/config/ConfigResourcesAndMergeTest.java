package com.huidu.farmersdelight.config;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the two behaviours the config manager relies on internally: a bundled YAML is parsed once per
 * resource path, and the missing-key merge short-circuits registry handling for files without registries.
 */
class ConfigResourcesAndMergeTest {

    /**
     * Minimal Plugin that only answers getResource, and counts the calls. A real
     * JavaPlugin cannot be instantiated in a unit test: its constructor needs a live server.
     */
    private static Plugin resourcePlugin(AtomicInteger reads) {
        InvocationHandler handler = (Object proxy, Method method, Object[] args) -> {
            if (method.getName().equals("getResource")) {
                reads.incrementAndGet();
                Path path = Path.of("src", "main", "resources", String.valueOf(args[0]));
                return Files.exists(path) ? Files.newInputStream(path) : null;
            }
            if (method.getName().equals("toString")) {
                return "resource-plugin";
            }
            throw new UnsupportedOperationException(method.getName());
        };
        return (Plugin) Proxy.newProxyInstance(
                ConfigResourcesAndMergeTest.class.getClassLoader(), new Class<?>[]{Plugin.class}, handler);
    }

    @Test
    void bundledYamlIsParsedOncePerResourcePath() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        Plugin plugin = resourcePlugin(reads);

        YamlConfiguration first = ConfigResources.yaml(plugin, "config.yml");
        YamlConfiguration second = ConfigResources.yaml(plugin, "config.yml");

        assertNotNull(first);
        assertSame(first, second, "the second read must be served from the cache");
        assertEquals(1, reads.get(), "the resource must be read exactly once");
        assertNotNull(first.getConfigurationSection("performance.warnings"),
                "parsed content is the real bundled config.yml");
    }

    @Test
    void missingResourceIsReportedAsAbsentWithoutRereading() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        Plugin plugin = resourcePlugin(reads);

        assertNull(ConfigResources.yaml(plugin, "no-such-file.yml"));
        assertNull(ConfigResources.yaml(plugin, "no-such-file.yml"));
        assertEquals(1, reads.get(), "a missing resource is remembered too");
    }

    @Test
    void mergingWithoutRegistrySectionsAddsEveryMissingSetting() throws Exception {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.loadFromString("""
                section:
                  child: 1
                other: leaf
                """);

        YamlConfiguration existing = new YamlConfiguration();
        existing.loadFromString("keep: kept\n");

        int added = ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of());

        // getKeys(true) reports a section before its children, and creating the section already creates the
        // child path, so the child is not counted a second time.
        assertEquals(2, added, "the section header and the scalar are added; the child rides along");
        assertEquals("kept", existing.getString("keep"), "an existing value is never replaced");
        assertTrue(existing.isConfigurationSection("section"));
        assertEquals(1, existing.getInt("section.child"));
        assertEquals("leaf", existing.getString("other"));

        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of()),
                "a second merge on the same shape adds nothing");
    }

    @Test
    void recipeModulesAreOptInAndMissingKeysPreserveOperatorChoices() throws Exception {
        var bundled = new YamlConfiguration();
        bundled.load(Path.of("src/main/resources/config.yml").toFile());
        var existing = new YamlConfiguration();
        try {
            RecipeModules.reload(existing);
            assertEquals(new RecipeModules(false, false), RecipeModules.current());
            assertFalse(bundled.getBoolean("recipe-search.enabled", true));
            assertFalse(bundled.getBoolean("recipe-favorites.enabled", true));
            existing.set("recipe-editor.enabled", false);
            existing.set("recipe-search.enabled", true);
            existing.set("recipe-favorites.custom", "keep");
            ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of());
            assertFalse(existing.getBoolean("recipe-editor.enabled", true));
            assertFalse(existing.getBoolean("recipe-favorites.enabled", true));
            assertEquals("keep", existing.getString("recipe-favorites.custom"));
            RecipeModules.reload(existing);
            assertEquals(new RecipeModules(true, false), RecipeModules.current());
            existing.set("recipe-search.enabled", false);
            existing.set("recipe-favorites.enabled", true);
            assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of()));
            RecipeModules.reload(existing);
            assertEquals(new RecipeModules(false, true), RecipeModules.current());
        } finally {
            RecipeModules.reset();
        }
    }

    @Test
    void firstSplitKeepsOnlyConfiguredStrawRulesAndCanBeRetried(@TempDir Path directory) throws Exception {
        Path main = directory.resolve("config.yml");
        Path target = directory.resolve("drops.yml");
        Files.writeString(main, """
                drops:
                  straw:
                    # Custom harvest
                    sugar_cane: {}
                    bamboo: true
                """);
        ConfigBootstrap.installDropsForUpgrade(resourcePlugin(new AtomicInteger()), target);
        var legacy = ConfigFileUpdater.readYamlFile(main).getConfigurationSection("drops");
        ConfigBootstrap.copyLegacyDrops(legacy, target);
        var split = ConfigFileUpdater.readYamlFile(target);
        var template = ConfigFileUpdater.readYamlFile(Path.of("src/main/resources/drops.yml"));
        assertEquals(template.getComments("straw"), split.getComments("straw"));
        assertEquals(2, split.getConfigurationSection("straw").getKeys(false).size());
        assertTrue(split.isConfigurationSection("straw.sugar_cane"));
        assertEquals(List.of("Custom harvest"), split.getComments("straw.sugar_cane"));
        assertTrue(split.getBoolean("straw.bamboo"));

        split.set("straw.bamboo", "edited");
        split.createSection("straw.short_grass");
        split.save(target.toFile());
        ConfigBootstrap.copyLegacyDrops(legacy, target);
        var retried = ConfigFileUpdater.readYamlFile(target);
        assertEquals("edited", retried.getString("straw.bamboo"));
        assertTrue(retried.isConfigurationSection("straw.short_grass"));
        assertTrue(retried.isConfigurationSection("straw.sugar_cane"));
        assertFalse(retried.contains("straw.mature_rice"));
        assertEquals(3, retried.getConfigurationSection("straw").getKeys(false).size());
    }

    @Test
    void missingDropsFileDistinguishesAnEmptyOldTableFromNoOldTable(@TempDir Path directory) throws Exception {
        Path main = directory.resolve("config.yml");
        Path target = directory.resolve("drops.yml");
        var plugin = resourcePlugin(new AtomicInteger());
        Files.writeString(main, "straw-drops: {}\n");
        ConfigBootstrap.installDropsForUpgrade(plugin, target);
        assertTrue(ConfigFileUpdater.readYamlFile(target).getConfigurationSection("straw").getKeys(false).isEmpty());
        Files.delete(target);
        Files.writeString(main, "language: zh_cn\n");
        ConfigBootstrap.installDropsForUpgrade(plugin, target);
        assertEquals(Files.readString(Path.of("src/main/resources/drops.yml")), Files.readString(target));
    }

    @Test
    void invalidStandaloneTableIsNotReplacedByLegacyRules(@TempDir Path directory) throws Exception {
        Path target = directory.resolve("drops.yml");
        Files.writeString(target, "straw: disabled\n");
        var legacy = new YamlConfiguration();
        legacy.createSection("straw.sugar_cane");
        assertThrows(InvalidConfigurationException.class, () -> ConfigBootstrap.copyLegacyDrops(legacy, target));
        assertEquals("straw: disabled\n", Files.readString(target));
        assertTrue(legacy.isConfigurationSection("straw.sugar_cane"));
    }

    @Test
    void upgradePreservesOperatorNotesAndSuppliesGuidanceForNewSettings() throws Exception {
        var bundled = ConfigFileUpdater.readYamlFile(Path.of("src/main/resources/config.yml"));
        var existing = new YamlConfiguration();
        existing.loadFromString("""
                recipe-search:
                  # Server choice
                  enabled: true
                recipe-tracking:
                  max-amount: 12
                """);
        var registries = List.of("heat-sources", "container-returns");
        assertTrue(ConfigFileUpdater.copyMissingKeys(bundled, existing, registries) > 0);
        ConfigFileUpdater.tidy(existing);
        var saved = new YamlConfiguration();
        saved.loadFromString(existing.saveToString());
        assertTrue(saved.getBoolean("recipe-search.enabled"));
        assertEquals(List.of("Server choice"), saved.getComments("recipe-search.enabled"));
        assertEquals(12, saved.getInt("recipe-tracking.max-amount"));
        for (String key : List.of("recipe-tracking.display", "food-collection.enabled", "recipe-planner.enabled")) {
            assertFalse(bundled.getComments(key).isEmpty(), key);
            assertEquals(bundled.getComments(key), saved.getComments(key), key);
        }
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, saved, registries));
    }

    @Test
    void hudUpgradeKeepsExplicitCapBackendAndIndependentRotationSettings() throws Exception {
        var bundled = ConfigResources.yaml(resourcePlugin(new AtomicInteger()), "buff-config.yml");
        var existing = new YamlConfiguration();
        existing.loadFromString("""
                display:
                  backend: external
                  hud-max-icons: 6
                  rotation-interval-ticks: 120
                  background:
                    icon-opacity: 0
                    rail: false
                    bossbar-color: YELLOW
                  overflow:
                    show-count: false
                """);
        ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of());
        assertEquals("external", existing.getString("display.backend"));
        assertEquals(6, existing.getInt("display.hud-max-icons"));
        assertEquals(0, existing.getInt("display.background.icon-opacity", -1));
        assertFalse(existing.getBoolean("display.background.rail", true));
        assertEquals("YELLOW", existing.getString("display.background.bossbar-color"));
        assertEquals("#414144", existing.getString("display.background.color"));
        assertEquals(120, existing.getInt("display.rotation-interval-ticks"));
        assertEquals(80, existing.getInt("display.overflow.rotation-interval-ticks"));
        assertEquals(4, existing.getInt("display.overflow.fixed-icons"));
        assertEquals("rotating", existing.getString("display.overflow.mode"));
        assertFalse(existing.getBoolean("display.overflow.show-count", true));
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, existing, List.of()));
    }

    @Test
    void aDeletedRegistryEntryStaysDeletedButAWipedRegistrySectionIsRefilled() throws Exception {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.loadFromString("""
                items:
                  sword:
                    name: Sword
                """);

        // The operator kept the section and deleted the entry: deleting is how an entry is disabled, so the
        // merge must leave it deleted instead of writing the bundled entry back.
        YamlConfiguration pruned = new YamlConfiguration();
        pruned.createSection("items");
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(bundled, pruned, List.of("items")));
        assertFalse(pruned.contains("items.sword", true), "a deleted registry entry must not come back");

        // The operator removed the whole section: there is no opt-out to protect, so it is filled in.
        YamlConfiguration wiped = new YamlConfiguration();
        assertTrue(ConfigFileUpdater.copyMissingKeys(bundled, wiped, List.of("items")) > 0);
        assertTrue(wiped.contains("items.sword.name", true));

        // A sibling section whose name merely shares the prefix is not an entry of the registry section.
        YamlConfiguration sibling = new YamlConfiguration();
        sibling.createSection("items-extra");
        assertTrue(ConfigFileUpdater.copyMissingKeys(bundled, sibling, List.of("items")) > 0,
                "items-extra must not suppress the entries of items");
        assertTrue(sibling.contains("items.sword.name", true));
    }
    @Test
    void cookingPotProgressDisplayDefaultMatchesTheBundledConfig() throws Exception {
        var bundled = ConfigFileUpdater.readYamlFile(Path.of("src/main/resources/config.yml"));
        assertFalse(bundled.getBoolean("cooking-pot.progress-display.enabled", true),
                "the shipped default keeps the floating progress display disabled");

        String settings = Files.readString(Path.of(
                "src/main/java/com/huidu/farmersdelight/config/StationSettings.java"));
        assertTrue(settings.contains(
                        "getConfigBoolean(false, \"cooking-pot.progress-display.enabled\","),
                "missing or migrated configuration must use the same disabled default");
    }
}
