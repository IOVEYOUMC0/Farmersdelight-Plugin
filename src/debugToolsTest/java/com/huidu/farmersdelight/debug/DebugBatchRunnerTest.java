package com.huidu.farmersdelight.debug;

import com.huidu.farmersdelight.util.scheduler.PluginTask;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebugBatchRunnerTest {
    @Test
    void refusalAfterPartOfABatchReleasesTheRunnerAndSkipsTheCompletion() {
        Harness harness = new Harness();
        AtomicInteger completed = new AtomicInteger();
        List<Integer> positions = new ArrayList<>();
        assertTrue(harness.runner.start(harness.player, DebugBatchRunner.SLICE_BUDGET + 1, positions::add,
                completed::incrementAndGet));
        harness.refuse = true;
        harness.fire();

        assertFalse(positions.isEmpty());
        assertTrue(positions.size() <= DebugBatchRunner.SLICE_BUDGET);
        assertEquals(0, completed.get());
        assertFalse(harness.runner.busy());
        assertEquals(1, harness.messages);

        assertFalse(harness.runner.startAfter(harness.player, 100, completed::incrementAndGet));
        assertFalse(harness.runner.busy());
        assertEquals(0, completed.get());
    }

    @Test
    void preparesTheLoadThenWaitsForWarmupBeforeSampling() {
        Harness harness = new Harness();
        List<String> events = new ArrayList<>();
        assertTrue(harness.runner.start(harness.player, 1, index -> events.add("activate"),
                () -> harness.runner.startAfter(harness.player, 45, () -> events.add("sample"))));
        harness.fire();
        assertEquals(List.of("activate"), events);
        assertTrue(harness.runner.busy());
        harness.fire();
        harness.fire();
        assertEquals(List.of("activate"), events);
        harness.fire();
        assertEquals(List.of("activate", "sample"), events);
        assertEquals(List.of(1L, 20L, 20L, 5L), harness.delays);
        assertFalse(harness.runner.busy());
    }

    @Test
    void stoppedOrRetiredWarmupNeverStartsSampling() {
        Harness harness = new Harness();
        AtomicInteger completed = new AtomicInteger();
        assertTrue(harness.runner.startAfter(harness.player, 45, completed::incrementAndGet));
        harness.fire();
        assertTrue(harness.runner.stop(harness.player));
        assertTrue(harness.runner.startAfter(harness.player, 20, completed::incrementAndGet));
        harness.fire(); // Queued callback for the stopped job must not touch the new one.
        assertTrue(harness.runner.busy());
        harness.retire = true;
        harness.fire();
        assertFalse(harness.runner.busy());
        assertEquals(0, completed.get());

        harness.retire = false;
        harness.online = false;
        assertTrue(harness.runner.startAfter(harness.player, 20, completed::incrementAndGet));
        harness.fire();
        assertFalse(harness.runner.busy());
        assertEquals(0, completed.get());
    }

    private static final class Harness {
        private final UUID owner = UUID.randomUUID();
        private final Deque<Runnable> scheduled = new ArrayDeque<>();
        private final List<Long> delays = new ArrayList<>();
        private boolean refuse;
        private boolean retire;
        private boolean online = true;
        private int messages;
        private final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[]{Player.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> owner;
                    case "isOnline" -> online;
                    case "locale" -> Locale.US;
                    case "getLocale" -> "en_us";
                    case "sendMessage" -> {
                        messages++;
                        yield null;
                    }
                    default -> throw new AssertionError(method.getName());
                });
        private final DebugBatchRunner runner = new DebugBatchRunner((task, delay) -> {
            if (refuse) return PluginTask.NOOP;
            scheduled.add(task);
            delays.add(delay);
            return new PluginTask() {
                @Override
                public void cancel() { }

                @Override
                public boolean isCancelled() { return false; }
            };
        }, (player, task, retired) -> {
            if (retire) retired.run();
            else task.run();
        }, () -> Logger.getLogger(DebugBatchRunnerTest.class.getName()));

        private void fire() {
            scheduled.removeFirst().run();
        }
    }
}
