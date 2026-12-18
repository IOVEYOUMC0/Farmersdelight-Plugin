package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.event.StatisticChangeEvent;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class StatisticChangeEventTest {
    private static final String KEY = "farmersdelight:food_consumed";
    private static final String DETAIL = "minecraft:bread";
    private final UUID player = UUID.randomUUID();
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final ArrayList<StatisticChangeEvent> events = new ArrayList<>();
    private final Plugin owner = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getName" -> "Baker";
                case "isEnabled" -> true;
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> throw new AssertionError(method.getName());
            });
    private final RegisteredListener listener = new RegisteredListener(new Listener() {},
            (ignored, event) -> {}, EventPriority.NORMAL, owner, false);
    private StatisticsService writer;

    @BeforeEach
    void start(@TempDir Path folder) {
        writer = new StatisticsService(folder.resolve("statistics.db"), 60, Logger.getAnonymousLogger());
        GameplayCounters.configure(writer, tasks::add, event -> {
            assertFalse(Thread.holdsLock(writer));
            events.add(event);
        });
        StatisticChangeEvent.getHandlerList().register(listener);
    }

    @AfterEach
    void stop() {
        StatisticChangeEvent.getHandlerList().unregister(listener);
        GameplayCounters.configure(null);
        writer.close();
    }

    @Test
    void oneNotificationPerAcceptedIncrementEvenWhenFourCountersChange() {
        GameplayCounters.record(player, KEY, DETAIL, 4);
        GameplayCounters.record(player, "", DETAIL, 3); // writer rejects an empty key
        GameplayCounters.record(player, KEY, DETAIL, 0);
        assertEquals(1, tasks.size());
        assertTrue(events.isEmpty());
        tasks.remove().run();
        assertEquals(1, events.size());
        var event = events.getFirst();
        assertSame(StatisticChangeEvent.getHandlerList(), event.getHandlers());
        assertFalse(event.isAsynchronous());
        assertEquals(player, event.getPlayerId());
        assertEquals(KEY, event.getKey());
        assertEquals(DETAIL, event.getDetail());
        assertEquals(4, event.getIncrement());
        for (var detail : new String[]{"", DETAIL}) {
            assertEquals(4L, writer.getAsync(null, KEY, detail).join());
            assertEquals(4L, writer.getAsync(player, KEY, detail).join());
        }
    }

    @Test
    void globalOnlyIncrementUsesTheSameNormalizedDetailAsStorage() {
        GameplayCounters.record(null, KEY, "bad|detail", 2);
        tasks.remove().run();
        assertNull(events.getFirst().getPlayerId());
        assertEquals("", events.getFirst().getDetail());
        assertEquals(2L, writer.getAsync(null, KEY, "").join());
    }

    @Test
    void addonPostsOnlyAfterReleasingRegistrationAndWriterLocks() {
        try (var handle = FarmersDelightStatistics.get().register(owner, "baker:loaves")) {
            GameplayCounters.configure(writer, tasks::add, event -> {
                assertFalse(Thread.holdsLock(handle));
                assertFalse(Thread.holdsLock(writer));
                events.add(event);
            });
            assertTrue(handle.record(player, DETAIL, 5));
            assertFalse(handle.record(player, "bad|detail", 2));
            assertFalse(handle.record(player, -1));
            assertEquals(1, tasks.size());
            tasks.remove().run();
            assertEquals("baker:loaves", events.getFirst().getKey());
            assertEquals(5L, events.getFirst().getIncrement());
        }
    }

    @Test
    void noListenersSkipSchedulingAndReenableDiscardsPendingCallbacks() {
        GameplayCounters.record(player, KEY, 1);
        GameplayCounters.configure(null);
        GameplayCounters.configure(writer, tasks::add, events::add);
        tasks.remove().run();
        assertTrue(events.isEmpty());
        StatisticChangeEvent.getHandlerList().unregister(listener);
        GameplayCounters.record(player, KEY, 1);
        assertTrue(tasks.isEmpty());
        assertEquals(2L, writer.getAsync(player, KEY, "").join());
    }

    @Test
    void listenerCanRecordAnotherMetricWithoutRecursiveDelivery() {
        GameplayCounters.configure(writer, tasks::add, event -> {
            events.add(event);
            if (KEY.equals(event.getKey())) GameplayCounters.record(player, "farmersdelight:buff_gained", 1);
        });
        GameplayCounters.record(player, KEY, 1);
        tasks.remove().run();
        assertEquals(1, events.size());
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals("farmersdelight:buff_gained", events.getLast().getKey());
        assertTrue(tasks.isEmpty());
    }

    @Test
    void listenerAndSchedulerFailuresCannotUndoOrRejectAnAcceptedIncrement() {
        try (var handle = FarmersDelightStatistics.get().register(owner, "baker:loaves")) {
            GameplayCounters.configure(writer, task -> { throw new RejectedExecutionException(); }, events::add);
            assertTrue(handle.record(player, 3));
            GameplayCounters.configure(writer, tasks::add, event -> { throw new IllegalStateException(); });
            assertTrue(handle.record(player, 4));
            tasks.remove().run();
            assertEquals(7L, writer.getAsync(player, handle.key(), "").join());
        }
    }
}
