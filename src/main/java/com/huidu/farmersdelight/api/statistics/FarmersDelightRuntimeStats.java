package com.huidu.farmersdelight.api.statistics;

import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.visual.ProxyItemDisplayManager;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/** Read-only, in-memory diagnostics. Each method returns empty while its provider is unavailable. */
public final class FarmersDelightRuntimeStats {
    private FarmersDelightRuntimeStats() {}

    /** Lightweight counters for polling. The scheduler and worker pool are observed independently. */
    public static Optional<Overview> overview() {
        var plugin = PluginAccess.pluginOrNull();
        if (plugin == null) return Optional.empty();
        var ticks = plugin.getTickManager();
        var scheduler = plugin.schedulerOrNull();
        return ticks == null || scheduler == null ? Optional.empty()
                : Optional.of(ticks.runtimeOverview(scheduler.asyncSnapshot()));
    }

    /** Reads the current or most recent sample on demand. Does not start or stop profiling. */
    public static Optional<Profile> profile() {
        var plugin = PluginAccess.pluginOrNull();
        var ticks = plugin == null ? null : plugin.getTickManager();
        return ticks == null ? Optional.empty() : Optional.of(ticks.getPerformanceSnapshot().profile());
    }

    /** Packet-only display counters since the display manager started. */
    public static Optional<Displays> displays() {
        var plugin = PluginAccess.pluginOrNull();
        return plugin != null && plugin.getItemDisplayManager() instanceof ProxyItemDisplayManager proxy
                && proxy.isAvailable() ? Optional.of(proxy.displaySnapshotStats()) : Optional.empty();
    }

    /** Tracks loaded pots only. A world with no tracked pots, including an unloaded one, has count zero. */
    public static OptionalInt cookingPots(UUID worldId) {
        var plugin = PluginAccess.pluginOrNull();
        return worldId == null || plugin == null || plugin.getTickManager() == null ? OptionalInt.empty()
                : OptionalInt.of(CookingPotBlockBehavior.getBlockEntityCountByWorld(worldId));
    }

    public enum State { IDLE, RECORDING, COMPLETE }

    /** Pending counts describe queued operations and can include multiple marks for the same block. */
    public record Overview(int activeBlocks, int snapshotActiveBlocks, int pendingAdditions, int pendingRemovals,
                           int tickBudget, int tickInterval, State state, Async async, long lastActiveBlocks) {}

    /** Queue depth and running count are estimates because workers can take tasks during a read. */
    public record Async(long submitted, long completed, long rejected, int queued) {
        public long inFlight() { return Math.max(0, submitted - completed - rejected); }
        public long running() { return Math.max(0, inFlight() - queued); }
    }

    /** Dispatch and feature timings can overlap. Hotspots are the five highest tracked costs. */
    public record Profile(State state, long elapsedNanos, Timing dispatch, long lastActiveBlocks,
                          long lastProcessedBlocks, Map<String, Timing> features, List<Hotspot> hotspots,
                          long omittedHotspotCalls) {
        public Profile {
            features = Collections.unmodifiableMap(new LinkedHashMap<>(features));
            hotspots = List.copyOf(hotspots);
        }
    }

    /** Totals span the session. Percentiles and recentMaxNanos cover up to the latest 4096 calls. */
    public record Timing(long calls, long totalNanos, long lastNanos, long maxNanos, int recentSamples,
                         long p50Nanos, long p95Nanos, long p99Nanos, long recentMaxNanos) {
        public double averageNanos() { return calls == 0 ? 0 : (double) totalNanos / calls; }
    }

    public record Hotspot(UUID worldId, int x, int y, int z, long totalNanos) {}

    public record Displays(int items, int texts, long itemSpawns, long itemUpdates, long textSpawns,
                           long textUpdates, long skippedTextUpdates, long destroys, long syncRuns,
                           long spawnPackets, long destroyPackets, long updatePackets, long elapsedMillis) {
        public int total() { return items + texts; }
        public long totalPackets() { return spawnPackets + destroyPackets + updatePackets; }
    }
}
