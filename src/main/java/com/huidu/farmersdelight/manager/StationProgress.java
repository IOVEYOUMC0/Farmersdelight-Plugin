package com.huidu.farmersdelight.manager;

import org.bukkit.inventory.ItemStack;

/** Local to a single player/region query. Never contains the stored input stack. */
public record StationProgress(ItemStack result, int elapsed, int duration, Boolean heated) {
    public int percent() {
        return duration <= 0 ? 0 : Math.clamp(100L * elapsed / duration, 0, 100);
    }

    public long remainingSeconds() {
        if (duration <= 0) return 0;
        return Math.ceilDiv((long) duration - Math.clamp(elapsed, 0, duration), 20);
    }
}
