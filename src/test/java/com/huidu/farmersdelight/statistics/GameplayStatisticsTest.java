package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.event.FarmersDelightBuffChangeEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightMealConsumedEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.event.ProfessionCookingExperienceEvent;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class GameplayStatisticsTest {
    @TempDir Path folder;
    private final FarmersDelightStatistics api = FarmersDelightStatistics.get();
    private final StatisticsLifecycle lifecycle = new StatisticsLifecycle();
    private final UUID player = UUID.randomUUID();
    private final Plugin plugin = plugin("Baker");
    private static final String KEY = "baker:bread";

    private Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "getDataFolder" -> folder.toFile();
                    case "getLogger" -> Logger.getAnonymousLogger();
                    default -> throw new AssertionError(method.getName());
                });
    }

    private void reload(boolean enabled, int seconds) {
        var config = new MemoryConfiguration();
        config.set("enabled", enabled);
        config.set("flush-interval-seconds", seconds);
        lifecycle.reload(config, plugin);
    }

    @AfterEach
    void stop() { lifecycle.close(); }

    @Test
    void disabledByDefaultAndOldRegistrationsRespectToggleAndShutdown() {
        var registration = api.register(plugin, KEY);
        reload(false, 30);
        assertFalse(api.enabled());
        assertFalse(registration.record(player, 1));
        assertFalse(Files.exists(folder.resolve("statistics.db")));
        assertTrue(api.getAsync(player, KEY).isCompletedExceptionally());
        reload(true, 60);
        assertTrue(registration.record(player, "minecraft:bread", 4));
        assertEquals(4L, api.getAsync(player, KEY).join());
        assertTrue(api.ready());
        reload(false, 30);
        assertFalse(registration.record(player, 2));
        assertTrue(api.get(player, KEY).isEmpty());
        reload(true, 5);
        assertTrue(registration.record(player, "minecraft:bread", 1));
        assertEquals(5L, api.getGlobalAsync(KEY, "minecraft:bread").join());
        lifecycle.close();
        assertFalse(api.enabled());
        assertFalse(api.keys().contains(KEY));
        try (var reopened = new StatisticsService(folder.resolve("statistics.db"), 30, Logger.getAnonymousLogger())) {
            assertEquals(5L, reopened.getAsync(player, KEY, "").join());
        }
    }

    @Test
    void registrationsAreNamespacedAndOldHandlesCannotTouchReplacement() {
        reload(true, 30);
        assertThrows(IllegalArgumentException.class, () -> api.register(plugin, "other:bread"));
        assertThrows(IllegalArgumentException.class, () -> api.register(plugin("FarmersDelight"), "farmersdelight:test"));
        assertThrows(IllegalArgumentException.class, () -> api.register(plugin, "baker:Test"));
        var first = api.register(plugin, KEY);
        assertThrows(IllegalStateException.class, () -> api.register(plugin, KEY));
        assertFalse(first.record(player, "bad|detail", 1));
        assertFalse(first.record(player, -1));
        assertTrue(first.record(player, "minecraft:bread", 2));
        assertEquals(java.util.Set.of(plugin), api.registeredOwners());
        api.unregisterAll(plugin);
        assertTrue(api.registeredOwners().isEmpty());
        assertFalse(api.keys().contains(KEY));
        var replacement = api.register(plugin("Baker"), KEY);
        first.close();
        assertFalse(first.record(player, 1));
        assertTrue(replacement.record(player, 3));
        assertTrue(replacement.record(null, 1));
        assertEquals(6L, api.getGlobalAsync(KEY).join());
        assertEquals(Map.of(player, 5L), api.top(KEY, 10).join());
        assertEquals(Map.of(player, 2L), api.top(KEY, "minecraft:bread", 10).join());
    }

    @Test
    void globalOnlyMetricsHaveNoPlayerRankingOrFalseZeros() {
        reload(true, 60);
        var sink = FarmersDelightStatistics.registerGlobal(plugin, KEY);
        sink.accept("minecraft:bread", 5L);
        assertFalse(api.supportsPlayers(KEY));
        assertFalse(api.supportsPlayers("farmersdelight:cooking_pot"));
        assertTrue(api.supportsPlayers("farmersdelight:cooking_pot_taken"));
        assertEquals(5L, api.getGlobalAsync(KEY).join());
        assertTrue(api.top(KEY, 1).isCompletedExceptionally());
        assertTrue(api.get(player, KEY).isEmpty());
        assertTrue(api.getAsync(player, KEY).isCompletedExceptionally());
    }

    @Test
    void onlyNaturalDiscoveriesNewBuffsAndFinitePositiveBaseExperienceCount() {
        reload(true, 60);
        var listener = new StatisticsListener();
        for (var action : Action.values()) for (var source : Source.values()) {
            listener.onDiscovery(new FarmersDelightRecipeDiscoveryEvent(player, "cooking_pot", "soup", action, source));
        }
        listener.onBuff(new FarmersDelightBuffChangeEvent(null, "comfort", 0, 1, 30, true));
        listener.onBuff(new FarmersDelightBuffChangeEvent(null, "comfort", 0, 1, 30));
        listener.onBuff(new FarmersDelightBuffChangeEvent(null, "comfort", 1, 2, 60));
        listener.onBuff(new FarmersDelightBuffChangeEvent(null, "comfort", 2, 0, 0));
        listener.onMeal(new FarmersDelightMealConsumedEvent(null, "baker:soup", null));
        for (float xp : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY, 0, 0.125f, 1.25f}) {
            listener.onExperience(new ProfessionCookingExperienceEvent(player, null, "stove", null, xp));
        }
        assertEquals(1L, api.getAsync(player, "farmersdelight:recipes_unlocked", "cooking_pot").join());
        assertEquals(1L, api.getGlobalAsync("farmersdelight:buff_gained", "comfort").join());
        assertEquals(1L, api.getGlobalAsync("farmersdelight:food_consumed", "baker:soup").join());
        assertEquals(1375L, api.getAsync(player, "farmersdelight:cooking_xp_milli", "stove").join());
    }
}
