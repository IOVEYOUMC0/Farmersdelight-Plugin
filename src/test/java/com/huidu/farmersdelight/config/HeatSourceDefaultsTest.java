package com.huidu.farmersdelight.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks the configured heat sources and lit-state requirements without a running server. */
class HeatSourceDefaultsTest {

    private static final String ENTRIES = "heat-sources.entries";
    private static final List<Map<String, ?>> ORIGINAL_ENTRIES = List.of(
            Map.of("vanilla-block", "minecraft:campfire", "states", Map.of("lit", "false"), "heat-source", false),
            Map.of("vanilla-block", "minecraft:soul_campfire", "states", Map.of("lit", "false"), "heat-source", false),
            Map.of("vanilla-block-tag", "minecraft:campfires"),
            Map.of("vanilla-block", "minecraft:magma_block"),
            Map.of("vanilla-block", "minecraft:lava_cauldron"),
            Map.of("vanilla-block", "minecraft:lava"),
            Map.of("vanilla-block", "minecraft:fire"),
            Map.of("vanilla-block", "minecraft:soul_fire"),
            Map.of("custom-block", "farmersdelight:stove", "states", Map.of("fire", "true")),
            Map.of("custom-block-tag", "farmersdelight:heat_sources"),
            Map.of("vanilla-block", "minecraft:hopper", "conductor", true));

    @Test
    void upgradesOnlyTheFormerBundledHopperAndOnlyOnce() throws Exception {
        YamlConfiguration bundled = bundledConfig();
        YamlConfiguration existing = new YamlConfiguration();
        existing.set(ENTRIES, ORIGINAL_ENTRIES);
        existing.set("heat-sources.conductor-tags", List.of("addon:conductors"));
        existing.setDefaults(bundled);
        String resource = bundled.saveToString();

        assertEquals(1, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
        YamlConfiguration reloaded = new YamlConfiguration();
        reloaded.loadFromString(existing.saveToString());
        assertEquals(bundled.get(ENTRIES), reloaded.get(ENTRIES));
        assertEquals(Map.of("vanilla-block", "minecraft:hopper", "conductor", true, "heat-source", false),
                reloaded.getMapList(ENTRIES).getLast());
        assertEquals(List.of("addon:conductors"), reloaded.getStringList("heat-sources.conductor-tags"));
        assertEquals(0, ConfigBootstrap.migrateDefaultHopper(reloaded, bundled));
        assertEquals(resource, bundled.saveToString());
    }

    @Test
    void hopperUpgradeRespectsExplicitLegacyHeatButNeverInheritsItFromDefaults() throws Exception {
        YamlConfiguration bundled = bundledConfig();
        String legacy = "heat-sources.vanilla-blocks";
        for (String id : List.of("minecraft:hopper", "hopper", " HOPPER ")) {
            YamlConfiguration existing = new YamlConfiguration();
            existing.set(ENTRIES, ORIGINAL_ENTRIES);
            existing.set(legacy, List.of("minecraft:stone", id));
            existing.setDefaults(bundled);
            String before = existing.saveToString();
            assertEquals(0, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
            assertEquals(before, existing.saveToString());
        }
        bundled.set(legacy, List.of("minecraft:hopper"));
        YamlConfiguration existing = new YamlConfiguration();
        existing.set(ENTRIES, ORIGINAL_ENTRIES);
        existing.setDefaults(bundled);
        assertFalse(existing.contains(legacy, true));
        assertEquals(1, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
        assertFalse(existing.contains(legacy, true));
    }

    @Test
    void hopperUpgradePreservesExplicitSettingsChangedOrderAndDeletions() throws Exception {
        YamlConfiguration bundled = bundledConfig();
        YamlConfiguration existing = new YamlConfiguration();
        existing.createSection("heat-sources");
        existing.setDefaults(bundled);
        assertEquals(0, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
        assertFalse(existing.contains(ENTRIES, true));
        var explicit = new ArrayList<>(ORIGINAL_ENTRIES);
        explicit.set(explicit.size() - 1, Map.of("vanilla-block", "minecraft:hopper",
                "conductor", true, "heat-source", true));
        var reordered = new ArrayList<>(ORIGINAL_ENTRIES);
        Collections.swap(reordered, 0, 1);
        var extended = new ArrayList<>(ORIGINAL_ENTRIES);
        extended.add(Map.of("custom-block", "addon:heater"));
        var pruned = ORIGINAL_ENTRIES.subList(0, ORIGINAL_ENTRIES.size() - 1);
        for (List<?> entries : List.of(explicit, reordered, extended, pruned, List.of())) {
            existing.set(ENTRIES, entries);
            assertEquals(0, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
            assertSame(entries, existing.get(ENTRIES));
        }
        existing.set(ENTRIES, ORIGINAL_ENTRIES);
        existing.set("config-version", bundled.getInt("config-version") + 1);
        assertEquals(0, ConfigBootstrap.migrateDefaultHopper(existing, bundled));
        assertSame(ORIGINAL_ENTRIES, existing.get(ENTRIES));
    }

    private static YamlConfiguration bundledConfig() throws Exception {
        YamlConfiguration bundled = new YamlConfiguration();
        bundled.load(Path.of("src/main/resources/config.yml").toFile());
        return bundled;
    }

    @Test
    void theDefaultsCoverEveryHeatSourceTheUpstreamModAccepts() throws IOException {
        String source = read("HeatSourceConfig.java");
        int defaults = source.indexOf("public void loadDefaults()");
        assertTrue(defaults > 0, "the defaults block has to exist");
        String block = source.substring(defaults, source.indexOf("\n    }", defaults));

        for (String entry : new String[]{"minecraft:magma_block", "minecraft:lava", "minecraft:fire",
                "minecraft:soul_fire", "minecraft:campfires", "farmersdelight:stove[fire:true]"}) {
            assertTrue(block.contains(entry), "the defaults have to keep " + entry + ": " + block);
        }
    }

    @Test
    void aCampfireOnlyCountsWhileItIsLit() throws IOException {
        String source = read("HeatSourceConfig.java");
        assertTrue(source.contains("vanillaLitBlocks.add(Material.CAMPFIRE)"),
                "a campfire has to be matched through the lit-state table");
        assertTrue(source.contains("vanillaLitBlocks.add(Material.SOUL_CAMPFIRE)"));
        assertTrue(source.contains("instanceof Lightable") && source.contains("lightable.isLit()"),
                "and the lookup has to consult the block's lit state, or an unlit campfire would cook");
    }

    @Test
    void vanillaHeatAndConductorListsRejectItemMaterials() throws IOException {
        String source = read("HeatSourceConfig.java");
        assertTrue(source.contains("material == null || !material.isBlock()"),
                "item-only materials must not be accepted as heat sources or conductors");
    }

    private static String read(String relative) throws IOException {
        Path found = locate(relative);
        if (found == null) {
            throw new AssertionError("source has to be reachable from the test working directory: " + relative);
        }
        return Files.readString(found);
    }

    private static Path locate(String relative) {
        String[] prefixes = {"FarmersDelight/src/main/java/com/huidu/farmersdelight/config/",
                "src/main/java/com/huidu/farmersdelight/config/"};
        Path cursor = Path.of("").toAbsolutePath();
        for (int depth = 0; depth < 4 && cursor != null; depth++) {
            for (String prefix : prefixes) {
                Path candidate = cursor.resolve(prefix + relative);
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
            cursor = cursor.getParent();
        }
        return null;
    }
}
