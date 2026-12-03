package com.huidu.farmersdelight.pack;

import com.huidu.farmersdelight.util.Constants;
import org.bukkit.DyeColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks pumpkin slicing, remaining cake slices, sandy-shrub straw and bundled knife predicates. */
class LootParityFillTest {

    private static final Path CFG = Path.of(
            "src/main/resources/craftengine/farmersdelight/configuration");
    private static final Path LOOTS = CFG.resolve("vanilla_loots.yml");
    private static final Path CROPS = CFG.resolve("crops.yml");
    private static final Path FOOD_BLOCKS = CFG.resolve("food_block.yml");

    @Test
    void knifeOnPumpkinReplacesTheDropWithFourSlices() {
        ConfigurationSection rule = source("farmersdelight:pumpkin_slices_from_knife");

        assertEquals("block", rule.getString("type"));
        assertEquals("minecraft:pumpkin", rule.getString("target"));
        assertEquals("items", rule.getString("overwrite"),
                "the replacement only applies when the knife rule matches, so the source must overwrite");
        assertEquals(List.of(Constants.CONDITION_IS_KNIFE, "inverted"), sourceConditionTypes(rule));

        Map<?, ?> silkTouch = firstOf(rule.getMapList("conditions").get(1).get("terms"));
        assertEquals("enchantment", silkTouch.get("type"));
        assertTrue(String.valueOf(silkTouch.get("predicate")).contains("silk_touch"),
                "a silk touch knife keeps the whole pumpkin");

        Map<?, ?> entry = firstPoolEntry(rule, 0);
        assertEquals("farmersdelight:pumpkin_slice", entry.get("item"));
        assertEquals(4, ((Number) entry.get("count")).intValue());
    }

    @Test
    void knifeOnCakeDropsOneSlicePerRemainingBite() {
        ConfigurationSection rule = source("farmersdelight:cake_slices_from_knife");

        assertEquals("minecraft:cake", rule.getString("target"));
        assertEquals("items", rule.getString("overwrite"));
        assertEquals(List.of(Constants.CONDITION_IS_KNIFE), sourceConditionTypes(rule));

        List<Map<?, ?>> children = list(firstPoolEntry(rule, 0).get("children"));
        assertEquals(7, children.size(), "a cake has bites 0..6");
        for (int bites = 0; bites <= 6; bites++) {
            Map<?, ?> child = children.get(bites);
            assertEquals("farmersdelight:cake_slice", child.get("item"));
            assertEquals(List.of(Map.of("type", "set_count", "count", 7 - bites)), child.get("functions"),
                    "seven slices for an untouched cake, one for the last bite");
            Map<?, ?> property = firstOf(child.get("conditions"));
            assertEquals("match_block_property", property.get("type"));
            assertEquals(String.valueOf(bites), map(property.get("properties")).get("bites"));
        }
    }

    @Test
    void everyKnifeRuleUsesTheKnifeSetInsteadOfAnIdRegex() throws Exception {
        for (Path file : List.of(LOOTS, CROPS, FOOD_BLOCKS)) {
            assertFalse(Files.readString(file).contains(".*_knife"),
                    file + " must identify knives through " + Constants.CONDITION_IS_KNIFE
                            + ", which also sees knives outside the farmersdelight namespace");
        }
        for (String id : List.of("straw_from_short_grass", "straw_from_tall_grass",
                "straw_from_mature_wheat")) {
            assertTrue(conditionTypes(source("farmersdelight:" + id), 0).contains(Constants.CONDITION_IS_KNIFE),
                    id + " must test the knife set");
        }
    }

    @Test
    void knifeOnEveryCandleCakeAddsSevenSlicesAndKeepsTheVanillaCandle() {
        ConfigurationSection rule = source(CFG.resolve("candle_cake_loots.yml"),
                "farmersdelight:candle_cake_slices_from_knife");
        var targets = new LinkedHashSet<String>();
        targets.add("minecraft:candle_cake");
        for (DyeColor color : DyeColor.values()) {
            targets.add("minecraft:" + color.name().toLowerCase(Locale.ROOT) + "_candle_cake");
        }

        assertEquals("block", rule.getString("type"));
        assertEquals(targets.size(), rule.getStringList("targets").size());
        assertEquals(targets, new LinkedHashSet<>(rule.getStringList("targets")));
        assertEquals("none", rule.getString("overwrite", "none"));
        assertEquals(1, pools(rule).size());
        assertEquals(1, pools(rule).get(0).get("rolls"));
        assertEquals(List.of(Constants.CONDITION_IS_KNIFE), conditionTypes(rule, 0));
        assertEquals(List.of(Map.of("type", "item", "item", "farmersdelight:cake_slice",
                        "functions", List.of(Map.of("type", "set_count", "count", 7)))),
                list(pools(rule).get(0).get("entries")));
    }

    private static ConfigurationSection source(String id) {
        return source(LOOTS, id);
    }

    private static ConfigurationSection source(Path file, String id) {
        assertTrue(Files.exists(file), file.toString());
        ConfigurationSection section = YamlConfiguration.loadConfiguration(file.toFile())
                .getConfigurationSection("vanilla_loots." + id);
        assertNotNull(section, id);
        return section;
    }

    private static List<Map<?, ?>> pools(ConfigurationSection section) {
        return section.getMapList("loot.pools");
    }

    private static Map<?, ?> firstPoolEntry(ConfigurationSection section, int pool) {
        return list(pools(section).get(pool).get("entries")).get(0);
    }

    /**
     * The condition types a loot source carries at the source level. A rule that replaces the vanilla drop
     * has to put its condition here: CraftEngine reads the overwrite flag from a source only after that
     * source matched, so a pool-level condition would let the replacement fire for every break.
     */
    private static List<String> sourceConditionTypes(ConfigurationSection section) {
        List<String> types = new ArrayList<>();
        for (Map<?, ?> condition : section.getMapList("conditions")) {
            types.add(String.valueOf(condition.get("type")));
        }
        return List.copyOf(new LinkedHashSet<>(types));
    }

    /** The condition types of one pool, where an additive rule such as the straw bonus keeps its own. */
    private static List<String> conditionTypes(ConfigurationSection section, int pool) {
        List<String> types = new ArrayList<>();
        for (Map<?, ?> condition : list(pools(section).get(pool).get("conditions"))) {
            types.add(String.valueOf(condition.get("type")));
        }
        return List.copyOf(new LinkedHashSet<>(types));
    }

    private static Map<?, ?> firstOf(Object terms) {
        return list(terms).get(0);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<?, ?>> list(Object node) {
        return node == null ? List.of() : (List<Map<?, ?>>) node;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> map(Object node) {
        return node == null ? Map.of() : (Map<?, ?>) node;
    }
}
