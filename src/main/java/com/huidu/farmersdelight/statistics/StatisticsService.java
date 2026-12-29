package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.statistics.StatisticsStore.Counter;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The caller owns one instance per file. No database calls run on a recording or polling thread. */
public final class StatisticsService implements AutoCloseable {
    private static final int MAX_PENDING = 65_536;
    private static final int MAX_CACHED = 32_768;
    private static final int MAX_QUERIES = 1_024;

    private static final int MAX_RANKINGS = 256;
    private static final long POLL_INTERVAL = TimeUnit.SECONDS.toNanos(5);
    private final Semaphore replies = new Semaphore(4_096);
    private final Semaphore saveReplies = new Semaphore(64);
    private CompletableFuture<Void> queuedSave;

    private record Board(String key, String detail) {}
    private static final class Ranking {
        CompletableFuture<Map<UUID, Long>> current;
        Map<UUID, Long> snapshot = Map.of();
        long nextPoll;
    }

    private final LinkedHashMap<Board, Ranking> rankings = new LinkedHashMap<>(16, 0.75f, true);
    private final StatisticsStore store;
    private final Logger logger;
    private final Function<String, String> messages;
    private final ScheduledThreadPoolExecutor executor;
    private volatile Thread worker;
    private volatile boolean ready;
    private volatile boolean closed;
    private volatile boolean paused;

    // Hot values already include every accepted increment, including writes awaiting acknowledgement.
    // The monitor only guards memory, scheduling and the transition to closed.
    private final LinkedHashMap<Counter, Long> cache = new LinkedHashMap<>(256, 0.75f, true);
    private final LinkedHashMap<UUID, String> names = new LinkedHashMap<>();
    private final Map<Counter, CompletableFuture<Long>> loading = new HashMap<>();
    private Map<Counter, Long> pending = new HashMap<>();
    private final Map<UUID, Set<Counter>> pendingFoods = new HashMap<>();
    private ScheduledFuture<?> timer;
    private int queued;
    private boolean overflow;

    // Worker exclusively owns the detached batch and retries exactly these deltas with the same id.
    private record Batch(UUID id, Map<Counter, Long> deltas) {}
    private Batch inFlight;
    private volatile long nextWarning;

    public StatisticsService(Path database, int flushSeconds, Logger logger) {
        this(new StatisticsStore(database), flushSeconds, logger, key -> switch (key) {
            case "statistics.storage_failed" -> "Statistics database unavailable. The worker will retry.";
            case "statistics.capacity" -> "Statistics buffer full. Some increments were rejected.";
            case "statistics.shutdown_failed" -> "Could not confirm all statistics were saved at shutdown.";
            default -> "Timed out waiting for statistics to be saved.";
        });
    }

    public StatisticsService(Path database, int flushSeconds, Logger logger, Function<String, String> messages) {
        this(new StatisticsStore(database), flushSeconds, logger, messages);
    }

