package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.Overview;
import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats.State;
import com.huidu.farmersdelight.api.util.DebugToolExtension;
import com.huidu.farmersdelight.api.util.DebugToolRegistry;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.manager.PerformanceMonitor;
import com.huidu.farmersdelight.manager.TickManager;
import com.huidu.farmersdelight.util.scheduler.AsyncSnapshot;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import com.huidu.farmersdelight.visual.ProxyItemDisplayManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;

import static com.huidu.farmersdelight.command.CommandSupport.*;

final class StatsSubCommand extends SubCommand {
    private static final int DEFAULT_PROFILE_TICKS = 200;
    private static final int MAX_PROFILE_TICKS = 12_000;
    private static final List<String> PROFILE_DURATIONS = List.of("100", "200", "600", "1200");
    private static final List<String> PROFILE_FEATURES = Stream.concat(Stream.of("all"),
            Arrays.stream(PerformanceMonitor.Feature.values()).map(PerformanceMonitor.Feature::id)).toList();
    private static final List<String> ACTIONS = List.of("profile", "details", "addon", "doctor");
    private final FarmersDelightPlugin plugin;

    StatsSubCommand(FarmersDelightPlugin plugin) {
        super("stats", List.of(), ADMIN_PERMISSION, "command.help_stats");
        this.plugin = plugin;
    }

