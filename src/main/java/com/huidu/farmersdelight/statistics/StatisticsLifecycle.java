package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.Plugin;

/** A single writer survives config reloads so that a disabled source can drain before reuse. */
public final class StatisticsLifecycle implements AutoCloseable {
    private StatisticsService writer;
    private int interval;
    private boolean closed;

    public synchronized void reload(ConfigurationSection config, Plugin plugin) {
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
        if (!config.getBoolean("enabled")) {
            if (GameplayCounters.enabled()) {
                GameplayCounters.configure(null);
                if (writer != null) writer.flushAsync();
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
        GameplayCounters.configure(writer);
    }

    @Override
    public void close() {
        StatisticsService retiring;
        synchronized (this) {
            if (closed) return;
            closed = true;
            GameplayCounters.configure(null);
            FarmersDelightStatistics.get().unregisterAll(null);
            retiring = writer;
            writer = null;
        }
        if (retiring != null) retiring.close();
    }
}
