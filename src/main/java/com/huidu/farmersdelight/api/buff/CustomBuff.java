package com.huidu.farmersdelight.api.buff;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.ApiStatus;

@ApiStatus.OverrideOnly
public interface CustomBuff {

    String id();

    boolean isActive(Player player);

    void remove(Player player);

    default boolean apply(Player player, int level, int durationSeconds) {
        return false;
    }

    default boolean isLowPriority() {
        return false;
    }

    /**
     * Whether content functions restricted to harmful effects may select this buff. A buff that only helps the
     * player leaves this false, which is the default.
     */
    default boolean isHarmful() {
        return false;
    }

    default int level(Player player) {
        return isActive(player) ? 1 : 0;
    }

    default int remainingSeconds(Player player) {
        return 0;
    }

    default String nameKey() {
        return "";
    }

    default BuffDisplaySettings display() {
        return BuffDisplaySettings.DEFAULT;
    }

    /** RGB for the icon HUD meter, or -1 to use the shared palette. */
    default int effectColor() {
        return -1;
    }

    /** RGB of the ambient potion particle at the current level, or -1 to suppress it. */
    default int particleColor(int level) {
        return -1;
    }

    /** Probability from 0 to 1 after this buff wins the player's single particle slot. */
    default double particleChance(int level) {
        return 1.0;
    }

    default void saveState(Player player) {
    }

    default void restoreState(Player player) {
    }
}
