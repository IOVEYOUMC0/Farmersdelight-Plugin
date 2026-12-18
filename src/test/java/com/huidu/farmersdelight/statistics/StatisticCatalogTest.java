package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.api.statistics.StatisticInfo;
import com.huidu.farmersdelight.api.statistics.StatisticInfo.Category;
import com.huidu.farmersdelight.api.statistics.StatisticInfo.DetailKind;
import com.huidu.farmersdelight.api.statistics.StatisticInfo.Unit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics.registerGlobals;
import static org.junit.jupiter.api.Assertions.*;

class StatisticCatalogTest {
    private static final String ITEMS = "brewinandchewin:fermented";
    private static final String FLUID = "brewinandchewin:fermented_mb";
    private final FarmersDelightStatistics api = FarmersDelightStatistics.get();
    private final Plugin owner = plugin("BrewinAndChewin");

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> true;
                    default -> throw new AssertionError(method.getName());
                });
    }

    @AfterEach
    void cleanup() { api.unregisterAll(null); }

    @Test
    void optionalMetricsAreVisibleOnlyWhileRegisteredAndNamesResolveInBothLocales() throws Exception {
        var before = api.catalog();
        assertEquals(10, before.size());
        assertFalse(before.containsKey(ITEMS));
        assertTrue(api.info(null).isEmpty());
        assertFalse(before.get("farmersdelight:cooking_pot").supportsPlayers());
        assertTrue(before.get("farmersdelight:cooking_pot_taken").supportsPlayers());
        assertEquals(Unit.MILLI_XP, before.get("farmersdelight:cooking_xp_milli").unit());
        assertEquals(DetailKind.SOURCE, before.get("farmersdelight:cooking_xp_milli").detailKind());
        var callbacks = registerGlobals(owner, List.of(ITEMS, FLUID));
        assertThrows(UnsupportedOperationException.class, callbacks::clear);
        registerGlobals(plugin("BarbequesDelight"), List.of("barbequesdelight:grilled"));
        registerGlobals(plugin("CrabbersDelight"), List.of("crabbersdelight:fish_caught", "crabbersdelight:worms_produced"));
        registerGlobals(plugin("FruitsDelight"), List.of("fruitsdelight:jam_made"));
        registerGlobals(plugin("VillagersDelight"), List.of("villagersdelight:crops_harvested"));
        var active = api.catalog();
        assertEquals(17, active.size());
        assertEquals(active.keySet(), api.keys());
        assertEquals(Unit.MILLIBUCKET, api.info(FLUID).orElseThrow().unit());
        assertEquals(DetailKind.FLUID, active.get(FLUID).detailKind());
        assertEquals(DetailKind.ITEM, active.get(ITEMS).detailKind());
        assertFalse(active.get(ITEMS).supportsPlayers());
        assertThrows(UnsupportedOperationException.class, active::clear);
        for (String locale : List.of("zh_cn", "en_us")) {
            var language = new YamlConfiguration();
            language.load(Path.of("src/main/resources/lang", locale + ".yml").toFile());
            active.values().forEach(metric -> assertFalse(language.getString(metric.nameKey(), "").isBlank(),
                    () -> locale + " missing " + metric.nameKey()));
        }
        api.unregisterAll(owner);
        assertTrue(api.info(ITEMS).isEmpty());
        assertTrue(api.info(FLUID).isEmpty());
        assertEquals(15, api.catalog().size());
        assertEquals(17, active.size());
        assertEquals(10, before.size());
    }

    @Test
    void invalidOrOccupiedSecondKeyNeverPublishesTheFirst() {
        assertThrows(IllegalArgumentException.class, () -> registerGlobals(owner, List.of(ITEMS, "other:bad")));
        assertThrows(IllegalArgumentException.class, () -> registerGlobals(owner, List.of(ITEMS, "not an ID")));
        assertThrows(IllegalStateException.class, () -> registerGlobals(owner, List.of(ITEMS, ITEMS)));
        assertTrue(api.info(ITEMS).isEmpty());
        try (var occupied = api.register(owner, FLUID)) {
            assertThrows(IllegalStateException.class, () -> registerGlobals(owner, List.of(ITEMS, FLUID)));
            assertFalse(api.keys().contains(ITEMS));
            assertTrue(api.supportsPlayers(occupied.key()));
        }
        assertTrue(api.registeredOwners().isEmpty());
    }

    @Test
    void retiredCallbackCannotIncrementAnIdenticallyNamedReplacement(@TempDir Path folder) throws Exception {
        try (var fixture = new GameplayCounterFixture(folder)) {
            var retired = registerGlobals(owner, List.of(ITEMS, FLUID));
            api.unregisterAll(owner);
            var active = registerGlobals(plugin("BrewinAndChewin"), List.of(ITEMS, FLUID));
            api.unregisterAll(owner);
            retired.get(ITEMS).accept("test:bread", 7L);
            active.get(ITEMS).accept("test:bread", 1L);
            active.get(FLUID).accept("test:juice", 250L);
            assertEquals(1L, api.getGlobalAsync(ITEMS).join());
            assertEquals(250L, api.getGlobalAsync(FLUID, "test:juice").join());
        }
    }

    @Test
    void providerCanDescribeItsOwnGlobalOnlyStatistic(@TempDir Path folder) throws Exception {
        var baker = plugin("Baker");
        var info = new StatisticInfo("baker:rolls", "baker.metrics.rolls",
                Category.COOKING, Unit.ITEMS, DetailKind.ITEM, false);
        assertThrows(IllegalArgumentException.class, () -> api.registerMetric(owner, info));
        try (var fixture = new GameplayCounterFixture(folder); var registration = api.registerMetric(baker, info)) {
            assertEquals(info, api.info(info.key()).orElseThrow());
            assertFalse(registration.record(UUID.randomUUID(), 3));
            assertTrue(registration.record(null, "baker:roll", 5));
            assertEquals(5L, api.getGlobalAsync(info.key()).join());
        }
        assertFalse(api.keys().contains(info.key()));
    }
}
