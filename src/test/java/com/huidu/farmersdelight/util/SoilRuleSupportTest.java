package com.huidu.farmersdelight.util;

import com.huidu.farmersdelight.block.behavior.ConfiguredBlockSet;
import com.huidu.farmersdelight.config.HeatSourceConfig;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SoilRuleSupportTest {

    @Test
    void keepsNamespacedCustomBlocksOutOfTheVanillaMaterialFallback() {
        SoilRuleSupport.SoilRules rules = SoilRuleSupport.parseSoilRules(
                Map.of("bottom-blocks", List.of("other:stone")));

        assertTrue(rules.customBlockIds().contains("other:stone"));
        assertFalse(rules.materials().contains(Material.STONE));
    }

    @Test
    void canonicalizesCustomStateExpressionsAndRejectsMalformedIds() {
        SoilRuleSupport.SoilRules rules = SoilRuleSupport.parseSoilRules(
                Map.of("bottom-blocks", List.of("other:heater[z:ONE,Fire:TRUE]", "other:bad id")));

        assertTrue(rules.customStateStrings().contains("other:heater[fire=true,z=one]"));
        assertFalse(rules.customBlockIds().contains("other:bad id"));
    }

    @Test
    void harvestToolTagsPreferNestedValuesAndPreserveBothLegacySpellings() {
        String key = "harvest-tool.tags";
        var args = new java.util.HashMap<String, Object>();
        args.put(key, List.of("other:literal"));
        assertEquals("other:literal", SoilRuleSupport.parseKeys(args, key).iterator().next().toString());
        args.put("harvest-tool-tags", List.of("#other:flat"));
        assertEquals("other:flat", SoilRuleSupport.parseKeys(args, key).iterator().next().toString());
        args.put("harvest-tool", Map.of("tags", List.of("other:nested")));
        assertEquals("other:nested", SoilRuleSupport.parseKeys(args, key).iterator().next().toString());
        args.put("harvest-tool", Map.of("tags", List.of()));
        assertTrue(SoilRuleSupport.parseKeys(args, key).isEmpty());
    }

    @Test
    void invalidTagsAreIgnoredInsteadOfAbortingTheBehaviorLoad() {
        SoilRuleSupport.SoilRules rules = SoilRuleSupport.parseSoilRules(
                Map.of("bottom-block-tags", List.of("#bad tag", "minecraft:dirt")));

        assertTrue(rules.tags().stream().anyMatch(tag -> tag.toString().equals("minecraft:dirt")));
        assertTrue(rules.tags().stream().noneMatch(tag -> tag.toString().contains("bad tag")));
    }

    @Test
    void aMalformedStateCannotTurnIntoAnUnconditionalIdMatch() {
        List<String> expressions = List.of("other:heater[,]", "other:heater[lit=true,]",
                "other:heater[lit=true,LIT=false]", "other:path/heater[lit=true]");
        var soil = SoilRuleSupport.parseSoilRules(Map.of("bottom-blocks", expressions));
        assertTrue(soil.customBlockIds().isEmpty());
        assertEquals(Set.of("other:path/heater[lit=true]"), soil.customStateStrings());
        assertEquals(List.of("other:path/heater[lit=true]"), ConfiguredBlockSet.parse(expressions).memberIds());
        var direct = new SoilRuleSupport.SoilRules(Set.of(), Set.of(), Set.of(), List.of(), Set.copyOf(expressions));
        assertEquals(soil.customStateStrings(), direct.customStateStrings());
    }

    @Test
    void invalidOnlySoilListsNeverReenableCropDefaults() {
        for (String key : List.of("bottom-blocks", "bottom-block-tags")) {
            var rules = SoilRuleSupport.parseSoilRules(Map.of(key, List.of("other:bad id")));
            assertTrue(rules.isConfigured(), key);
            assertTrue(rules.tags().isEmpty());
            assertTrue(rules.customBlockIds().isEmpty());
            assertFalse(SoilRuleSupport.matches(block(true, null), rules));
        }
        assertFalse(SoilRuleSupport.parseSoilRules(null).isConfigured());
        assertFalse(SoilRuleSupport.parseSoilRules(Map.of()).isConfigured());
        assertFalse(SoilRuleSupport.parseSoilRules(Map.of("bottom-blocks", List.of(),
                "bottom-block-tags", List.of())).isConfigured());
    }

    @Test
    void mushroomGrowthAliasesPreserveInvalidAndEmptyListSemantics() {
        var invalid = SoilRuleSupport.parseGrowSoilRules(
                Map.of("grow-on", Map.of("blocks", List.of("other:heater[lit=true,]"))));
        assertTrue(invalid.isConfigured());
        assertTrue(invalid.customStateStrings().isEmpty());
        assertFalse(SoilRuleSupport.matches(block(true, null), invalid));
        var empty = SoilRuleSupport.parseGrowSoilRules(Map.of("grow-on", Map.of("blocks", List.of()),
                "bottom-block-tags", List.of("other:legacy")));
        assertFalse(empty.isConfigured());
        var mixed = SoilRuleSupport.parseGrowSoilRules(
                Map.of("grow-on", Map.of("blocks", List.of("other:bad id", "other:dirt"))));
        assertTrue(mixed.isConfigured());
        assertEquals(Set.of("other:dirt"), mixed.customBlockIds());
    }

    @Test
    void mushroomPlacementIsIndependentOfLegacyAndGroupedGrowthRules() {
        Map<String, Object> legacy = Map.of("bottom-blocks", List.of("other:legacy"));
        assertEquals(Set.of("other:legacy"), SoilRuleSupport.parseGrowSoilRules(legacy).customBlockIds());
        assertFalse(SoilRuleSupport.parsePlacementSoilRules(legacy).isConfigured());

        Map<String, Object> grouped = Map.of("grow-on-blocks", List.of("other:grow"),
                "place-on", Map.of("blocks", List.of("other:place")),
                "place-on-blocks", List.of("other:flat"),
                "bottom-block-tags", List.of("other:legacy"));
        var growth = SoilRuleSupport.parseGrowSoilRules(grouped);
        assertEquals(Set.of("other:grow"), growth.customBlockIds());
        assertTrue(growth.tags().isEmpty());
        assertEquals(Set.of("other:place"), SoilRuleSupport.parsePlacementSoilRules(grouped).customBlockIds());
        var invalid = SoilRuleSupport.parsePlacementSoilRules(Map.of("place-on-block-tags", List.of("#bad tag")));
        assertTrue(invalid.isConfigured());
        assertFalse(SoilRuleSupport.matches(block(true, null), invalid));
    }

    @Test
    void unloadedChunkStopsEveryProbeBeforeReadingBlockData() {
        Block unloaded = block(false, null);
        var soil = new SoilRuleSupport.SoilRules(Set.of(Material.STONE), Set.of(), Set.of(), List.of(), Set.of());
        assertFalse(SoilRuleSupport.matches(unloaded, soil));
        assertFalse(ConfiguredBlockSet.parse(List.of("other:heater")).contains(unloaded));
        HeatSourceConfig heat = new HeatSourceConfig();
        assertFalse(heat.isHeatSource(unloaded));
        assertFalse(heat.isConductor(unloaded));
    }

    @Test
    void onlyExplicitVanillaStatesAreMatchedAndMaterialOnlyRulesSkipBlockData() {
        BlockData parsed = (BlockData) Proxy.newProxyInstance(BlockData.class.getClassLoader(),
                new Class<?>[]{BlockData.class}, (proxy, method, args) -> {
                    throw new AssertionError("The parsed rule must be the argument to matches");
                });
        BlockData actual = (BlockData) Proxy.newProxyInstance(BlockData.class.getClassLoader(),
                new Class<?>[]{BlockData.class}, (proxy, method, args) -> {
                    assertEquals("matches", method.getName());
                    return args[0] == parsed;
                });
        var partial = new SoilRuleSupport.SoilRules(Set.of(), Set.of(), Set.of(), List.of(parsed), Set.of());
        assertTrue(SoilRuleSupport.matches(block(true, actual), partial));
        var dirtOnly = new SoilRuleSupport.SoilRules(Set.of(Material.DIRT), Set.of(), Set.of(), List.of(), Set.of());
        assertFalse(SoilRuleSupport.matches(block(true, null), dirtOnly));
    }

    private static Block block(boolean loaded, BlockData data) {
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    assertEquals("isChunkLoaded", method.getName());
                    assertEquals(-2, args[0]);
                    assertEquals(3, args[1]);
                    return loaded;
                });
        return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorld" -> world;
                    case "getX" -> -17;
                    case "getZ" -> 48;
                    case "getType" -> {
                        assertTrue(loaded);
                        yield Material.STONE;
                    }
                    case "getBlockData" -> {
                        assertTrue(loaded && data != null);
                        yield data;
                    }
                    default -> throw new AssertionError(method.getName());
                });
    }
}
