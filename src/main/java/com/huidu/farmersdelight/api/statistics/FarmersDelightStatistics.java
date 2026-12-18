package com.huidu.farmersdelight.api.statistics;

import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.statistics.GameplayCounters;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Local cumulative counters. Synchronous reads never wait for SQLite. A cold read schedules a
 * load and returns empty. Use the async methods for a definite answer, including offline UUIDs.
 * Hot reads can complete inline. Cold replies are isolated from the storage worker.
 * Schedule Bukkit work on the appropriate owner.
 */
public final class FarmersDelightStatistics {
    private static final FarmersDelightStatistics INSTANCE = new FarmersDelightStatistics();
    private static final Pattern DETAIL = Pattern.compile("[a-z0-9._/-]+(?::[a-z0-9._/-]+)?");
    // Publish immutable snapshots. A reader sees either side of a batch registration or removal.
    private volatile Map<String, Registration> extensions = Map.of();

    private FarmersDelightStatistics() {}

    public static FarmersDelightStatistics get() { return INSTANCE; }

    public boolean enabled() {
        return GameplayCounters.enabled();
    }

    /** Optional bridge for independently built addons. FD releases the registration on PluginDisableEvent. */
    public static java.util.function.BiConsumer<String, Long> registerGlobal(Plugin owner, String key) {
        var registration = get().registerMetric(owner, StatisticInfo.defaults(key, false));
        return (detail, amount) -> registration.record(null, detail, amount);
    }

    /**
     * Registers all global counters together or none if any key is invalid, repeated or occupied.
     * The immutable callback map is keyed by statistic ID. FD removes the group on owner disable.
     */
    public static Map<String, BiConsumer<String, Long>> registerGlobals(Plugin owner, List<String> keys) {
        var metrics = keys.stream().map(key -> StatisticInfo.defaults(key, false)).toList();
        var handles = get().registerBatch(owner, metrics);
        Map<String, BiConsumer<String, Long>> callbacks = new LinkedHashMap<>();
        handles.forEach((key, handle) -> callbacks.put(key, (detail, amount) -> handle.record(null, detail, amount)));
        return Collections.unmodifiableMap(callbacks);
    }

    public boolean ready() {
        var service = GameplayCounters.service();
        return service != null && service.ready();
    }

    public Set<String> keys() { return catalog().keySet(); }

    /** Sorted, immutable snapshot of the built-ins and currently registered extensions. */
    public Map<String, StatisticInfo> catalog() {
        var result = new TreeMap<>(StatisticInfo.BUILT_INS);
        extensions.forEach((key, handle) -> result.put(key, handle.info));
        return Collections.unmodifiableMap(result);
    }

    /** Empty for unknown keys and addons that are not currently registered. */
    public Optional<StatisticInfo> info(String key) {
        return Optional.ofNullable(lookup(key));
    }

    private @Nullable StatisticInfo lookup(String key) {
        if (key == null) return null;
        var builtin = StatisticInfo.BUILT_INS.get(key);
        if (builtin != null) return builtin;
        var handle = extensions.get(key);
        return handle == null ? null : handle.info;
    }

    /** True for metrics with player attribution. A global-only production count has no player value. */
    public boolean supportsPlayers(String key) {
        var info = lookup(key);
        return info != null && info.supportsPlayers();
    }

    private boolean valid(String key, String detail) {
        return lookup(key) != null && detail != null && detail.length() <= 256
                && (detail.isEmpty() || DETAIL.matcher(detail).matches());
    }

    public OptionalLong get(UUID player, String key) { return get(player, key, ""); }

    public OptionalLong get(UUID player, String key, String detail) {
        return read(Objects.requireNonNull(player), key, detail);
    }

    public OptionalLong getGlobal(String key) { return getGlobal(key, ""); }

    public OptionalLong getGlobal(String key, String detail) { return read(null, key, detail); }

    private OptionalLong read(@Nullable UUID player, String key, String detail) {
        var service = GameplayCounters.service();
        if (service == null || !valid(key, detail) || player != null && !supportsPlayers(key)) {
            return OptionalLong.empty();
        }
        return service.get(player, key, detail);
    }

    public CompletableFuture<Long> getAsync(UUID player, String key) { return getAsync(player, key, ""); }

    public CompletableFuture<Long> getAsync(UUID player, String key, String detail) {
        return readAsync(Objects.requireNonNull(player), key, detail);
    }

    public CompletableFuture<Long> getGlobalAsync(String key) { return getGlobalAsync(key, ""); }

    public CompletableFuture<Long> getGlobalAsync(String key, String detail) { return readAsync(null, key, detail); }

    private CompletableFuture<Long> readAsync(@Nullable UUID player, String key, String detail) {
        var service = GameplayCounters.service();
        if (service == null) return CompletableFuture.failedFuture(new IllegalStateException("Statistics disabled"));
        if (!valid(key, detail)) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown statistic or invalid detail"));
        if (player != null && !supportsPlayers(key)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Global-only statistic"));
        }
        return service.getAsync(player, key, detail);
    }

    /** Read up to 64 player totals in one snapshot, preserving the first occurrence of each key. */
    public CompletableFuture<Map<String, Long>> getManyAsync(UUID player, Collection<String> keys) {
        return totals(Objects.requireNonNull(player), keys);
    }

