package com.huidu.farmersdelight.util.compat;

import net.momirealms.customfishing.api.BukkitCustomFishingPlugin;
import net.momirealms.customfishing.api.event.CustomFishingReloadEvent;
import net.momirealms.customfishing.api.mechanic.context.Context;
import org.bukkit.Bukkit;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** CustomFishing exposes a live item registry. Matching only reads a published snapshot. */
record CustomFishingItems(Collection<String> ids, BooleanSupplier enabled, Function<String, ItemStack> builder) {
    static final String SOURCE = "customfishing";

    CustomFishingItems {
        ids = Set.copyOf(ids);
    }

    static CustomFishingItems connect() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("CustomFishing");
        if (plugin == null || !plugin.isEnabled()) return null;
        var api = BukkitCustomFishingPlugin.getInstance();
        if (api.getBootstrap() != plugin) return null;
        var items = api.getItemManager();
        // The registry is populated on a scheduled task after enable. An empty lookup must be retried.
        if (items == null) return null;
        Collection<String> registered = items.getItemIDs();
        if (registered.isEmpty()) return null;
        return new CustomFishingItems(registered, plugin::isEnabled,
                id -> items.buildAny(Context.player(null), providerKey(id)));
    }

    static String providerKey(String id) {
        // CustomFishing:TYPE:ID consumes the type segment. Keep any colon inside the actual ID.
        return (id.indexOf(':') < 0 ? "CustomFishing:" : "CustomFishing:item:") + id;
    }

    static boolean watch(Plugin owner, Runnable refresh) {
        var manager = Bukkit.getPluginManager();
        Plugin plugin = manager.getPlugin("CustomFishing");
        if (plugin == null) return false;
        // Register only when installed. Bukkit scans normal listener method signatures even without CF.
        manager.registerEvent(CustomFishingReloadEvent.class, new Listener() {}, EventPriority.MONITOR,
                (listener, event) -> {
                    if (event instanceof CustomFishingReloadEvent reload
                            && reload.getPluginInstance().getBootstrap() == plugin) refresh.run();
                }, owner);
        return true;
    }

    boolean accepts(String id) {
        return !id.isBlank() && ids.contains(id) && enabled.getAsBoolean();
    }

    ItemStack build(String id) {
        return accepts(id) ? builder.apply(id) : null;
    }
}
