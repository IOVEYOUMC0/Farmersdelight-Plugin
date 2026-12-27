package com.huidu.farmersdelight.config;

import com.huidu.farmersdelight.util.BlockStateMatcherSupport.CustomState;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.property.StringProperty;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeatSourceConfigTest {

    @Test
    void acceptsStandardNamespacedBlockCharacters() throws Exception {
        assertNotNull(parseBlockState("my-pack:blocks/heat.source-1[fire:true,powered=false]"));
    }

    @Test
    void rejectsUppercaseBlockIds() throws Exception {
        assertNull(parseBlockState("MyPack:blocks/heater"));
    }

    @Test
    void preservesExactCraftEnginePropertyNamesAndValues() throws Exception {
        var mode = StringProperty.create("Mode", List.of("HOT", "hot"), "hot");
        var upper = (CustomState) parseBlockState("mypack:heater[ Mode : HOT ,lit=TrUe]");
        var lower = (CustomState) parseBlockState("mypack:heater[Mode=hot]");
        assertEquals(Map.of("Mode", "HOT", "lit", "TrUe"), upper.properties());
        assertEquals("HOT", mode.valueByName(upper.properties().get(mode.name())));
        assertEquals("hot", mode.valueByName(lower.properties().get(mode.name())));
    }

    @Test
    void rejectsMalformedOrDuplicateCustomStateProperties() throws Exception {
        assertNull(parseBlockState("mypack:heater[lit]"));
        assertNull(parseBlockState("mypack:heater[lit:true,lit:false]"));
        assertNull(parseBlockState("mypack:heater[lit=true,]"));
        assertNull(parseBlockState("mypack:heater[,]"));
        assertNull(parseBlockState("mypack:heater[lit=true][lit=false]"));
        assertNull(parseBlockState("mypack:heater[]"));
        assertNull(parseBlockState("mypack:heater[  ]"));
    }

    @Test
    void malformedStateConditionsCannotBecomeUnconditionalHeatRules() {
        int[] reads = {0};
        HeatSourceConfig config = countingConfig(reads);
        YamlConfiguration yaml = new YamlConfiguration();
        for (Object malformed : List.of("lit=true", List.of("lit"), Collections.singletonMap("lit", null),
                Map.of("lit", " "), Map.of(" ", true), Map.of("lit", true, " lit ", false),
                Map.of("lit", true, "age", List.of(1)))) {
            yaml.set("entries", List.of(Map.of("custom-block", "pack:heater", "states", malformed),
                    Map.of("custom-block-tag", "pack:heaters", "states", malformed)));
            config.loadFromConfig(yaml);
        }
        assertFalse(config.heatsStation(stone(), true));
        assertEquals(0, reads[0], "invalid rules must be rejected before any CE read");

        for (var valid : List.of(Map.of(), Map.of("lit", true, "age", 1))) {
            HeatSourceConfig validConfig = countingConfig(reads);
            yaml.set("entries", List.of(Map.of("custom-block", "pack:heater", "states", valid)));
            validConfig.loadFromConfig(yaml);
            assertFalse(validConfig.heatsStation(stone(), true));
        }
        assertEquals(2, reads[0]);
    }

    // The shipped config makes a campfire hot only while lit (a negative "lit: false" entry followed by the
    // vanilla campfires tag), and every caller -- pot, placed skillet, tray, stove and the portable (handheld)
    // skillet -- asks that one question, so an extinguished campfire is cold everywhere.
    @Test
    void campfireIsHotOnlyWhileLit() {
        HeatSourceConfig config = new HeatSourceConfig();
        config.addVanillaTag("minecraft:campfires");

        assertTrue(config.isHeatSource(campfire(true)));
        assertFalse(config.isHeatSource(campfire(false)));
        assertFalse(config.isHeatSource(stone()));
    }

    // The shape the shipped config uses for the campfire: the negative state entry comes first, so it carves the
    // unlit state out of the broader tag entry below it.
    @Test
    void negativeStateEntryCarvesTheUnlitStateOutOfTheBroaderEntry() {
        HeatSourceConfig config = new HeatSourceConfig();
        addEntry(config, Material.CAMPFIRE, Map.of("lit", "false"), false);
        addEntry(config, Material.CAMPFIRE, Map.of(), true);

        assertTrue(config.isHeatSource(campfire(true)));
        assertFalse(config.isHeatSource(campfire(false)));
        assertFalse(config.isHeatSource(stone()));
    }

    // A rule that only ever says "matches, but is not a heat source" keeps the block cold.
    @Test
    void negativeOnlyRuleStaysCold() {
        HeatSourceConfig config = new HeatSourceConfig();
        addEntry(config, Material.CAMPFIRE, Map.of(), false);

        assertFalse(config.isHeatSource(campfire(true)));
        assertFalse(config.isHeatSource(campfire(false)));
    }

    @Test
    void orderedHopperRuleOnlyOverridesLegacyHeatWhenPresentInTheFile() {
        var defaults = new YamlConfiguration();
        var rule = List.of(Map.of("vanilla-block", "minecraft:hopper", "heat-source", false, "conductor", true));
        defaults.set("heat-sources.entries", rule);
        var existing = new YamlConfiguration();
        existing.set("heat-sources.vanilla-blocks", List.of("minecraft:hopper"));
        existing.setDefaults(defaults);
        var section = existing.getConfigurationSection("heat-sources");
        assertNotNull(section);
        assertEquals(rule, section.get("entries"));
        assertFalse(section.contains("entries", true));

        Block hopper = block(Material.HOPPER, null, stone(), 1);
        HeatSourceConfig legacy = hopperConfig();
        legacy.loadFromConfig(section);
        assertTrue(legacy.isHeatSource(hopper));
        assertTrue(legacy.isConductor(hopper));
        assertTrue(legacy.heatsStation(hopper, false));
        assertFalse(section.contains("entries", true));

        section.set("entries", rule);
        HeatSourceConfig explicit = hopperConfig();
        explicit.loadFromConfig(section);
        assertFalse(explicit.isHeatSource(hopper));
        assertTrue(explicit.isConductor(hopper));
        assertFalse(explicit.heatsStation(hopper, true));
        assertFalse(explicit.heatsStation(hopper, false));
    }

    private static HeatSourceConfig hopperConfig() {
        HeatSourceConfig config = new HeatSourceConfig() {
            @Override
            Material resolveVanillaBlock(String id) {
                assertEquals("minecraft:hopper", id);
                return Material.HOPPER;
            }
        };
        config.addVanillaConductor("minecraft:hopper");
        return config;
    }

    @Test
    void orderedAndLegacyRulesShareOneReadEvenWhenTheBlockIsVanilla() {
        int[] reads = {0};
        HeatSourceConfig config = countingConfig(reads);
        Block stone = stone();
        assertFalse(config.isHeatSource(stone));
        assertFalse(config.isConductor(stone));
        assertEquals(0, reads[0]);

        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("conductor-tags", List.of("legacy:conductors"));
        config.loadFromConfig(legacy);
        assertFalse(config.isHeatSource(stone, null));
        assertEquals(0, reads[0]);
        assertFalse(config.isConductor(stone, null));
        assertEquals(1, reads[0], "a standalone conductor tag still needs a lookup");

        addEntry(config, Material.CAMPFIRE, Map.of(), false);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("entries", List.of(Map.of("custom-block", "pack:heater"),
                Map.of("custom-block-tag", "pack:heaters")));
        yaml.set("custom-blocks", List.of("legacy:heater"));
        config.loadFromConfig(yaml);
        assertFalse(config.isHeatSource(campfire(true)));
        assertEquals(1, reads[0], "an earlier vanilla exclusion must short-circuit the CE rules");
        assertFalse(config.isHeatSource(stone));
        assertEquals(2, reads[0]);
        assertFalse(config.isConductor(stone));
        assertEquals(3, reads[0], "each query reads once without caching across calls");
        assertFalse(config.heatsStation(stone, true));
        assertEquals(4, reads[0], "heat and conductor decisions share a single vanilla miss");
        assertFalse(config.heatsStation(stone, false));
        assertEquals(5, reads[0]);
    }

    @Test
    void stationHeatChecksOneConductorOnlyAndKeepsOrderedDecisions() {
        int[] reads = {0};
        HeatSourceConfig config = countingConfig(reads);
        addEntry(config, Material.CAMPFIRE, Map.of("lit", "false"), false);
        addEntry(config, Material.CAMPFIRE, Map.of(), true, true);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("entries", List.of(Map.of("custom-block", "pack:heater")));
        config.loadFromConfig(yaml);
        addEntry(config, Material.HOPPER, Map.of(), false, true);
        addEntry(config, Material.HOPPER, Map.of(), true);

        assertFalse(config.heatsStation(null, true));
        assertFalse(config.heatsStation(campfire(false), true));
        assertTrue(config.heatsStation(campfire(true), true), "direct heat wins over a simultaneous conductor");
        assertTrue(config.isConductor(campfire(true)), "the standalone query still sees both roles");
        assertEquals(0, reads[0], "earlier vanilla entries resolve both roles without querying CE");

        Block hopper = block(Material.HOPPER, null, campfire(true), 1);
        assertTrue(config.heatsStation(hopper, true));
        assertEquals(1, reads[0]);
        assertFalse(config.heatsStation(hopper, false), "the first matching rule still excludes direct heat");
        assertEquals(2, reads[0]);
        assertFalse(config.heatsStation(block(Material.HOPPER, null, campfire(false), 1), true));
        assertEquals(3, reads[0]);
        assertFalse(config.heatsStation(block(Material.HOPPER, null, hopper, 2), true));
        assertEquals(5, reads[0], "two levels inspected exactly once each");
        assertFalse(config.heatsStation(block(Material.HOPPER, null, null, -64), true));
        assertEquals(6, reads[0], "the conductor at the build limit must not query a lower block");
    }

    private static HeatSourceConfig countingConfig(int[] reads) {
        return new HeatSourceConfig() {
            @Override
            ImmutableBlockState readCustomState(Block block) {
                reads[0]++;
                return null;
            }
        };
    }

    private static void addEntry(HeatSourceConfig config, Material material, Map<String, String> states,
                                 boolean heatSource) {
        addEntry(config, material, states, heatSource, false);
    }

    // The entry types are private implementation details, so the test builds them reflectively instead of
    // widening their visibility. A rename or signature change surfaces here as a clear failure.
    @SuppressWarnings("unchecked")
    private static void addEntry(HeatSourceConfig config, Material material, Map<String, String> states,
                                 boolean heatSource, boolean conductor) {
        try {
            Class<?> matcherType = Class.forName(
                    "com.huidu.farmersdelight.config.HeatSourceConfig$VanillaBlockMatcher");
            Constructor<?> matcherConstructor = matcherType.getDeclaredConstructor(Material.class, Map.class);
            matcherConstructor.setAccessible(true);
            Object matcher = matcherConstructor.newInstance(material, states);

            Class<?> entryMatcherType = Class.forName(
                    "com.huidu.farmersdelight.config.HeatSourceConfig$EntryMatcher");
            Class<?> entryType = Class.forName("com.huidu.farmersdelight.config.HeatSourceConfig$HeatEntry");
            Constructor<?> entryConstructor = entryType.getDeclaredConstructor(
                    entryMatcherType, boolean.class, boolean.class);
            entryConstructor.setAccessible(true);
            Object entry = entryConstructor.newInstance(matcher, heatSource, conductor);

            Field entries = HeatSourceConfig.class.getDeclaredField("entries");
            entries.setAccessible(true);
            ((List<Object>) entries.get(config)).add(entry);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("heat-source entry types changed; update this test", e);
        }
    }

    private static Block campfire(boolean lit) {
        return block(Material.CAMPFIRE, lightable(lit));
    }

    private static Block stone() {
        return block(Material.STONE, null);
    }

    private static Lightable lightable(boolean lit) {
        boolean[] value = {lit};
        return (Lightable) Proxy.newProxyInstance(
                Lightable.class.getClassLoader(),
                new Class<?>[]{Lightable.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isLit" -> value[0];
                    case "setLit" -> {
                        value[0] = (Boolean) args[0];
                        yield null;
                    }
                    case "getAsString" -> "[lit=" + value[0] + "]";
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static Block block(Material type, BlockData data) {
        return block(type, data, null, 0);
    }

    private static Block block(Material type, BlockData data, Block below, int y) {
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isChunkLoaded" -> true;
                    case "getMinHeight" -> -64;
                    default -> defaultValue(method.getReturnType());
                });
        return (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[]{Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorld" -> world;
                    case "getType" -> type;
                    case "getBlockData" -> data;
                    case "getY" -> y;
                    case "getRelative" -> {
                        assertEquals(0, args[0]);
                        assertEquals(-1, args[1]);
                        assertEquals(0, args[2]);
                        assertNotNull(below, "unexpected access beneath the support");
                        yield below;
                    }
                    default -> defaultValue(method.getReturnType());
                }
        );
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        return null;
    }

    private static Object parseBlockState(String value) throws Exception {
        Method method = HeatSourceConfig.class.getDeclaredMethod("parseBlockState", String.class);
        method.setAccessible(true);
        return method.invoke(new HeatSourceConfig(), value);
    }
}
