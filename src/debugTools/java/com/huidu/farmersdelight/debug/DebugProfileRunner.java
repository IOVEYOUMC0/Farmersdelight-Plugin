package com.huidu.farmersdelight.debug;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.manager.PerformanceMonitor;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class DebugProfileRunner {
    private static final class Profile {
        final long id;
        final PerformanceMonitor.Feature feature;
        volatile PluginTask task = PluginTask.NOOP;

        final AsyncSnapshot start;

        Profile(long id, PerformanceMonitor.Feature feature, AsyncSnapshot start) {
            this.start = start;
            this.id = id;
            this.feature = feature;
        }
    }
    private final FarmersDelightPlugin plugin;
    private final Map<UUID, Profile> profiles = new ConcurrentHashMap<>();

    DebugProfileRunner(FarmersDelightPlugin plugin) { this.plugin = plugin; }

    boolean start(Player player, int ticks, String featureId) {
        var manager = plugin.getTickManager();
        var feature = Arrays.stream(PerformanceMonitor.Feature.values())
                .filter(value -> value.id().equals(featureId)).findFirst().orElse(null);
        if (feature == null && !"all".equals(featureId)) {
            // An addon/unknown target has no FD performance feature, so this samples every FD tick feature
            // instead. Say so up front; otherwise the numbers read as if the addon's own work was measured.
            player.sendMessage(I18n.getComponent("command.debug_test_addon_metrics", player,
                    Map.of("target", MiniMessage.miniMessage().escapeTags(featureId))));
        }
        long id = manager.startPerformanceProfile(feature);
        if (id == 0L) {
            player.sendMessage(I18n.getComponent("command.stats_profile_busy", player));
            return false;
        }
        UUID owner = player.getUniqueId();
        Profile profile = new Profile(id, feature, plugin.scheduler().asyncSnapshot());
        profiles.put(owner, profile);
        try {
            PluginTask task = plugin.scheduler().runLater(() -> {
                if (!profiles.remove(owner, profile)) return;
                var snapshot = manager.finishPerformanceProfile(id);
                var end = plugin.scheduler().asyncSnapshot();
                plugin.scheduler().runForEntity(player, () -> report(player, profile, snapshot, end, false));
            }, ticks);
            if (task == PluginTask.NOOP) {
                if (profiles.remove(owner, profile)) manager.finishPerformanceProfile(id);
                player.sendMessage(I18n.getComponent("command.stats_profile_refused", player));
                return false;
            }
            profile.task = task;
            if (profiles.get(owner) != profile) task.cancel();
        } catch (RuntimeException | LinkageError failure) {
            if (profiles.remove(owner, profile)) manager.finishPerformanceProfile(id);
            throw failure;
        }
        if (feature == PerformanceMonitor.Feature.SERIALIZATION) {
            player.sendMessage(I18n.getComponent("command.debug_serialization_started", player,
                    Map.of("ticks", String.valueOf(ticks))));
        }
        return true;
    }

    private static String millis(double nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0);
    }

    boolean stop(Player player) {
        Profile profile = profiles.remove(player.getUniqueId());
        if (profile == null) return false;
        var snapshot = plugin.getTickManager().finishPerformanceProfile(profile.id);
        profile.task.cancel();
        report(player, profile, snapshot, plugin.scheduler().asyncSnapshot(), true);
        return true;
    }

    static Map<String, String> window(AsyncSnapshot start, AsyncSnapshot end) {
        return Map.of("submitted", Long.toString(end.submitted() - start.submitted()),
                "completed", Long.toString(end.completed() - start.completed()),
                "rejected", Long.toString(end.rejected() - start.rejected()),
                "before", Integer.toString(start.queueDepth()), "after", Integer.toString(end.queueDepth()));
    }

    private void report(Player player, Profile session, TickManager.PerformanceSnapshot snapshot,
                        AsyncSnapshot end, boolean partial) {
        if (!player.isOnline() || snapshot == null) return;
        var feature = session.feature;
        player.sendMessage(I18n.getComponent("command.stats_profile_overview", player, Map.of(
                "samples", String.valueOf(snapshot.samples()), "elapsed", millis(snapshot.elapsedNanos()))));
        player.sendMessage(I18n.getComponent("command.debug_pool_window", player, window(session.start, end)));
        if (end.rejected() > session.start.rejected()) {
            player.sendMessage(I18n.getComponent("command.doctor_rejections", player));
        }
        if (feature == PerformanceMonitor.Feature.SERIALIZATION) {
            player.sendMessage(I18n.getComponent(partial
                    ? "command.debug_serialization_stopped" : "command.debug_serialization_finished", player));
        }
        var summary = snapshot.profile();
        var features = summary.features();
        if (features.isEmpty()) {
            player.sendMessage(I18n.getComponent("command.debug_profile_no_activity", player));
        } else {
            player.sendMessage(I18n.getComponent("command.stats_features_title", player, Map.of("elapsed", millis(snapshot.elapsedNanos()))));
        }
        for (var entry : features.entrySet()) {
            var timing = entry.getValue();
            player.sendMessage(I18n.getComponent("command.stats_feature_line", player, Map.of(
                    "feature", I18n.get("command.stats_feature_" + entry.getKey(), player),
                    "calls", String.valueOf(timing.calls()), "recent", String.valueOf(timing.recentSamples()),
                    "rate", String.format(Locale.ROOT, "%.1f", snapshot.elapsedNanos() <= 0 ? 0
                            : timing.calls() * 1_000_000_000.0 / snapshot.elapsedNanos()),
                    "total", millis(timing.totalNanos()), "avg", millis(timing.averageNanos()),
                    "p50", millis(timing.p50Nanos()), "p95", millis(timing.p95Nanos()),
                    "p99", millis(timing.p99Nanos()), "max", millis(timing.maxNanos()))));
        }
        if (feature == PerformanceMonitor.Feature.SERIALIZATION || snapshot.samples() == 0) return;
        player.sendMessage(I18n.getComponent("command.stats_dispatch", player, Map.of(
                "avg", String.format(Locale.ROOT, "%.3f", snapshot.averageNanos() / 1_000_000.0),
                "max", String.format(Locale.ROOT, "%.3f", snapshot.maxNanos() / 1_000_000.0),
                "last", String.format(Locale.ROOT, "%.3f", snapshot.lastNanos() / 1_000_000.0),
                "active", String.valueOf(snapshot.lastActiveBlocks()),
                "processed", String.valueOf(snapshot.lastProcessedBlocks()))));
        var dispatch = summary.dispatch();
        player.sendMessage(I18n.getComponent("command.stats_dispatch_percentile", player, Map.of(
                "recent", String.valueOf(dispatch.recentSamples()), "p50", millis(dispatch.p50Nanos()),
                "p95", millis(dispatch.p95Nanos()), "p99", millis(dispatch.p99Nanos()),
                "max", millis(dispatch.recentMaxNanos()))));
    }
}
