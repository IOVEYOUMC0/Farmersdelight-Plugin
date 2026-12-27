package com.huidu.farmersdelight.api.statistics;

import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Displays;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.State;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.manager.PerformanceMonitor;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class FarmersDelightRuntimeStatsTest {
    private static final AsyncSnapshot ASYNC = new AsyncSnapshot(11, 5, 1, 2);

    private static TickManager ticks() {
        return new TickManager(null) {
            @Override public void reloadConfig() {}
        };
    }

    @Test
    void unavailableRuntimeDoesNotProduceFakeZeros() {
        assertTrue(FarmersDelightRuntimeStats.overview().isEmpty());
        assertTrue(FarmersDelightRuntimeStats.profile().isEmpty());
        assertTrue(FarmersDelightRuntimeStats.displays().isEmpty());
        assertTrue(FarmersDelightRuntimeStats.cookingPots(UUID.randomUUID()).isEmpty());
    }

    @Test
    void pollingDoesNotStartSamplingAndACompletedSampleSurvivesTheNextSession() {
        var manager = ticks();
        var idle = manager.runtimeOverview(ASYNC);
        assertEquals(State.IDLE, idle.state());
        assertEquals(5, idle.async().inFlight());
        assertEquals(3, idle.async().running());
        assertEquals(State.IDLE, manager.getPerformanceSnapshot().profile().state());
        long id = manager.startPerformanceProfile(PerformanceMonitor.Feature.RECIPE_MATCH);
        var recorder = manager.performanceTiming(PerformanceProbe.Operation.RECIPE_MATCH);
        recorder.record(13);
        assertEquals(State.RECORDING, manager.runtimeOverview(ASYNC).state());
        var current = manager.getPerformanceSnapshot().profile();
        assertEquals(State.RECORDING, current.state());
        recorder.record(7);
        var complete = manager.finishPerformanceProfile(id).profile();
        assertEquals(State.COMPLETE, manager.runtimeOverview(ASYNC).state());
        assertEquals(State.COMPLETE, complete.state());
        assertEquals(1, current.features().get("recipe_match").calls());
        var timing = complete.features().get("recipe_match");
        assertEquals(2, timing.calls());
        assertEquals(10, timing.averageNanos());
        assertEquals(7, timing.p50Nanos());
        assertEquals(13, timing.p95Nanos());
        assertEquals(13, timing.p99Nanos());
        assertThrows(UnsupportedOperationException.class, complete.features()::clear);
        long next = manager.startPerformanceProfile(null);
        recorder.record(999);
        assertTrue(manager.finishPerformanceProfile(next).profile().features().isEmpty());
        assertEquals(20, complete.features().get("recipe_match").totalNanos());
    }

    @Test
    void snapshotsKeepFiveWorldQualifiedHotspotsAndSeparateRecentFromLifetimeMax() {
        var blocks = new HashMap<PerformanceMonitor.Hotspot, Long>();
        var worlds = new ArrayList<UUID>();
        for (int i = 0; i < 7; i++) {
            UUID world = UUID.randomUUID();
            worlds.add(world);
            blocks.put(new PerformanceMonitor.Hotspot(world, new BlockPosKey(1, 12, -7)), 100L + i);
        }
        var history = new long[]{6, 4, 2};
        var sample = new TickManager.PerformanceSnapshot(4, 22, 2, 10, 4, 2, 9, 8, 0, 0, 64, 4, false,
                history, blocks, Map.of(), 1000, 8);
        var result = sample.profile();
        assertEquals(6, history[0]);
        history[0] = 100;
        blocks.clear();
        assertEquals(10, result.dispatch().maxNanos());
        assertEquals(6, result.dispatch().recentMaxNanos());
        assertEquals(4, result.dispatch().p50Nanos());
        assertEquals(5, result.hotspots().size());
        assertEquals(worlds.get(6), result.hotspots().getFirst().worldId());
        assertEquals(102, result.hotspots().getLast().totalNanos());
        assertEquals(8, result.omittedHotspotCalls());
        assertThrows(UnsupportedOperationException.class, result.hotspots()::clear);
    }

    @Test
    void chunkUnloadCoversQueuedActivationsWithoutTouchingNeighbouringChunks() {
        var ticks = ticks();
        UUID id = UUID.randomUUID();
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> id);
        var pot = TickManager.BlockType.COOKING_POT;
        var first = new BlockPosKey(-1, 65, 32);
        ticks.markActive(world, first, pot);
        ticks.markActive(world, first, pot);
        ticks.markActive(world, new BlockPosKey(-16, 64, 47), pot);
        ticks.markActive(world, new BlockPosKey(0, 64, 32), pot);
        ticks.markInactiveInChunk(world, -1, 2);
        ticks.markInactiveInChunk(world, -1, 2);
        assertEquals(2, ticks.runtimeOverview(ASYNC).pendingRemovals());
        ticks.markActive(world, first, pot);
        ticks.markInactiveInChunk(world, -1, 2);
        assertEquals(3, ticks.runtimeOverview(ASYNC).pendingRemovals());
        ticks.markInactiveInChunk(world, 0, 2);
        assertEquals(4, ticks.runtimeOverview(ASYNC).pendingRemovals());
        ticks.stop();
        ticks.markInactiveInChunk(world, -1, 2);
        assertEquals(0, ticks.runtimeOverview(ASYNC).pendingRemovals());
    }

    @Test
    void concurrentMarksCountOperationsAndShutdownDrainsBothCounters() throws Exception {
        var ticks = ticks();
        var worldId = UUID.randomUUID();
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    assertEquals("getUID", method.getName());
                    return worldId;
                });
        var pos = new BlockPosKey(8, 64, 3);
        Callable<Void> marks = () -> {
            for (int i = 0; i < 256; i++) {
                ticks.markActive(world, pos, TickManager.BlockType.COOKING_POT);
                if (i % 2 == 0) ticks.markInactive(world, pos, TickManager.BlockType.COOKING_POT);
            }
            return null;
        };
        try (var executor = Executors.newFixedThreadPool(4)) {
            for (var task : executor.invokeAll(List.of(marks, marks, marks, marks))) task.get();
        }
        var counts = ticks.runtimeOverview(ASYNC);
        assertEquals(1024, counts.pendingAdditions());
        assertEquals(512, counts.pendingRemovals());
        assertEquals(counts.pendingRemovals(), ticks.getPerformanceSnapshot().pendingRemovals());
        ticks.stop();
        assertEquals(0, ticks.runtimeOverview(ASYNC).pendingAdditions());
        assertEquals(0, ticks.runtimeOverview(ASYNC).pendingRemovals());
    }

    @Test
    void displayTotalsCountCurrentDisplaysAndViewerPacketsSeparately() {
        var stats = new Displays(3, 7, 5, 12, 8, 2, 6, 3, 1, 9, 8, 4, 300);
        assertEquals(10, stats.total());
        assertEquals(21, stats.totalPackets());
    }
}
