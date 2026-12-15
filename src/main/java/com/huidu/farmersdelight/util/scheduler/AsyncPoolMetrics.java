package com.huidu.farmersdelight.util.scheduler;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * The counters behind the async pool's diagnostics, and the one place a task is handed to that pool.
 */
final class AsyncPoolMetrics {

    // One metrics instance belongs to one executor. Never enter the executor under the counters' lock.
    private long submitted;
    private long completed;
    private long rejected;
    private boolean terminated;

    /** Hands the task over; a refusal propagates to the caller, which still owns whatever the task was for. */
    void submit(ThreadPoolExecutor pool, Runnable task) {
        Runnable tracked = tracked(task);
        try {
            pool.execute(tracked);
        } catch (RejectedExecutionException refused) {
            recordRejections(1);
            throw refused;
        }
    }

    /** Hands the task over, reporting a refusal as false. */
    boolean trySubmit(ThreadPoolExecutor pool, Runnable task) {
        try {
            submit(pool, task);
            return true;
        } catch (RejectedExecutionException refused) {
            return false;
        }
    }

    /** Queue depth is an executor estimate. The three counters share a single observation point. */
    AsyncSnapshot snapshot(ThreadPoolExecutor pool) {
        int depth = queueDepth(pool);
        accountTerminated(pool);
        synchronized (this) {
            return new AsyncSnapshot(submitted, completed, rejected, terminated ? 0 : depth);
        }
    }

    /** Stops the pool at once and counts the tasks it drops, so the reading after a stop still adds up. */
    void forcedShutdown(ThreadPoolExecutor pool) {
        List<Runnable> dropped = pool.shutdownNow();
        if (!dropped.isEmpty()) {
            recordRejections(dropped.size());
        }
    }

    private synchronized void recordRejections(int count) {
        if (!terminated) {
            rejected += count;
        }
    }

    /** Counts what a drain dropped, once the pool reports that it has terminated. */
    void accountTerminated(ThreadPoolExecutor pool) {
        if (!pool.isTerminated()) {
            return;
        }
        synchronized (this) {
            // A rejection handler can still be returning after the last worker has exited.
            if (!terminated) {
                terminated = true;
                rejected = submitted - completed;
            }
        }
    }

    private synchronized Runnable tracked(Runnable task) {
        Objects.requireNonNull(task, "task");
        submitted++;
        if (terminated) {
            rejected++;
        }
        return () -> {
            try {
                task.run();
            } finally {
                synchronized (this) {
                    completed++;
                }
            }
        };
    }

    private static int queueDepth(ThreadPoolExecutor pool) {
        return pool.getQueue().size() + pool.getActiveCount();
    }
}
