package com.huidu.farmersdelight.block.behavior;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ConfiguredBlockSetSourceTest {

    @Test
    void blockListsRejectItemsAndValidateCustomIds() throws IOException {
        String source = Files.readString(locate());
        assertTrue(source.contains("!material.isBlock()"),
                "block compatibility lists must reject item-only materials");
        assertTrue(source.contains("Key.of(normalized)"),
                "custom compatibility blocks must be validated as namespaced keys");
    }

    @Test
    void customStateExpressionsAreRetainedAsCompatibilityRules() {
        ConfiguredBlockSet set = ConfiguredBlockSet.parse(List.of("other:heater[fire:true]"));

        assertFalse(set.isEmpty());
        assertTrue(set.memberIds().contains("other:heater[fire=true]"));
    }

    @Test
    void displayItemsUseOneBaseIdPerBlockWithoutLosingTheMatchingRules() {
        ConfiguredBlockSet set = ConfiguredBlockSet.parse(List.of(
                "other:heater", "other:heater[fire:true]", "other:blocks/stove[fire=true]",
                "other:blocks/stove[fire=false]", "pack:blocks/stove[fire=true]"));

        assertEquals(List.of("other:heater", "other:blocks/stove", "pack:blocks/stove"), List.copyOf(set.itemIds()));
        assertEquals(List.of("other:heater", "other:heater[fire=true]", "other:blocks/stove[fire=true]",
                "other:blocks/stove[fire=false]", "pack:blocks/stove[fire=true]"), set.memberIds());
    }

    @Test
    void vanillaDisplayUsesTheMaterialWithoutSerializingBlockStates() throws Exception {
        BlockData state = (BlockData) Proxy.newProxyInstance(BlockData.class.getClassLoader(),
                new Class<?>[]{BlockData.class}, (proxy, method, args) -> {
                    assertEquals("getMaterial", method.getName());
                    return Material.CAMPFIRE;
                });
        var constructor = ConfiguredBlockSet.class.getDeclaredConstructor(
                Set.class, List.class, Set.class, Set.class, Set.class, Set.class);
        constructor.setAccessible(true);
        var set = constructor.newInstance(Set.of(Material.STONE), List.of(state, state),
                Set.of(), Set.of(), Set.of(), Set.of());
        assertEquals(List.of("minecraft:stone", "minecraft:campfire"), List.copyOf(set.itemIds()));
    }

    @Test
    void malformedCustomIdsDoNotCreateNeverMatchingRules() {
        assertTrue(ConfiguredBlockSet.parse(List.of("other:bad id")).isEmpty());
    }

    private static Path locate() {
        Path direct = Path.of("src/main/java/com/huidu/farmersdelight/block/behavior/ConfiguredBlockSet.java");
        if (Files.isRegularFile(direct)) return direct;
        Path nested = Path.of("FarmersDelight").resolve(direct);
        if (Files.isRegularFile(nested)) return nested;
        throw new AssertionError("ConfiguredBlockSet.java is not reachable");
    }
}
