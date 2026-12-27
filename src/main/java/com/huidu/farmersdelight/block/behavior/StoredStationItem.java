package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.api.util.WarningThrottle;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.BlockPosKey;
import net.momirealms.craftengine.libraries.nbt.Tag;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;

import java.util.function.BiFunction;

/** Shared inventory decoding and rate-limited diagnostics for persistent workstations. */
final class StoredStationItem {
    private StoredStationItem() {}

    private static final WarningThrottle LOCKED_INVENTORIES = new WarningThrottle();

    static void warnLockedInventory(String station, World world, BlockPosKey pos,
                                    int version, RuntimeException failure) {
        String name = world == null ? "?" : world.getName();
        if (LOCKED_INVENTORIES.allow(station, name)) {
            I18n.logWarning("station_inventory_locked", "station", station, "world", name, "pos", pos,
                    "version", version, "error", failure.toString());
        }
    }

    /** A present tag must decode into a real stack. Data fixers may mutate their input. */
    static ItemStack requireStoredItem(Tag tag, int version,
                                       BiFunction<Tag, Integer, ItemStack> decoder) {
        ItemStack stack = decoder.apply(tag.copy(), version);
        if (stack == null || stack.isEmpty() || stack.getType().isAir()) {
            throw new IllegalArgumentException("unreadable item");
        }
        return stack;
    }
}