    /** Global counterpart of getManyAsync. Any unknown key fails the entire request. */
    public CompletableFuture<Map<String, Long>> getGlobalManyAsync(Collection<String> keys) {
        return totals(null, keys);
    }

    private CompletableFuture<Map<String, Long>> totals(@Nullable UUID player, Collection<String> keys) {
        var service = GameplayCounters.service();
        if (service == null) return CompletableFuture.failedFuture(new IllegalStateException("Statistics disabled"));
        var distinct = new LinkedHashSet<String>();
        int count = 0;
        if (keys == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Missing keys"));
        for (String key : keys) {
            var metric = lookup(key);
            if (++count > 64 || metric == null || player != null && !metric.supportsPlayers()) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid statistic batch"));
            }
            distinct.add(key);
        }
        return service.totals(player, List.copyOf(distinct));
    }

    /** Last complete display snapshot, up to 100 entries. Empty during initial load or when unavailable.
     * Polling a changed board schedules a refresh at most once per five seconds. Use top for fresh data. */
    public Map<UUID, Long> cachedTop(String key, String detail) {
        var service = GameplayCounters.service();
        if (service == null || !valid(key, detail) || !supportsPlayers(key)) return Map.of();
        return service.pollTop(key, detail);
    }

    public CompletableFuture<Map<UUID, Long>> top(String key, int limit) { return top(key, "", limit); }

    /** Up to 100 players, highest first, ties ordered by UUID text. Global-only increments have no rank. */
    public CompletableFuture<Map<UUID, Long>> top(String key, String detail, int limit) {
        var service = GameplayCounters.service();
        if (service == null) return CompletableFuture.failedFuture(new IllegalStateException("Statistics disabled"));
        if (!valid(key, detail)) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown statistic or invalid detail"));
        if (!supportsPlayers(key)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Global-only statistic"));
        }
        return service.top(key, detail, limit);
    }

    /** Register once during enable, even when collection is off. Use the lower-case plugin name as namespace. */
    public Registration register(Plugin owner, String key) {
        return registerMetric(owner, StatisticInfo.defaults(key, true));
    }

    /** Registers a counter with display metadata. Only the owner's namespace is writable. */
    public Registration registerMetric(Plugin owner, StatisticInfo info) {
        return registerBatch(owner, List.of(info)).get(info.key());
    }

    private synchronized Map<String, Registration> registerBatch(Plugin owner, List<StatisticInfo> metrics) {
        Objects.requireNonNull(owner);
        if (!owner.isEnabled()) throw new IllegalStateException("Plugin disabled");
        String namespace = owner.getName().toLowerCase(Locale.ROOT);
        Map<String, Registration> added = new LinkedHashMap<>();
        for (var info : metrics) {
            String key = info.key();
            if ("farmersdelight".equals(namespace) || !namespace.equals(ContentId.parse(key).namespace())) {
                throw new IllegalArgumentException("Use the plugin's own namespace");
            }
            if (extensions.containsKey(key) || added.containsKey(key)) {
                throw new IllegalStateException("Statistic already registered: " + key);
            }
            added.put(key, new Registration(owner, info));
        }
        var updated = new HashMap<>(extensions);
        updated.putAll(added);
        extensions = Map.copyOf(updated);
        return added;
    }

    @ApiStatus.Internal
    public Set<Plugin> registeredOwners() {
        Set<Plugin> owners = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        extensions.values().forEach(handle -> owners.add(handle.owner));
        return java.util.Collections.unmodifiableSet(owners);
    }

    @ApiStatus.Internal
    public synchronized void unregisterAll(@Nullable Plugin owner) {
        var updated = new HashMap<>(extensions);
        if (updated.values().removeIf(handle -> owner == null || handle.owner == owner)) {
            extensions = Map.copyOf(updated);
        }
    }

    public final class Registration implements AutoCloseable {
        private final Plugin owner;
        private final StatisticInfo info;

        private Registration(Plugin owner, StatisticInfo info) {
            this.owner = owner;
            this.info = info;
        }

        public String key() { return info.key(); }

        public boolean record(@Nullable UUID player, long amount) { return record(player, "", amount); }

        /**
         * A player increment also counts globally. Null means global only. A detail (item ID, etc.)
         * also increments the parent metric. True means queued in memory, not yet committed to disk.
         */
        public synchronized boolean record(@Nullable UUID player, String detail, long amount) {
            String key = key();
            var service = GameplayCounters.service();
            if (service == null || (!info.supportsPlayers() && player != null) || !valid(key, detail)) return false;
            synchronized (FarmersDelightStatistics.this) {
                if (extensions.get(key) != this || !service.record(player, key, detail, amount)) return false;
            }
            GameplayCounters.notifyAccepted(service, player, key, detail, amount);
            return true;
        }

        @Override
        public synchronized void close() {
            synchronized (FarmersDelightStatistics.this) {
                if (extensions.get(key()) != this) return;
                var updated = new HashMap<>(extensions);
                updated.remove(key());
                extensions = Map.copyOf(updated);
            }
        }
    }
}
