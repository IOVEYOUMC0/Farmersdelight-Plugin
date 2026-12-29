package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class TasteHistoryTest {
    @TempDir Path folder;
    private static final String BREAD = "minecraft:bread";
    private static final String PIE = "baker:pie";
    private final UUID id = UUID.randomUUID();
    private final Logger log = Logger.getAnonymousLogger();

    @AfterEach void cleanup() {
        TasteHistory.configure(null);
        GameplayCounters.configure(null);
        FoodRegistry.clear();
    }

    @Test void excludedFoodStaysExcludedDuringRebuildAndFullStatisticsStillCountFamilyMeals() throws Exception {
        var excluded = new FoodProfile(PIE, null, null, null, null, null, null, null, null, null,
                null, null, null, null, true, false);
        FoodRegistry.bind(() -> {}, Map.of(PIE, excluded));
        try (var writer = new StatisticsService(folder.resolve("rules.db"), 60, log)) {
            TasteHistory.configure(writer);
            assertTrue(TasteHistory.load(id).get().counts().isEmpty());
            FoodRegistry.refresh();
            TasteHistory.record(id, PIE, true);
            TasteHistory.record(id, PIE, false);
            assertTrue(writer.foods(id).get().isEmpty());
            GameplayCounters.configure(writer);
            TasteHistory.record(id, PIE, true);
            TasteHistory.record(id, PIE, false);
            FoodRegistry.bind(() -> {});
            assertEquals(1L, TasteHistory.peek(id).count(PIE));
            assertEquals(Map.of(PIE, 1L), writer.foods(id).get());
        }
    }

    @Test void collectionAloneUsesExistingDatabaseAndGameplayDoesNotDoubleCount() throws Exception {
        var plugin = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Plugin.class},
                (owner, method, args) -> switch (method.getName()) {
                    case "getDataFolder" -> folder.toFile();
                    case "getLogger" -> log;
                    default -> throw new AssertionError(method);
                });
        var config = new MemoryConfiguration();
        config.set("enabled", false);
        config.set("flush-interval-seconds", 60);
        try (var lifecycle = new StatisticsLifecycle()) {
            lifecycle.reload(config, plugin, true);
            assertFalse(GameplayCounters.enabled());
            assertEquals(TasteHistory.State.NOT_LOADED, TasteHistory.peek(id).state());
            assertTrue(TasteHistory.load(id).get().counts().isEmpty());
            TasteHistory.record(id, BREAD, false);
            assertEquals(1, TasteHistory.peek(id).count(BREAD));
            config.set("enabled", true);
            lifecycle.reload(config, plugin, true);
            TasteHistory.record(id, PIE, true);
            TasteHistory.record(null, PIE, true);
            assertEquals(1, GameplayCounters.service().getAsync(id, TasteHistory.METRIC, PIE).get());
            assertEquals(2, GameplayCounters.service().getAsync(null, TasteHistory.METRIC, PIE).get());
            lifecycle.reload(config, plugin, false);
            assertEquals(TasteHistory.State.DISABLED, TasteHistory.peek(id).state());
        }
        try (var reopened = new StatisticsService(folder.resolve("statistics.db"), 30, log)) {
            assertEquals(Map.of(BREAD, 1L, PIE, 1L), reopened.foods(id).get());
        }
    }

    @Test void pendingCountsSurviveQuitRejoinAndOldReplyIsDiscarded() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var store = new StatisticsStore(folder.resolve("test.db")) {
            @Override Map<String, Long> foods(UUID player) throws SQLException {
                if (calls.incrementAndGet() == 1) {
                    entered.countDown();
                    try { if (!resume.await(5, TimeUnit.SECONDS)) throw new SQLException("Timeout"); }
                    catch (InterruptedException interrupted) { throw new SQLException(interrupted); }
                }
                return super.foods(player);
            }
        };
        try (var writer = new StatisticsService(store, 60, log, key -> key)) {
            TasteHistory.configure(writer);
            var first = TasteHistory.load(id);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(TasteHistory.State.LOADING, TasteHistory.peek(id).state());
            TasteHistory.forget(id);
            var next = TasteHistory.load(id);
            var same = TasteHistory.load(id);
            TasteHistory.record(id, PIE, true);
            resume.countDown();
            assertEquals(TasteHistory.State.DISABLED, first.get().state());
            assertEquals(Map.of(PIE, 1L), next.get().counts());
            assertSame(next.get(), same.get());
            assertEquals(3, calls.get());
            assertEquals(1, TasteHistory.peek(id).count(PIE));
        }
    }

    @Test void pausingAfterBothConsumersDisableDrainsAndResumesWithoutLosingPendingRecords() throws Exception {
        var closed = new CountDownLatch(1);
        var store = new StatisticsStore(folder.resolve("pause.db")) {
            @Override public void close() throws SQLException {
                super.close();
                closed.countDown();
            }
        };
        try (var writer = new StatisticsService(store, 60, log, key -> key)) {
            writer.flushAsync().get();
            assertTrue(writer.record(id, TasteHistory.METRIC, BREAD, 1));
            writer.pause(60);
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            assertFalse(writer.ready());
            assertFalse(writer.record(id, TasteHistory.METRIC, BREAD, 1));
            writer.setFlushSeconds(60);
            assertTrue(writer.record(id, TasteHistory.METRIC, PIE, 1));
            assertEquals(Map.of(BREAD, 1L, PIE, 1L), writer.foods(id).get());
        }
    }

    @Test void storageFailureIsNotAnEmptyHistoryAndSingleReadRestoresAllDetails() throws Exception {
        log.setLevel(Level.OFF);
        var calls = new AtomicInteger();
        var store = new StatisticsStore(folder.resolve("test.db")) {
            @Override Map<String, Long> foods(UUID player) throws SQLException {
                if (calls.incrementAndGet() == 1) throw new SQLException("offline");
                return super.foods(player);
            }
        };
        try (var writer = new StatisticsService(store, 60, log, key -> key)) {
            TasteHistory.configure(writer);
            TasteHistory.record(id, PIE, true);
            writer.flushAsync().get();
            TasteHistory.record(id, BREAD, false);
            var failed = TasteHistory.load(id).get();
            assertEquals(TasteHistory.State.UNAVAILABLE, failed.state());
            assertThrows(IllegalStateException.class, () -> failed.count(BREAD));
            var ready = TasteHistory.load(id).get();
            assertEquals(Map.of(BREAD, 1L, PIE, 1L), ready.counts());
            assertEquals(2, calls.get());
            assertEquals(0, ready.count("minecraft:apple"));
            assertSame(ready, TasteHistory.load(id).get());
        }
    }
}
