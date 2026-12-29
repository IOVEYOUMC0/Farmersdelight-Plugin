package com.huidu.farmersdelight.listener;

import com.huidu.farmersdelight.api.addon.FarmersDelightAddons;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.recipe.IngredientProtection;
import com.huidu.farmersdelight.api.rule.CropRules;
import com.huidu.farmersdelight.api.rule.RecipeConditions;
import com.huidu.farmersdelight.api.rule.StationRules;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;

public final class AddonLifecycleListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisable(PluginDisableEvent event) {
        FarmersDelightAddons.unregister(event.getPlugin());
        FoodRegistry.unregister(event.getPlugin());
        IngredientProtection.unregister(event.getPlugin());
        StationRules.unregister(event.getPlugin());
        CropRules.unregister(event.getPlugin());
        RecipeConditions.unregister(event.getPlugin());
        FarmersDelightStatistics.get().unregisterAll(event.getPlugin());
    }
}
