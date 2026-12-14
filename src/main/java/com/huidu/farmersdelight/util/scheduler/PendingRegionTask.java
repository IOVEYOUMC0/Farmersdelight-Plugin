package com.huidu.farmersdelight.util.scheduler;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A delayed region task that settles exactly once as either run or retired. */
final class PendingRegionTask implements Runnable {
    private final Runnable task;
    private final Runnable retired;
    private final Consumer<PendingRegionTask> settled;
    private final AtomicBoolean complete = new AtomicBoolean();

    PendingRegionTask(Runnable task, Runnable retired, Consumer<PendingRegionTask> settled) {
        this.task = Objects.requireNonNull(task, "task");
        this.retired = retired;
        this.settled = Objects.requireNonNull(settled, "settled");
    }

    @Override
    public void run() {
        if (complete.compareAndSet(false, true)) {
            settled.accept(this);
            task.run();
        }
    }

    void retire() {
        if (complete.compareAndSet(false, true)) {
            settled.accept(this);
            if (retired != null) {
                retired.run();
            }
        }
    }
}
