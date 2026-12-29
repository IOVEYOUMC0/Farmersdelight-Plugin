package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.api.util.ShutdownBudget;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.Plugin;

/** A single writer survives config reloads so that a disabled source can drain before reuse. */
public final class StatisticsLifecycle implements AutoCloseable {
    private StatisticsService writer;
    private StatisticsService closingWriter;
    private int interval;
    private boolean closed;

    public synchronized void reload(ConfigurationSection config, Plugin plugin) {
        reload(config, plugin, plugin instanceof com.huidu.farmersdelight.FarmersDelightPlugin fd
                && fd.getConfigBoolean(false, "food-collection.enabled")
                && fd.getConfigBoolean(true, "food-collection.track-consumption"));
    }

    synchronized void reload(ConfigurationSection config, Plugin plugin, boolean tasting) {
        if (closed) return;
        if (!config.isBoolean("enabled") || !config.isInt("flush-interval-seconds")) {
            I18n.logWarning("statistics.invalid_config");
            return;
        }
        int seconds = config.getInt("flush-interval-seconds");
        if (seconds < 1 || seconds > 3600) {
            I18n.logWarning("statistics.invalid_config");
            return;
        }
        boolean all = config.getBoolean("enabled");
        if (!all && !tasting) {
            if (GameplayCounters.enabled() || TasteHistory.enabled()) {
                TasteHistory.configure(null);
                GameplayCounters.configure(null);
                if (writer != null) writer.pause(interval);
                interval = 0;
            }
            return;
        }
        if (writer == null) {
            writer = new StatisticsService(plugin.getDataFolder().toPath().resolve("statistics.db"),
                    seconds, plugin.getLogger(), I18n::formatConsole);
        } else if (seconds != interval) {
            writer.setFlushSeconds(seconds);
        }
        interval = seconds;
        GameplayCounters.configure(all ? writer : null);
        TasteHistory.configure(tasting ? writer : null);
    }

    /** Stops new increments and starts draining SQLite while the remaining shutdown steps run. */
    public void beginShutdown() {
        StatisticsService retiring;
        synchronized (this) {
            if (closed) return;
            closed = true;
            TasteHistory.configure(null);
            GameplayCounters.configure(null);
            FarmersDelightStatistics.get().unregisterAll(null);
            retiring = writer;
            writer = null;
            closingWriter = retiring;
            if (retiring != null) retiring.beginClose();
        }
    }

    /** Waits for the final SQLite drain using only the time left after other plugin saves. */
    public void finishShutdown(ShutdownBudget budget) {
        beginShutdown();
        StatisticsService retiring;
        synchronized (this) {
            retiring = closingWriter;
            closingWriter = null;
        }
        if (retiring != null) {
            retiring.awaitClose(budget == null ? 0L : budget.remainingMillis());
        }
    }

    @Override
    public void close() {
        beginShutdown();
        StatisticsService retiring;
        synchronized (this) {
            retiring = closingWriter;
            closingWriter = null;
        }
        if (retiring != null) retiring.awaitClose(10_000L);
    }
}
