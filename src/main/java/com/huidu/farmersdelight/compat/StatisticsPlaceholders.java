package com.huidu.farmersdelight.compat;

import com.huidu.farmersdelight.api.statistics.FarmersDelightRuntimeStats;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.statistics.GameplayCounters;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/** Non-blocking. Never look up players by name or touch a live world from a PAPI request. */
final class StatisticsPlaceholders {
    private StatisticsPlaceholders() {}

    static @Nullable String resolve(@Nullable OfflinePlayer player, String key) {
        if (key.startsWith("runtime_")) {
            var overview = FarmersDelightRuntimeStats.overview().orElse(null);
            if (overview == null) return "-";
            return switch (key) {
                case "runtime_active_blocks" -> Integer.toString(overview.activeBlocks());
                case "runtime_async_running" -> Long.toString(overview.async().running());
                case "runtime_async_queued" -> Integer.toString(overview.async().queued());
                case "runtime_async_rejected" -> Long.toString(overview.async().rejected());
                case "runtime_profile" -> overview.state().name().toLowerCase(Locale.ROOT);
                default -> null;
            };
        }

        var stats = FarmersDelightStatistics.get();
        if ("stats_enabled".equals(key)) return stats.enabled() ? "1" : "0";
        if ("stats_ready".equals(key)) return stats.ready() ? "1" : "0";
        boolean global = key.startsWith("stats_global_");
        boolean top = key.startsWith("stats_top_");
        if (!global && !top && !key.startsWith("stats_player_")) return null;
        if (!stats.enabled() || !global && !top && player == null || key.length() > 400) return "-";
        int rank = 0;
        boolean name = false;
        String query;
        if (top) {
            int start = "stats_top_".length();
            int end = key.indexOf('_', start);
            if (end <= start || end > start + 3) return "-";
            for (int i = start; i < end; i++) {
                char digit = key.charAt(i);
                if (digit < '0' || digit > '9') return "-";
                rank = rank * 10 + digit - '0';
            }
            if (rank < 1 || rank > 100) return "-";
            name = key.startsWith("_name_", end);
            if (!name && !key.startsWith("_value_", end)) return "-";
            query = key.substring(end + (name ? 6 : 7));
        } else {
            query = key.substring("stats_global_".length());
        }
        int separator = query.indexOf('|');
        String metric = separator < 0 ? query : query.substring(0, separator);
        String detail = separator < 0 ? "" : query.substring(separator + 1);
        if (metric.isEmpty() || separator >= 0 && detail.isEmpty()) return "-";
        if (metric.indexOf(':') < 0) metric = "farmersdelight:" + metric;
        if (top) {
            var rows = stats.cachedTop(metric, detail);
            if (rank > rows.size()) return "-";
            for (var row : rows.entrySet()) {
                if (--rank != 0) continue;
                if (!name) return Long.toString(row.getValue());
                var service = GameplayCounters.service();
                String known = service == null ? null : service.knownName(row.getKey());
                return known == null ? "-" : known;
            }
            return "-";
        }
        var value = global ? stats.getGlobal(metric, detail) : stats.get(player.getUniqueId(), metric, detail);
        return value.isEmpty() ? "-" : Long.toString(value.getAsLong());
    }
}
