package com.huidu.farmersdelight.compat;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.FarmersDelightWarmupEvent;
import com.huidu.farmersdelight.api.util.WarningThrottle;
import com.huidu.farmersdelight.block.behavior.SeasonCropBehavior;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Only the global task calls the calendar plugin. Region ticks read a single immutable snapshot. */
public final class CropSeasons implements Listener {
    private static final List<String> PRIORITY = List.of(SeasonProvider.REALISTIC, SeasonProvider.ADVANCED);
    private final WarningThrottle warnings = new WarningThrottle();
    private volatile Map<UUID, String> snapshot = Map.of();
    private FarmersDelightPlugin owner;
    private PluginTask task;
    private boolean requested;
    private final Set<Plugin> incompatible = new HashSet<>();
    private Plugin source;
    private SeasonProvider provider;

    // CE can parse a pack on a loading thread either before or after FD enables.
    public synchronized void request() {
        requested = true;
        scheduleIfNeeded();
    }

    public synchronized void start(FarmersDelightPlugin plugin) {
        owner = plugin;
        scheduleIfNeeded();
    }

    // Run once after the complete CE registry is published, never against a partial reload.
    @EventHandler
    public synchronized void onWarmup(FarmersDelightWarmupEvent event) {
        if (!requested || owner == null) return;
        boolean needed = CraftEngineBlocks.loadedBlocks().values().stream()
                .anyMatch(block -> SeasonCropBehavior.usesCalendar(block.defaultState()));
        if (!needed) stopPolling();
    }

    private void scheduleIfNeeded() {
        if (requested && owner != null && task == null) {
            task = owner.scheduler().runRepeating(this::refresh, 1, 100);
        }
    }

    public @Nullable String seasonOf(World world) {
        return snapshot.get(world.getUID());
    }

    private synchronized void refresh() {
        if (!requested || owner == null || !owner.isEnabled()) return;
        var server = owner.getServer();
        for (String name : PRIORITY) {
            Plugin plugin = server.getPluginManager().getPlugin(name);
            if (plugin == null || !plugin.isEnabled() || incompatible.contains(plugin)) continue;
            if (source != plugin) {
                try {
                    provider = SeasonProvider.bind(plugin);
                    source = plugin;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    incompatible.add(plugin);
                    warn(name, failure);
                    continue;
                }
            }
            update(provider, server.getWorlds(), name);
            return;
        }
        invalidate();
    }

    void update(SeasonProvider calendar, List<World> worlds, String name) {
        Map<UUID, String> next = new HashMap<>();
        for (World world : worlds) {
            try {
                String season = calendar.read(world);
                if (season != null) next.put(world.getUID(), season);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                warn(name, failure);
            }
        }
        snapshot = Map.copyOf(next);
    }

    private void warn(String name, Throwable failure) {
        if (warnings.allow(name, "season_crop")) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            I18n.logWarning("plugin.season_read_failed", "provider", name, "error", cause.toString());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public synchronized void onUnload(WorldUnloadEvent event) {
        UUID id = event.getWorld().getUID();
        if (snapshot.containsKey(id)) {
            var remaining = new HashMap<>(snapshot);
            remaining.remove(id);
            snapshot = Map.copyOf(remaining);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public synchronized void onDisable(PluginDisableEvent event) {
        incompatible.remove(event.getPlugin());
        if (event.getPlugin() == source) invalidate();
    }

    private void invalidate() {
        snapshot = Map.of();
        source = null;
        provider = null;
    }

    public synchronized void stop() {
        owner = null;
        stopPolling();
    }

    private void stopPolling() {
        requested = false;
        incompatible.clear();
        invalidate();
        if (task != null) task.cancel();
        task = null;
    }
}
