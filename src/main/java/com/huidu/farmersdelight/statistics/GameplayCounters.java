package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.PluginAccess;
import com.huidu.farmersdelight.api.event.StatisticChangeEvent;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.api.util.WarningThrottle;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.Bukkit;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Called after settlement on the owning thread. Only IDs and amounts enter the async service. */
public final class GameplayCounters {
    private static final WarningThrottle WARNINGS = new WarningThrottle();
    private static final Pattern ID = Pattern.compile("[a-z0-9._/-]+(?::[a-z0-9._/-]+)?");
    // The writer survives a disable/enable cycle. Session identity invalidates old callbacks.
    private record Session(StatisticsService writer, Executor scheduler, Consumer<StatisticChangeEvent> publish) {}
    private static volatile Session current;

    private GameplayCounters() {}

    static void configure(@Nullable StatisticsService service) {
        if (service == service()) return;
        configure(service, task -> {
            var plugin = PluginAccess.pluginOrNull();
            var scheduler = plugin == null ? null : plugin.schedulerOrNull();
            if (scheduler != null) scheduler.runLater(task, 1L);
        }, event -> {
            if (PluginAccess.isAvailable()) Bukkit.getPluginManager().callEvent(event);
        });
    }

    static void configure(@Nullable StatisticsService service, Executor scheduler, Consumer<StatisticChangeEvent> publish) {
        current = service == null ? null : new Session(service, scheduler, publish);
    }

    public static @Nullable StatisticsService service() {
        Session session = current;
        return session == null ? null : session.writer;
    }

    public static boolean enabled() { return current != null; }

    public static boolean delivered(@Nullable Item item) {
        try {
            return enabled() && item != null && item.isValid();
        } catch (RuntimeException | LinkageError failure) {
            warn(failure);
            return false;
        }
    }

    public static void record(@Nullable UUID player, String key, long amount) {
        record(player, key, "", amount);
    }

    static void record(@Nullable UUID player, String key, @Nullable String detail, long amount) {
        Session session = current;
        if (session == null || amount <= 0) return;
        try {
            String normalized = detail == null || detail.isEmpty() || detail.length() > 256 || !ID.matcher(detail).matches()
                    ? "" : detail;
            if (session.writer.record(player, key, normalized, amount) && current == session) {
                notifyAccepted(session.writer, player, key, normalized, amount);
            }
        } catch (RuntimeException | LinkageError failure) {
            warn(failure);
        }
    }

    /** Call only after accepting the increment and releasing the registration and writer locks. */
    public static void notifyAccepted(StatisticsService service, @Nullable UUID player,
                                      String key, String detail, long amount) {
        Session session = current;
        if (session == null || session.writer != service) return;
        try {
            if (StatisticChangeEvent.getHandlerList().getRegisteredListeners().length == 0) return;
            session.scheduler.execute(() -> {
                if (current != session) return;
                try {
                    session.publish.accept(new StatisticChangeEvent(player, key, detail, amount));
                } catch (RuntimeException | LinkageError failure) {
                    warn(failure);
                }
            });
        } catch (RuntimeException | LinkageError failure) {
            warn(failure);
        }
    }

    public static void recordItem(@Nullable UUID player, String key, @Nullable ItemStack item) {
        if (!enabled() || item == null) return;
        int amount;
        try {
            amount = item.getAmount();
        } catch (RuntimeException | LinkageError failure) {
            warn(failure);
            return;
        }
        String id = null;
        try {
            if (Bukkit.getServer() != null) id = FarmersDelightItems.idOf(item);
        } catch (RuntimeException | LinkageError failure) {
            warn(failure);
        }
        record(player, key, id, amount);
    }

    private static void warn(Throwable failure) {
        if (WARNINGS.allow("statistics", "")) {
            I18n.logWarning("statistics.record_failed", "error", failure.getClass().getSimpleName());
        }
    }
}
