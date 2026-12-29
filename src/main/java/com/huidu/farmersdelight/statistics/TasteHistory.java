package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.util.PerformanceProbe;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Only online readers have a snapshot. All writes share the gameplay writer's delta journal. */
public final class TasteHistory {
    static final String METRIC = "farmersdelight:food_consumed";
    public enum State { DISABLED, NOT_LOADED, LOADING, READY, UNAVAILABLE }
    public record Snapshot(State state, Map<String, Long> counts) {
        public long count(String id) {
            if (state != State.READY) throw new IllegalStateException("No tasting snapshot");
            return counts.getOrDefault(id, 0L);
        }
    }

    private static final int MAX_READERS = 2048;
    private static final Snapshot DISABLED = new Snapshot(State.DISABLED, Map.of());
    private static final Snapshot COLD = new Snapshot(State.NOT_LOADED, Map.of());
    private static final Snapshot LOADING = new Snapshot(State.LOADING, Map.of());
    private static final Snapshot UNAVAILABLE = new Snapshot(State.UNAVAILABLE, Map.of());
    private static final Map<UUID, TasteHistory> READERS = new ConcurrentHashMap<>();
    private static volatile StatisticsService writer;

    private volatile Snapshot current = COLD;
    private CompletableFuture<Snapshot> loading;
    private long changes;
    private final UUID player;

    private TasteHistory(UUID player) { this.player = player; }

    static synchronized void configure(StatisticsService value) {
        if (writer == value) return;
        writer = value;
        READERS.clear();
    }

    public static boolean enabled() { return writer != null; }

    public static void forget(UUID id) { READERS.remove(id); }

    public static Snapshot peek(UUID id) {
        if (!enabled()) return DISABLED;
        TasteHistory reader = READERS.get(id);
        return reader == null ? COLD : reader.current;
    }

    public static CompletableFuture<Snapshot> load(UUID player) {
        TasteHistory reader;
        StatisticsService source;
        synchronized (TasteHistory.class) {
            source = writer;
            if (source == null) return CompletableFuture.completedFuture(DISABLED);
            reader = READERS.get(player);
            if (reader == null) {
                if (READERS.size() >= MAX_READERS) return CompletableFuture.completedFuture(UNAVAILABLE);
                reader = new TasteHistory(player);
                READERS.put(player, reader);
            }
        }
        return reader.read(source);
    }

    private synchronized CompletableFuture<Snapshot> read(StatisticsService source) {
        if (current.state == State.READY) return CompletableFuture.completedFuture(current);
        if (loading != null) return loading.copy();
        var result = new CompletableFuture<Snapshot>();
        loading = result;
        current = LOADING;
        query(source, result);
        return result.copy();
    }

    private void query(StatisticsService source, CompletableFuture<Snapshot> result) {
        long start;
        synchronized (this) { start = changes; }
        var timing = PerformanceProbe.begin(PerformanceProbe.Operation.FOOD_COLLECTION_LOAD);
        source.foods(player).whenComplete((values, failure) -> {
            if (timing != null) timing.close();
            Snapshot answer;
            synchronized (this) {
                if (source != writer || READERS.get(player) != this) answer = DISABLED;
                else if (failure != null) answer = UNAVAILABLE;
                // A commit can race delivery of the async reply. Read a fresh base instead of adding twice.
                else if (changes != start) answer = null;
                else answer = new Snapshot(State.READY, values);
                if (answer != null) {
                    current = answer;
                    loading = null;
                }
            }
            if (answer == null) query(source, result);
            else result.complete(answer);
        });
    }

    /** Family meals arrive only from the FD event. Other foods arrive only from the consume monitor. */
    public static void record(UUID player, String id, boolean family) {
        StatisticsService source = writer;
        if (source == null || player == null || id == null || id.isEmpty() || id.length() > 256) {
            if (family) GameplayCounters.record(player, METRIC, id, 1);
            return;
        }
        // Full gameplay statistics still count family meals. Use the same journal and refresh the
        // reader too, so making a previously excluded meal visible again never exposes a stale count.
        if ((!family || GameplayCounters.service() != source) && Boolean.FALSE.equals(FoodRegistry.tracked(id))) return;
        TasteHistory reader = READERS.get(player);
        boolean accepted;
        if (reader == null) {
            accepted = source.record(player, METRIC, id, 1);
            reader = READERS.get(player);
            if (reader != null) reader.invalidate();
        } else {
            accepted = reader.increment(source, id);
            TasteHistory joined = READERS.get(player);
            if (joined != null && joined != reader) joined.invalidate();
        }
        if (accepted) GameplayCounters.notifyAccepted(source, player, METRIC, id, 1);
    }

    private synchronized void invalidate() {
        changes++;
        if (loading == null) current = COLD;
    }

    private synchronized boolean increment(StatisticsService source, String id) {
        boolean accepted = source.record(player, METRIC, id, 1);
        changes++;
        if (!accepted) {
            if (loading == null) current = UNAVAILABLE;
        } else if (current.state == State.READY) {
            var next = new HashMap<>(current.counts);
            next.merge(id, 1L, StatisticsService::sum);
            current = new Snapshot(State.READY, Collections.unmodifiableMap(next));
        }
        return accepted;
    }
}
