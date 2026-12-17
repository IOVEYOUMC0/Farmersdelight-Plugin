package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import org.bukkit.entity.Player;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.random.RandomGenerator;

/** Only IDs survive between ticks. Level, registration and visibility are rechecked on the entity thread. */
final class BuffParticlePool {
    private final Set<String> ids = new CopyOnWriteArraySet<>();
    private final BuffParticleSettings settings;

    BuffParticlePool(BuffParticleSettings settings) {
        this.settings = settings;
    }

    boolean isEmpty() {
        return ids.isEmpty();
    }

    void add(String id) {
        ids.add(id);
    }

    int sample(Player player, RandomGenerator random) {
        int selected = -1;
        double probability = 0;
        int candidates = 0;
        for (String id : ids) {
            CustomBuff buff = CustomBuffRegistry.byId(id);
            try {
                if (buff != null && buff.isActive(player)) {
                    int level = Math.max(0, buff.level(player));
                    int color = settings.color(buff, level);
                    double chance = color >= 0 ? settings.chance(buff, level) : 0;
                    if (chance > 0) {
                        // Reservoir sampling keeps the packet budget independent of the number of buffs.
                        if (random.nextInt(++candidates) == 0) {
                            selected = color;
                            probability = chance;
                        }
                        continue;
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // A failed reporter can rejoin on the next state sync.
            }
            ids.remove(id);
        }
        return selected >= 0 && random.nextDouble() < probability ? selected : -1;
    }
}