    @Override
    void execute(CommandSender sender, String label, String[] args) {
        String action = args.length >= 2 ? normalize(args[1]) : "";
        if (!action.isEmpty() && !ACTIONS.contains(action)) {
            send(sender, message(sender, "command.stats_usage_status"));
            return;
        }
        if (action.equals("doctor")) {
            if (args.length != 2) {
                send(sender, message(sender, "command.stats_usage_doctor"));
                return;
            }
            StatsDiagnostics.run(plugin, sender);
            return;
        }
        if (action.equals("addon")) {
            addon(sender, args);
            return;
        }
        TickManager manager = plugin.getTickManager();
        if (manager == null) {
            send(sender, message(sender, "command.stats_tickmanager_unavailable"));
            return;
        }
        switch (action) {
            case "profile" -> profile(sender, args, manager);
            case "details" -> details(sender, manager.getPerformanceSnapshot(), page(sender, args, 2));
            case "" -> overview(sender, manager.runtimeOverview(plugin.scheduler().asyncSnapshot()));
        }
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 2) return prefixFilter(normalize(args[1]), ACTIONS);
        if (args.length < 3) return List.of();
        String action = normalize(args[1]);
        if (action.equals("profile")) {
            if (args.length == 3) return prefixFilter(normalize(args[2]), PROFILE_DURATIONS);
            if (args.length == 4) return prefixFilter(normalize(args[3]), PROFILE_FEATURES);
        }
        if (args.length == 3 && action.equals("addon")) {
            return prefixFilter(normalize(args[2]), registered());
        }
        return List.of();
    }

    private static List<String> registered() {
        return DebugToolRegistry.registeredNames().stream().sorted().toList();
    }

    private static String state(State state) {
        return switch (state) {
            case IDLE -> "command.stats_idle";
            case RECORDING -> "command.stats_recording";
            case COMPLETE -> "command.stats_finished";
        };
    }

    static void overview(CommandSender sender, Overview snapshot) {
        send(sender, message(sender, "command.stats_title"));
        Object pots = currentWorldPots(sender);
        var pool = snapshot.async();
        send(sender, message(sender, "command.stats_active", Map.of("current", snapshot.activeBlocks(),
                "pots", pots, "snapshot", snapshot.snapshotActiveBlocks(), "last", snapshot.lastActiveBlocks(),
                "add", snapshot.pendingAdditions(), "rem", snapshot.pendingRemovals())));
        send(sender, message(sender, "command.stats_pending", Map.of("add", snapshot.pendingAdditions(), "rem", snapshot.pendingRemovals())));
        send(sender, message(sender, "command.stats_async_pool", Map.of(
                "submitted", pool.submitted(), "completed", pool.completed(), "inFlight", pool.inFlight(),
                "running", pool.running(), "queued", pool.queued(), "rejected", pool.rejected())));
        send(sender, message(sender, "command.stats_sampling", Map.of("state", message(sender, state(snapshot.state())))));
        Component buttons = Component.empty();
        if (snapshot.state() != State.RECORDING) {
            buttons = button(sender, "command.stats_start", "/fd stats profile", true).appendSpace();
        }
        send(sender, buttons.append(button(sender, "command.stats_details", "/fd stats details", false))
                .appendSpace().append(button(sender, "command.stats_addons", "/fd stats addon", false))
                .appendSpace().append(button(sender, "command.stats_doctor", StatsDiagnostics.PATH, false))
                .appendSpace().append(button(sender, "command.refresh", "/fd stats", false)));
    }

    private static Object currentWorldPots(CommandSender sender) {
        return sender instanceof Player player ? CookingPotBlockBehavior.getBlockEntityCount(player.getWorld())
                : message(sender, "command.stats_na");
    }

    private void addon(CommandSender sender, String[] args) {
        String name = args.length >= 3 ? normalize(args[2]) : "";
        DebugToolExtension extension = DebugToolRegistry.find(name);
        if (args.length == 2 || (extension == null && name.startsWith("--page="))) {
            List<Component> rows = new ArrayList<>();
            for (String id : registered()) {
                Component row = message(sender, "command.stats_addon_link", Map.of("name", id));
                if (sender instanceof Player && safeId(id)) {
                    String path = "/fd stats addon " + id;
                    row = row.clickEvent(ClickEvent.runCommand(path)).hoverEvent(Component.text(path));
                }
                rows.add(row);
            }
            send(sender, message(sender, "command.stats_addons_title", Map.of("count", rows.size())));
            if (rows.isEmpty()) send(sender, message(sender, "command.stats_addon_empty"));
            if (args.length >= 3) {
                args = args.clone();
                args[2] = name.substring("--page=".length());
            }
            sendPage(sender, rows, page(sender, args, 2), "/fd stats addon --page=");
            if (!(sender instanceof Player) && !rows.isEmpty()) send(sender, message(sender, "command.stats_addon_player_only"));
            return;
        }
        if (extension == null) {
            send(sender, message(sender, "command.stats_addon_unknown", Map.of("name", name))
                    .appendSpace().append(button(sender, "command.stats_addons", "/fd stats addon", false)));
            return;
        }
        Player player = sender instanceof Player current ? current : null;
        send(sender, message(sender, "command.stats_addon_title", Map.of("name", name)));
        try {
            List<String> lines;
            Map<String, Long> metrics = extension.metrics();
            if (player == null) {
                lines = metricLines(metrics);
            } else {
                List<String> status = extension.status(player);
                List<String> combined = new ArrayList<>(status == null ? List.of() : status);
                combined.addAll(metricLines(metrics));
                lines = combined;
            }
            if (lines == null || lines.isEmpty()) {
                send(sender, message(sender, "command.stats_addon_empty_state", Map.of("name", name)));
                return;
            }
            sendPage(sender, lines, page(sender, args, 3), safeId(name) ? "/fd stats addon " + name + " " : null,
                    line -> message(sender, "command.stats_addon_line", Map.of("name", name, "line", String.valueOf(line))));
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLogger().log(Level.WARNING, "Failed to read extension status: " + name, failure);
            send(sender, message(sender, "command.stats_addon_failed"));
        }
    }

    private static List<String> metricLines(Map<String, Long> metrics) {
        if (metrics == null || metrics.isEmpty()) return List.of();
        return metrics.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + " = " + entry.getValue())
                .toList();
    }

    private static boolean safeId(String id) {
        return id.matches("[a-z0-9_.:-]+");
    }

    private void profile(CommandSender sender, String[] args, TickManager manager) {
        int ticks;
        try {
            ticks = args.length < 3 ? DEFAULT_PROFILE_TICKS : Math.clamp(Integer.parseInt(args[2]), 20, MAX_PROFILE_TICKS);
        } catch (NumberFormatException invalid) {
            send(sender, message(sender, "command.stats_profile_invalid_ticks"));
            return;
        }
        String id = args.length >= 4 ? normalize(args[3]) : "all";
        if (args.length > 4 || !PROFILE_FEATURES.contains(id)) {
            send(sender, message(sender, "command.stats_profile_invalid_feature", Map.of("features", String.join(", ", PROFILE_FEATURES))));
            return;
        }
        PerformanceMonitor.Feature feature = Arrays.stream(PerformanceMonitor.Feature.values())
                .filter(value -> value.id().equals(id)).findFirst().orElse(null);
        long session = manager.startPerformanceProfile(feature);
        if (session == 0L) {
            send(sender, message(sender, "command.stats_profile_busy"));
            return;
        }
        PluginTask task;
        try {
            task = plugin.scheduler().runLater(() -> {
                TickManager.PerformanceSnapshot snapshot = manager.finishPerformanceProfile(session);
                if (snapshot == null) return;
                Runnable report = () -> {
                    if (canReceiveAdminReport(sender)) {
                        details(sender, snapshot, sender instanceof Player ? 1 : 0);
                    }
                };
                if (sender instanceof Entity entity) plugin.scheduler().runForEntity(entity, report);
                else report.run();
            }, ticks);
        } catch (RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Cannot schedule performance profile", failure);
            task = PluginTask.NOOP;
        }
        if (task == PluginTask.NOOP) {
            manager.finishPerformanceProfile(session);
            send(sender, message(sender, "command.stats_profile_refused"));
            return;
        }
        send(sender, message(sender, "command.stats_feature_profile_started", Map.of(
                "ticks", ticks, "pots", currentWorldPots(sender), "feature", message(sender, "command.stats_feature_" + id))));
    }

    private void details(CommandSender sender, TickManager.PerformanceSnapshot snapshot, int page) {
        List<Component> rows = detailRows(sender, snapshot, plugin.scheduler().asyncSnapshot());
        if (plugin.getItemDisplayManager() instanceof ProxyItemDisplayManager proxy) {
            rows.addAll(proxy.displayStatistics(sender instanceof Player player ? player : null));
        }
        send(sender, message(sender, "command.stats_details_title", Map.of("state", message(sender, state(snapshot.state())))));
        sendPage(sender, rows, page, "/fd stats details ");
        if (sender instanceof Player) send(sender, button(sender, "command.open_stats", "/fd stats", false));
    }

    static List<Component> detailRows(CommandSender sender, TickManager.PerformanceSnapshot snapshot, AsyncSnapshot pool) {
        List<Component> rows = new ArrayList<>();
        rows.add(message(sender, "command.stats_capacity", Map.of("snapshot", snapshot.snapshotActiveBlocks(),
                "interval", snapshot.tickInterval(), "budget", snapshot.tickBudget())));
        rows.add(message(sender, "command.stats_async_totals", Map.of("submitted", pool.submitted(),
                "completed", pool.completed(), "inFlight", pool.inFlight())));
        var profile = snapshot.profile();
        if (snapshot.samples() > 0 || snapshot.elapsedNanos() > 0) {
            rows.add(message(sender, "command.stats_profile_overview", Map.of("samples", snapshot.samples(),
                    "elapsed", millis(snapshot.elapsedNanos()), "interval", snapshot.tickInterval(),
                    "budget", snapshot.tickBudget(), "sampling", message(sender, state(profile.state())))));
        }
        if (snapshot.samples() > 0) {
            rows.add(message(sender, "command.stats_dispatch", Map.of("avg", millis(snapshot.averageNanos()),
                    "max", millis(snapshot.maxNanos()), "last", millis(snapshot.lastNanos()),
                    "active", snapshot.lastActiveBlocks(), "processed", snapshot.lastProcessedBlocks())));
            var dispatch = profile.dispatch();
            if (dispatch.recentSamples() > 0) {
                rows.add(message(sender, "command.stats_dispatch_percentile", Map.of("recent", dispatch.recentSamples(), "p50", millis(dispatch.p50Nanos()),
                        "p95", millis(dispatch.p95Nanos()), "p99", millis(dispatch.p99Nanos()), "max", millis(dispatch.recentMaxNanos()))));
            }
        }
        var features = profile.features().entrySet();
        if (snapshot.samples() > 0 || !features.isEmpty()) rows.add(message(sender, "command.stats_features_note"));
        if (!features.isEmpty()) rows.add(message(sender, "command.stats_features_title",
                Map.of("elapsed", millis(snapshot.elapsedNanos()))));
        for (var entry : features) {
            var timing = entry.getValue();
            rows.add(message(sender, "command.stats_feature_line", Map.of(
                    "feature", message(sender, "command.stats_feature_" + entry.getKey()),
                    "calls", timing.calls(), "recent", timing.recentSamples(), "rate", String.format(Locale.ROOT, "%.1f", snapshot.elapsedNanos() <= 0 ? 0
                            : timing.calls() * 1_000_000_000.0 / snapshot.elapsedNanos()),
                    "total", millis(timing.totalNanos()), "avg", millis(timing.averageNanos()),
                    "p50", millis(timing.p50Nanos()), "p95", millis(timing.p95Nanos()),
                    "p99", millis(timing.p99Nanos()),
                    "max", millis(timing.maxNanos()))));
        }
        var tops = profile.hotspots();
        if (!tops.isEmpty()) rows.add(message(sender, "command.stats_hotspot_title", Map.of("count", tops.size())));
        int rank = 0;
        for (var pos : tops) {
            World world = Bukkit.getWorld(pos.worldId());
            rows.add(message(sender, "command.stats_hotspot_world_line", Map.of("rank", ++rank,
                    "world", world == null ? message(sender, "command.stats_na") : world.getName(),
                    "x", pos.x(), "y", pos.y(), "z", pos.z(), "time", millis(pos.totalNanos()))));
        }
        if (snapshot.omittedHotspotCalls() > 0) {
            rows.add(message(sender, "command.stats_hotspot_capped", Map.of("count", snapshot.omittedHotspotCalls())));
        }
        return rows;
    }

    private static String millis(double nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0);
    }
}
