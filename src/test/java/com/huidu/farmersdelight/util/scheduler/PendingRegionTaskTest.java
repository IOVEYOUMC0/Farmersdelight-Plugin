package com.huidu.farmersdelight.util.scheduler;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PendingRegionTaskTest {

    @Test
    void shutdownRetiresAcceptedWorkThatHasNotRun() {
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger retired = new AtomicInteger();
        PendingRegionTask task = new PendingRegionTask(ran::incrementAndGet, retired::incrementAndGet, ignored -> { });

        SchedulerAdapter.retirePendingRegionTasks(Set.of(task));
        task.run();
        task.retire();

        assertEquals(0, ran.get());
        assertEquals(1, retired.get());
    }

    @Test
    void executionAndRetirementCompeteForOneTerminalOutcome() {
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger retired = new AtomicInteger();
        AtomicInteger settled = new AtomicInteger();
        PendingRegionTask task = new PendingRegionTask(ran::incrementAndGet, retired::incrementAndGet,
                ignored -> settled.incrementAndGet());

        task.run();
        task.retire();

        assertEquals(1, ran.get());
        assertEquals(0, retired.get());
        assertEquals(1, settled.get());
    }
}
