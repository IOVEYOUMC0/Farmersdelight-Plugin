package com.huidu.farmersdelight.listener;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.FarmersDelightProduceEvent;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

import java.util.UUID;

public class RecipeDiscoveryListener implements Listener {

    private final FarmersDelightPlugin plugin;

    public RecipeDiscoveryListener(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager != null) manager.join(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager != null) manager.quit(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        // Both gates before resolving an item id: with the obtain trigger off, onObtain would drop the id
        // on the floor, and this runs for every item every player picks up.
        if (manager == null || !manager.isEnabled() || !manager.isUnlockOnObtain()) {
            return;
        }
        ItemStack stack = event.getItem().getItemStack();
        manager.onObtain(player, stack);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventorySlotChange(PlayerInventorySlotChangeEvent event) {
        // CraftEngine suppresses vanilla criteria for custom stacks. Recipe discovery uses their custom IDs.
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager != null && manager.isEnabled() && manager.isUnlockOnObtain()) {
            manager.onInventoryChange(event.getPlayer(), event.getNewItemStack());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProduce(FarmersDelightProduceEvent event) {
        // A null player id means automated extraction (hopper, addon logic): nobody to unlock for.
        UUID playerId = event.getPlayerId();
        if (playerId == null) {
            return;
        }
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager == null || !manager.isEnabled() || !manager.isUnlockOnObtain()) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }
        ItemStack result = event.getResult();
        if (result == null) {
            return;
        }
        // A station may fire this event while holding its own per-block lock (BrewinAndChewin's keg pours inside
        // its per-keg monitor). Only the cheap gates above run on the firing thread; the rest is handed to the
        // player's own scheduler so no foreign lock is held and third-party listeners stay off it.
        player.getScheduler().run(plugin, task -> manager.onObtain(player, result), null);
    }
}