    StatisticsService(StatisticsStore store, int flushSeconds, Logger logger, Function<String, String> messages) {
        this.store = store;
        this.logger = logger;
        this.messages = messages;
        executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "FarmersDelight-Statistics");
            thread.setDaemon(true);
            worker = thread;
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.execute(this::periodicFlush);
        setFlushSeconds(flushSeconds);
    }

    public synchronized void setFlushSeconds(int seconds) {
        if (closed) return;
        if (timer != null) timer.cancel(false);
        if (paused) {
            paused = false;
            executor.execute(this::periodicFlush);
        }
        int period = Math.max(1, seconds);
        timer = executor.scheduleWithFixedDelay(this::periodicFlush, period, period, TimeUnit.SECONDS);
    }

    /** Stop polling after the last enabled consumer leaves. Only failed saves require a retry. */
    synchronized void pause(int retrySeconds) {
        if (closed || paused) return;
        paused = true;
        timer.cancel(false);
        executor.execute(() -> flushPaused(Math.max(1, retrySeconds)));
    }

    private void flushPaused(int retrySeconds) {
        if (!paused || closed) return;
        periodicFlush();
        synchronized (this) {
            if (!paused || closed) return;
            cache.clear();
            names.clear();
            rankings.clear();
            if (!ready && (inFlight != null || !pending.isEmpty())) {
                timer = executor.schedule(() -> flushPaused(retrySeconds), retrySeconds, TimeUnit.SECONDS);
                return;
            }
            ready = false;
        }
        try {
            store.close();
        } catch (SQLException failure) {
            unavailable(failure);
        }
    }

    public boolean ready() {
        return ready && !closed && !paused;
    }

    /** A null player is a global-only increment. Each detail also increments its metric total. */
    public synchronized boolean record(@Nullable UUID player, String key, String detail, long amount) {
        if (closed || paused || !valid(key, detail) || amount <= 0) return false;
        Counter total = new Counter(null, key, "");
        Counter item = detail.isEmpty() ? null : new Counter(null, key, detail);
        Counter personal = player == null ? null : new Counter(player, key, "");
        Counter personalItem = player == null || detail.isEmpty() ? null : new Counter(player, key, detail);
        if (pending.size() > MAX_PENDING - 4
                && pending.size() + newKey(total) + newKey(item) + newKey(personal) + newKey(personalItem) > MAX_PENDING) {
            overflow = true;
            return false;
        }
        increment(total, amount);
        increment(item, amount);
        increment(personal, amount);
        increment(personalItem, amount);
        if (personalItem != null && TasteHistory.METRIC.equals(key)) {
            pendingFoods.computeIfAbsent(player, ignored -> new HashSet<>()).add(personalItem);
        }
        if (player != null && !rankings.isEmpty()) {
            invalidate(key, "");
            if (!detail.isEmpty()) invalidate(key, detail);
        }
        return true;
    }

    private static boolean valid(String key, String detail) {
        return key != null && !key.isBlank() && key.length() <= 512 && detail != null && detail.length() <= 512;
    }

    private int newKey(Counter counter) {
        return counter != null && !pending.containsKey(counter) ? 1 : 0;
    }

    private void increment(Counter counter, long amount) {
        if (counter == null) return;
        pending.merge(counter, amount, StatisticsService::sum);
        cache.computeIfPresent(counter, (ignored, value) -> sum(value, amount));
    }

    static long sum(long total, long delta) {
        return Math.min(total, Long.MAX_VALUE - delta) + delta;
    }

    /** Empty during cold loads or when unavailable. The first miss schedules an indexed read. */
    public synchronized OptionalLong get(@Nullable UUID player, String key, String detail) {
        if (closed || !valid(key, detail)) return OptionalLong.empty();
        Counter counter = new Counter(player, key, detail);
        Long value = cache.get(counter);
        if (value != null) return OptionalLong.of(value);
        // Queue first-use requests behind startup. Avoid polling a broken database on every HUD refresh.
        if (queued < MAX_QUERIES && (ready || nextWarning == 0)) load(counter);
        return OptionalLong.empty();
    }

    public synchronized CompletableFuture<Long> getAsync(@Nullable UUID player, String key, String detail) {
        if (!valid(key, detail)) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid counter"));
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Statistics closed"));
        Counter counter = new Counter(player, key, detail);
        Long value = cache.get(counter);
        return value == null ? reply(load(counter), replies) : CompletableFuture.completedFuture(value);
    }

    private CompletableFuture<Long> load(Counter counter) {
        CompletableFuture<Long> existing = loading.get(counter);
        if (existing != null) return existing;
        var query = submit(() -> {
            // A previous commit may have succeeded before JDBC reported a failure. Resolve it
            // before reading the base, then overlay only changes made since that batch.
            acknowledge();
            long stored = store.load(counter);
            synchronized (this) {
                long combined = sum(stored, pending.getOrDefault(counter, 0L));
                remember(counter, combined);
                return combined;
            }
        });
        loading.put(counter, query);
        query.whenComplete((result, failure) -> {
            synchronized (this) {
                loading.remove(counter, query);
            }
        });
        return query;
    }

    private void remember(Counter counter, long value) {
        cache.put(counter, value);
        if (cache.size() > MAX_CACHED) cache.pollFirstEntry();
    }

    /** A single snapshot. For mixed hits and misses, reload all bases together, then merge under one lock. */
    public synchronized CompletableFuture<Map<String, Long>> totals(@Nullable UUID player, List<String> keys) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Statistics closed"));
        List<String> requested = List.copyOf(keys);
        if (requested.isEmpty()) return CompletableFuture.completedFuture(Map.of());
        if (requested.size() > 64 || requested.stream().anyMatch(k -> !valid(k, ""))) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid statistic batch"));
        }
        var hot = new LinkedHashMap<String, Long>();
        for (String key : requested) {
            Long value = cache.get(new Counter(player, key, ""));
            if (value == null) return reply(submit(() -> loadTotals(player, requested)), replies);
            hot.put(key, value);
        }
        return CompletableFuture.completedFuture(Collections.unmodifiableMap(hot));
    }

    private Map<String, Long> loadTotals(UUID player, List<String> keys) throws SQLException {
        acknowledge();
        var stored = store.loadTotals(player, keys);
        var result = new LinkedHashMap<String, Long>();
        synchronized (this) {
            for (String key : keys) {
                var counter = new Counter(player, key, "");
                long value = sum(stored.getOrDefault(key, 0L), pending.getOrDefault(counter, 0L));
                remember(counter, value);
                result.put(key, value);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    synchronized CompletableFuture<Map<String, Long>> foods(UUID player) {
        return reply(submit(() -> {
            acknowledge();
            var values = store.foods(player);
            synchronized (this) {
                for (Counter counter : pendingFoods.getOrDefault(player, Set.of())) {
                    values.merge(counter.detail(), pending.get(counter), StatisticsService::sum);
                }
            }
            return Map.copyOf(values);
        }), replies);
    }

    // Only names observed on join while collecting. Never request offline profiles from a HUD.
    synchronized void rememberName(UUID id, String name) {
        if (closed) return;
        names.putLast(id, name);
        if (names.size() > 4096) names.pollFirstEntry();
    }

    public synchronized @Nullable String knownName(UUID id) {
        return closed ? null : names.get(id);
    }

    private void invalidate(String key, String detail) {
        var ranking = rankings.get(new Board(key, detail));
        if (ranking != null) ranking.current = null;
    }

    private Ranking board(String key, String detail) {
        var ranking = rankings.computeIfAbsent(new Board(key, detail), ignored -> new Ranking());
        if (rankings.size() > MAX_RANKINGS) rankings.pollFirstEntry();
        return ranking;
    }

    /** A fresh query after each relevant increment. Limits share the same immutable top 100. */
    public synchronized CompletableFuture<Map<UUID, Long>> top(String key, String detail, int limit) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Statistics closed"));
        if (!valid(key, detail) || limit < 1 || limit > 100) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid ranking query"));
        }
        var ranking = board(key, detail);
        return reply(refresh(key, detail, ranking), replies).thenApply(rows -> {
            if (rows.size() <= limit) return rows;
            var result = new LinkedHashMap<UUID, Long>();
            for (var entry : rows.entrySet()) {
                result.put(entry.getKey(), entry.getValue());
                if (result.size() == limit) break;
            }
            return Collections.unmodifiableMap(result);
        });
    }

    /** Polling never waits for disk. A dirty board retains its last complete display while refreshing. */
    public synchronized Map<UUID, Long> pollTop(String key, String detail) {
        if (closed || !valid(key, detail)) return Map.of();
        var ranking = board(key, detail);
        if (ranking.current == null && queued < MAX_QUERIES && (ready || nextWarning == 0)
                && (ranking.nextPoll == 0 || System.nanoTime() - ranking.nextPoll >= 0)) {
            refresh(key, detail, ranking);
        }
        return ranking.snapshot;
    }

    private CompletableFuture<Map<UUID, Long>> refresh(String key, String detail, Ranking ranking) {
        if (ranking.current != null && !ranking.current.isCompletedExceptionally()) return ranking.current;
        ranking.nextPoll = System.nanoTime() + POLL_INTERVAL;
        var query = submit(() -> {
            flush();
            var rows = store.top(key, detail, 100);
            // The sole writer finishes queries in order. A newer record may already have invalidated
            // current, so publish only the display snapshot here. Never re-install this future.
            synchronized (this) {
                ranking.snapshot = rows;
            }
            return rows;
        });
        ranking.current = query;
        query.whenComplete((result, failure) -> {
            if (failure != null) {
                synchronized (this) {
                    if (ranking.current == query) ranking.current = null;
                }
            }
        });
        return query;
    }

    /** Save requests have independent admission. Only coalesce until the worker starts the save. */
    public synchronized CompletableFuture<Void> flushAsync() {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Statistics closed"));
        if (queuedSave == null) {
            var save = new CompletableFuture<Void>();
            queuedSave = save;
            executor.execute(() -> {
                synchronized (this) {
                    queuedSave = null;
                }
                execute(save, () -> {
                    flush();
                    return null;
                });
            });
        }
        return reply(queuedSave, saveReplies);
    }

    // Never expose a worker-owned stage. Even exceptional completion and a caller's non-async
    // continuations must be isolated. Bound outstanding clients, including coalesced requests.
    private static <T> CompletableFuture<T> reply(CompletableFuture<T> source, Semaphore slots) {
        if (source.isDone()) return source.copy();
        if (!slots.tryAcquire()) {
            return CompletableFuture.failedFuture(new RejectedExecutionException("Too many pending statistics replies"));
        }
        var result = new CompletableFuture<T>();
        source.whenComplete((value, failure) -> Thread.ofVirtual().name("FarmersDelight-Statistics-Reply").start(() -> {
            try {
                if (failure == null) result.complete(value);
                else result.completeExceptionally(failure);
            } finally {
                slots.release();
            }
        }));
        return result;
    }

    @FunctionalInterface
    private interface Query<T> {
        T run() throws Exception;
    }

    // Admission and shutdown share one monitor. Future continuations run outside it.
    private <T> CompletableFuture<T> submit(Query<T> query) {
        if (closed || queued >= MAX_QUERIES) {
            return CompletableFuture.failedFuture(new RejectedExecutionException("Statistics closed or busy"));
        }
        queued++;
        var future = new CompletableFuture<T>();
        executor.execute(() -> {
            try {
                if (closed) {
                    future.completeExceptionally(new IllegalStateException("Statistics closed"));
                    return;
                }
                execute(future, query);
            } finally {
                synchronized (this) {
                    queued--;
                }
            }
        });
        return future;
    }

    private <T> void execute(CompletableFuture<T> future, Query<T> query) {
        try {
            initialize();
            future.complete(query.run());
        } catch (Exception | LinkageError failure) {
            unavailable(failure);
            future.completeExceptionally(failure);
        }
    }

    private void initialize() throws Exception {
        if (ready) return;
        store.initialize();
        ready = true;
    }

    private void periodicFlush() {
        try {
            initialize();
            flush();
        } catch (Exception | LinkageError failure) {
            unavailable(failure);
        }
    }

    private void flush() throws SQLException {
        acknowledge();
        boolean warn;
        Map<Counter, Long> batch;
        synchronized (this) {
            warn = overflow;
            overflow = false;
            batch = pending;
            pendingFoods.clear();
            if (!batch.isEmpty()) pending = new HashMap<>();
        }
        if (!batch.isEmpty()) inFlight = new Batch(UUID.randomUUID(), batch);
        if (warn) logger.warning(messages.apply("statistics.capacity"));
        acknowledge();
    }

    private void acknowledge() throws SQLException {
        if (inFlight != null) {
            store.write(inFlight.id(), inFlight.deltas());
            inFlight = null;
        }
    }

    private void unavailable(Throwable failure) {
        ready = false;
        try {
            store.close();
        } catch (SQLException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
        long now = System.nanoTime();
        if (nextWarning == 0 || now - nextWarning >= 0) {
            nextWarning = now + TimeUnit.MINUTES.toNanos(1);
            logger.log(Level.WARNING, messages.apply("statistics.storage_failed"), failure);
        }
    }

    @Override
    public void close() {
        beginClose();
        awaitClose(TimeUnit.SECONDS.toMillis(10));
    }

    /** Stops accepting work and queues the final drain without waiting for the database worker. */
    void beginClose() {
        synchronized (this) {
            if (!closed) {
                closed = true;
                timer.cancel(false);
                executor.execute(this::drain);
                executor.shutdown();
            }
        }
    }

    /** Waits no longer than the budget left after the plugin's other shutdown saves. */
    void awaitClose(long timeoutMillis) {
        if (Thread.currentThread() == worker) return;
        try {
            if (!executor.awaitTermination(Math.max(0L, timeoutMillis), TimeUnit.MILLISECONDS)) {
                logger.severe(messages.apply("statistics.shutdown_timeout"));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            logger.log(Level.SEVERE, messages.apply("statistics.shutdown_timeout"), interrupted);
        }
    }

    private void drain() {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                if (!paused || inFlight != null || !pending.isEmpty()) {
                    initialize();
                    flush();
                }
                store.close();
                return;
            } catch (Exception | LinkageError failure) {
                unavailable(failure);
                if (attempt == 3) logger.log(Level.SEVERE, messages.apply("statistics.shutdown_failed"), failure);
            }
        }
    }
}
