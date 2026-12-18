package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.api.event.FarmersDelightBuffChangeEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightMealConsumedEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.event.ProfessionCookingExperienceEvent;
import com.huidu.farmersdelight.api.statistics.FarmersDelightStatistics;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.PluginDisableEvent;

public final class StatisticsListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var service = GameplayCounters.service();
        if (service != null) service.rememberName(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisable(PluginDisableEvent event) {
        FarmersDelightStatistics.get().unregisterAll(event.getPlugin());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMeal(FarmersDelightMealConsumedEvent event) {
        GameplayCounters.record(event.getPlayerId(), "farmersdelight:food_consumed", event.getItemId(), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBuff(FarmersDelightBuffChangeEvent event) {
        if (event.isGained() && !event.isRestored()) {
            GameplayCounters.record(event.getPlayerId(), "farmersdelight:buff_gained", event.getBuffId(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDiscovery(FarmersDelightRecipeDiscoveryEvent event) {
        if (event.getAction() == FarmersDelightRecipeDiscoveryEvent.Action.UNLOCK
                && event.getSource() == FarmersDelightRecipeDiscoveryEvent.Source.OBTAIN) {
            GameplayCounters.record(event.getPlayerId(), "farmersdelight:recipes_unlocked", event.getTypeId(), 1);
        }
    }

    // Recipe base XP in thousandths, independent of skill-provider multipliers and orb rounding.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onExperience(ProfessionCookingExperienceEvent event) {
        float xp = event.getBaseExperience();
        if (Float.isFinite(xp) && xp > 0) {
            GameplayCounters.record(event.getPlayerId(), "farmersdelight:cooking_xp_milli",
                    event.getSource(), Math.round(xp * 1000.0));
        }
    }
}
