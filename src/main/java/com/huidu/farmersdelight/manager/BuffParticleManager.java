package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** One entity clock per player with visible effects. Replacing the manager invalidates queued callbacks. */
public final class BuffParticleManager {
    private static volatile BuffParticleManager active;
    private final FarmersDelightPlugin plugin;
    private final BuffParticleSettings settings;
    private final Map<UUID, Emitter> players = new ConcurrentHashMap<>();

    BuffParticleManager(FarmersDelightPlugin plugin, BuffParticleSettings settings) {
        this.plugin = plugin;
        this.settings = settings;
    }

    void start() {
        active = this;
        for (Player player : Bukkit.getOnlinePlayers()) {
            plugin.scheduler().runForEntity(player, () -> {
                if (!current(player)) return;
                for (CustomBuff buff : CustomBuffRegistry.all()) {
                    observe(player, buff, -1);
                }
            });
        }
    }

    void stop() {
        if (active == this) active = null;
        players.values().forEach(Emitter::cancel);
        players.clear();
    }

    public static void sync(Player player, CustomBuff buff, int level) {
        BuffParticleManager manager = active;
        if (manager == null || buff == null || !CustomBuffRegistry.isSystemEnabled()) return;
        if (Bukkit.isOwnedByCurrentRegion(player)) {
            manager.observe(player, buff, level);
        } else {
            manager.plugin.scheduler().runForEntity(player, () -> manager.observe(player, buff, -1));
        }
    }

    public static void forget(Player player) {
        BuffParticleManager manager = active;
        if (manager == null) return;
        Emitter emitter = manager.players.get(player.getUniqueId());
        if (emitter != null && emitter.player == player) emitter.cancel();
    }

    private boolean current(Player player) {
        return active == this && CustomBuffRegistry.isSystemEnabled()
                && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    private void observe(Player player, CustomBuff buff, int reportedLevel) {
        try {
            if (!current(player) || CustomBuffRegistry.byId(buff.id()) != buff) return;
            if (reportedLevel <= 0 && !buff.isActive(player)) return;
            int level = reportedLevel < 0 ? Math.max(0, buff.level(player)) : reportedLevel;
            if (settings.color(buff, level) < 0 || settings.chance(buff, level) <= 0) return;
            UUID id = player.getUniqueId();
            Emitter emitter = players.get(id);
            if (emitter != null && emitter.player == player) {
                emitter.pool.add(buff.id());
                return;
            }
            if (emitter != null) emitter.cancel();
            Emitter next = new Emitter(player, id);
            next.pool.add(buff.id());
            players.put(id, next);
            next.schedule();
        } catch (RuntimeException | LinkageError ignored) {
            // A failed visual reporter must not interrupt gameplay or other buffs.
        }
    }

    private final class Emitter {
        private final Player player;
        private final UUID id;
        private final BuffParticlePool pool = new BuffParticlePool(settings);
        private volatile ScheduledTask task;

        Emitter(Player player, UUID id) {
            this.player = player;
            this.id = id;
        }

        void schedule() {
            int interval = settings.interval();
            try {
                task = player.getScheduler().runAtFixedRate(plugin, ignored -> tick(),
                        () -> players.remove(id, this), ThreadLocalRandom.current().nextInt(interval) + 1L, interval);
            } finally {
                if (task == null || active != BuffParticleManager.this || players.get(id) != this) cancel();
            }
        }

        void cancel() {
            players.remove(id, this);
            if (task != null) task.cancel();
        }

        void tick() {
            if (!current(player) || players.get(id) != this) {
                cancel();
                return;
            }
            int color = pool.sample(player, ThreadLocalRandom.current());
            if (pool.isEmpty()) {
                cancel();
            } else if (color >= 0 && active == BuffParticleManager.this && players.get(id) == this
                    && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
                    && !(settings.hideWhenInvisible() && player.isInvisible())) {
                send(player, color);
            }
        }
    }

    private static void send(Player player, int color) {
        Location loc = player.getLocation();
        var viewers = player.getTrackedBy();
        var receivers = new ArrayList<Player>(viewers.size() + 1);
        receivers.add(player);
        for (Player viewer : viewers) {
            if (viewer != player && Bukkit.isOwnedByCurrentRegion(viewer)) receivers.add(viewer);
        }
        // An explicit audience avoids a world-wide player scan. Paper checks visibility against the sender.
        var random = ThreadLocalRandom.current();
        double width = player.getWidth();
        player.getWorld().spawnParticle(Particle.ENTITY_EFFECT, receivers, player,
                loc.getX() + (random.nextDouble() - 0.5) * width,
                loc.getY() + random.nextDouble() * player.getHeight(),
                loc.getZ() + (random.nextDouble() - 0.5) * width,
                1, 0, 0, 0, 0, Color.fromRGB(color), false);
    }
}
