package com.huidu.farmersdelight.debug;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.TickBudget;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.IntConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.function.Supplier;

final class DebugBatchRunner {
    private final BiFunction<Runnable, Long, PluginTask> later;
    private final EntityDispatch dispatch;
    private final Supplier<Logger> logger;
    private final AtomicReference<Job> current = new AtomicReference<>();

    DebugBatchRunner(FarmersDelightPlugin plugin) {
        this((task, ticks) -> plugin.scheduler().runLater(task, ticks),
                (player, task, retired) -> plugin.scheduler().runForEntity(player, task, retired),
                () -> plugin.getLogger());
    }

    DebugBatchRunner(BiFunction<Runnable, Long, PluginTask> later, EntityDispatch dispatch, Supplier<Logger> logger) {
        this.later = later;
        this.dispatch = dispatch;
        this.logger = logger;
    }

    boolean busy() { return current.get() != null; }

    boolean start(Player player, int count, IntConsumer action, Runnable finished) {
        return start(player, new Job(player.getUniqueId(), count, action, finished), 1);
    }

    boolean startAfter(Player player, int ticks, Runnable finished) {
        Job job = new Job(player.getUniqueId(), 0, index -> { }, finished);
        job.waitingTicks = ticks;
        return start(player, job, Math.min(ticks, 20));
    }

    private boolean start(Player player, Job job, int delay) {
        if (!current.compareAndSet(null, job)) {
            player.sendMessage(I18n.getComponent("command.debug_batch_busy", player));
            return false;
        }
        return schedule(player, job, delay);
    }

    boolean stop(Player player) {
        Job job = current.get();
        return job != null && job.owner.equals(player.getUniqueId()) && current.compareAndSet(job, null);
    }

    private boolean schedule(Player player, Job job, int delay) {
        try {
            PluginTask task = later.apply(() -> {
                if (current.get() != job) return;
                try {
                    dispatch.run(player, () -> run(player, job, delay), () -> current.compareAndSet(job, null));
                } catch (RuntimeException | LinkageError failure) {
                    current.compareAndSet(job, null);
                    logger.get().log(Level.WARNING, "Debug batch entity dispatch failed", failure);
                }
            }, (long) delay);
            if (task != PluginTask.NOOP) return true;
            current.compareAndSet(job, null);
            player.sendMessage(I18n.getComponent("command.debug_batch_refused", player,
                    Map.of("count", String.valueOf(job.cursor))));
        } catch (RuntimeException | LinkageError failure) {
            reportFailure(player, job, failure);
        }
        return false;
    }

    private void reportFailure(Player player, Job job, Throwable failure) {
        current.compareAndSet(job, null);
        logger.get().log(Level.WARNING, "Debug batch failed", failure);
        if (player.isOnline()) player.sendMessage(I18n.getComponent("command.debug_batch_failed", player,
                Map.of("count", String.valueOf(job.cursor))));
    }

    private void run(Player player, Job job, int delay) {
        if (current.get() != job) return;
        if (!player.isOnline()) {
            current.compareAndSet(job, null);
            return;
        }
        try {
            if (job.waitingTicks > 0) {
                job.waitingTicks -= delay;
                if (job.waitingTicks > 0) {
                    schedule(player, job, Math.min(job.waitingTicks, 20));
                    return;
                }
            }
            job.cursor = processSlice(job.cursor, job.count, index -> {
                job.action.accept(index);
                job.cursor = index + 1;
            });
            if (job.cursor < job.count) {
                schedule(player, job, 1);
            } else if (current.compareAndSet(job, null)) {
                job.finished.run();
            }
        } catch (RuntimeException | LinkageError failure) {
            reportFailure(player, job, failure);
        }
    }

    // One slice takes at most this many entries, and gives up earlier after 2 ms: a single world operation
    // cannot be interrupted safely, so the time check only runs between two of them.
    static final int SLICE_BUDGET = 16;

    static int processSlice(int cursor, int count, IntConsumer action) {
        long started = System.nanoTime();
        int end = TickBudget.at(cursor, count, SLICE_BUDGET).sliceEnd();
        while (cursor < end) {
            action.accept(cursor++);
            if (System.nanoTime() - started >= 2_000_000L) break;
        }
        return cursor;
    }

    @FunctionalInterface
    interface EntityDispatch {
        void run(Player player, Runnable task, Runnable retired);
    }

    private static final class Job {
        final UUID owner;
        final int count;
        final IntConsumer action;
        final Runnable finished;
        int cursor;
        int waitingTicks;

        Job(UUID owner, int count, IntConsumer action, Runnable finished) {
            this.owner = owner;
            this.count = count;
            this.action = action;
            this.finished = finished;
        }
    }
}
