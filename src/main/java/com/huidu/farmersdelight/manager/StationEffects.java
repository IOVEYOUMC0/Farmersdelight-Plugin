package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Additional per-viewer admission after chunk tracking, ownership and station distance checks. */
public final class StationEffects implements Listener {
    public enum SoundGroup { POT, FRY, CRACKLE }
    record Limits(double maximum, double far, int divisor, int particles, int stations, int soundTicks) {
        static Limits read(ConfigurationSection root) {
            if (!root.getBoolean("station-effects.enabled", false)) return null;
            int range = Math.clamp(root.getLong("station-effects.max-distance", 32), 1, 128);
            int far = Math.clamp(root.getLong("station-effects.far-distance", 16), 0, range);
            return new Limits(range * range, far * far,
                    Math.clamp(root.getLong("station-effects.far-divisor", 3), 1, 64),
                    Math.clamp(root.getLong("station-effects.particles-per-tick", 48), 0, 4096),
                    Math.clamp(root.getLong("station-effects.stations-per-tick", 16), 0, 256),
                    Math.clamp(root.getLong("station-effects.sound-interval", 8), 0, 200));
        }
    }

    // At most one viewer-owned frame per online player. No World, Player or Chunk references.
    static final class Frame {
        private final long[] positions;
        private final long[] sounds = new long[SoundGroup.values().length];
        // Smoke and sounds may be emitted in a fixed order. A single counter could silence one forever.
        private final int[] farSequence = new int[sounds.length + 1];
        private int played;
        private long tick = Long.MIN_VALUE;
        private int count;
        private int used;

        Frame(int stations) {
            positions = new long[stations];
        }

        boolean allow(Limits limits, long time, double distanceSquared, long position, int particles, SoundGroup sound) {
            if (!(distanceSquared >= 0 && distanceSquared <= limits.maximum()) || particles < 0
                    || particles > limits.particles() || particles == 0 && sound == null) return false;
            if (time != tick) {
                // The viewer's tick counter may restart on respawn or wrap at the signed integer limit.
                if (time < tick) {
                    played = 0;
                    java.util.Arrays.fill(farSequence, 0);
                }
                tick = time;
                count = used = 0;
            }
            int channel = sound == null ? sounds.length : sound.ordinal();
            if (distanceSquared > limits.far()) {
                int phase = farSequence[channel];
                farSequence[channel] = phase + 1 >= limits.divisor() ? 0 : phase + 1;
                if (phase != 0) return false;
            }
            if (particles > limits.particles() - used) return false;
            if (sound != null && (played & (1 << channel)) != 0
                    && Long.compareUnsigned(time - sounds[channel], limits.soundTicks()) < 0) return false;
            int i = 0;
            while (i < count && positions[i] != position) i++;
            if (i == count) {
                if (count == positions.length) return false;
                positions[count++] = position;
            }
            used += particles;
            if (sound != null) {
                sounds[channel] = time;
                played |= 1 << channel;
            }
            return true;
        }
    }

    private record Session(Limits limits, Map<UUID, Frame> frames) {}
    private volatile Session session;

    public void reload(FarmersDelightPlugin plugin) {
        close();
        Limits limits = Limits.read(plugin.getConfig());
        if (limits == null) return;
        session = new Session(limits, new ConcurrentHashMap<>());
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void close() {
        if (session == null) return;
        session = null;
        HandlerList.unregisterAll(this);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        var active = session;
        if (active != null) active.frames().remove(event.getPlayer().getUniqueId());
    }

    public Consumer<Player> filter(Location center, int cost, SoundGroup sound, Consumer<Player> packet) {
        Session active = session;
        if (active == null) return packet;
        double x = center.getX(), y = center.getY(), z = center.getZ();
        long position = org.bukkit.util.NumberConversions.floor(x) & 0x3ffffffL;
        position = position << 26 | (org.bukkit.util.NumberConversions.floor(z) & 0x3ffffffL);
        long block = position << 12 | (org.bukkit.util.NumberConversions.floor(y) & 4095L);
        return player -> {
            if (session != active || !player.isOnline()) return;
            double dx = x - player.getX(), dy = y - player.getY(), dz = z - player.getZ();
            var frame = active.frames().computeIfAbsent(player.getUniqueId(), id -> new Frame(active.limits.stations));
            if (frame.allow(active.limits, player.getTicksLived(), dx * dx + dy * dy + dz * dz, block, cost, sound)) {
                packet.accept(player);
            }
        };
    }
}
