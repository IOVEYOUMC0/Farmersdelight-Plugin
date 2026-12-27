package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;

import java.util.HashMap;
import java.util.Map;

/** Resolves clicks against the recipes actually drawn for this viewer. */
public final class RecipePage {
    private final Map<Integer, String> slots = new HashMap<>();

    private int generation;

    public boolean begin(FarmersDelightPlugin plugin, Player viewer, InventoryHolder owner, Runnable refresh) {
        clear();
        if (plugin == null || viewer == null || plugin.getRecipeDiscoveryManager() == null) return true;
        var load = plugin.getRecipeDiscoveryManager().pendingView(viewer.getUniqueId());
        if (load == null) return true;
        int expected = generation;
        viewer.sendActionBar(I18n.getComponent("gui.recipe.discovery_loading", viewer));
        load.thenAccept(success -> {
            if (!plugin.isEnabled()) return;
            plugin.scheduler().runLaterForEntity(viewer, () -> {
                if (generation != expected || !viewer.isOnline()
                        || PerformanceProbe.holder(viewer.getOpenInventory().getTopInventory()) != owner) return;
                if (success) refresh.run();
                else viewer.sendMessage(I18n.getComponent("gui.recipe.discovery_failed", viewer));
            }, 1L);
        });
        return false;
    }

    public void clear() {
        generation++;
        slots.clear();
    }

    public void bind(int slot, String id) {
        slots.put(slot, id);
    }

    public boolean matches(int slot, String id) {
        return id != null && id.equals(slots.get(slot));
    }
}
