package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/** One page of background-only controls. No callbacks, recipes or icons are shared by viewers. */
public final class RecipeActions {
    private record Button(String action, int slot, Material icon) {}
    private static final List<Button> MENU = List.of(new Button("collection", 20, Material.BOOK),
            new Button("effects", 24, Material.POTION));
    private static final List<Button> DETAIL = List.of(new Button("share", 1, Material.PAPER),
            new Button("track", 2, Material.COMPASS), new Button("plan", 3, Material.WRITABLE_BOOK));
    private final Map<Integer, String> buttons = new HashMap<>();
    private JumpTarget target;
    private long revision;

    public void draw(FarmersDelightPlugin plugin, Player player, Inventory top, IntPredicate background, JumpTarget recipe) {
        buttons.clear();
        if (plugin == null || player == null || plugin.getRecipeDiscoveryManager() == null) return;
        target = recipe;
        revision = plugin.getRecipeDiscoveryManager().revision();
        if (recipe != null && !RecipeAccess.canView(player, recipe)) return;
        var config = plugin.getRecipeViewGuiSection();
        for (var button : recipe == null ? MENU : DETAIL) {
            String key = button.action();
            if (recipe != null && !RecipeAccess.supportsType(key, recipe.typeId())) continue;
            int slot = config == null ? button.slot() : config.getInt("actions." + key, button.slot());
            if (slot < 0 || slot >= top.getSize() || buttons.containsKey(slot) || !background.test(slot)
                    || !allowed(plugin, player, key)) continue;
            ItemStack icon = new ItemStack(button.icon());
            icon.editMeta(meta -> meta.displayName(I18n.getComponent("links." + key, player)));
            top.setItem(slot, icon);
            buttons.put(slot, key);
        }
    }

    private static boolean allowed(FarmersDelightPlugin plugin, Player player, String action) {
        if (!player.hasPermission("farmersdelight.command")) return false;
        return switch (action) {
            case "collection" -> plugin.foodInformation().collectionEnabled() && player.hasPermission("farmersdelight.command.collection");
            case "effects" -> plugin.foodInformation().effectsEnabled() && player.hasPermission("farmersdelight.command.effects");
            default -> plugin.recipeLinks().enabled(player, action);
        };
    }

    public boolean click(FarmersDelightPlugin plugin, Player player, Inventory top, int slot) {
        String action = buttons.get(slot);
        if (action == null) return false;
        JumpTarget recipe = target;
        long drawn = revision;
        plugin.scheduler().runLaterForEntity(player, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory() != top
                    || !allowed(plugin, player, action)) return;
            if (drawn != plugin.getRecipeDiscoveryManager().revision()
                    || recipe != null && !RecipeAccess.canView(player, recipe)) {
                player.sendMessage(I18n.getComponent("links.unavailable", player));
                return;
            }
            switch (action) {
                case "effects" -> plugin.foodInformation().effects(player);
                case "collection" -> plugin.foodInformation().collection(player);
                case "track" -> plugin.recipePlanning().track(player, recipe);
                case "plan" -> plugin.recipePlanning().plan(player, recipe, 1);
                case "share" -> {
                    player.closeInventory();
                    plugin.recipeLinks().share(player, recipe, null);
                }
            }
        }, 1);
        return true;
    }
}
