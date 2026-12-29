package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.i18n.I18n;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** A menu and its click table belong to a single inventory opening. */
final class FoodMenu implements InventoryHolder {
    final FoodIndex index;
    final String permission;
    final Consumer<Player> redraw;
    final Map<Integer, BiConsumer<Player, Boolean>> buttons = new HashMap<>();
    private final Inventory inventory;

    FoodMenu(FoodIndex index, String permission, Component title, Consumer<Player> redraw) {
        this.index = index;
        this.permission = permission;
        this.redraw = redraw;
        this.inventory = Bukkit.createInventory(this, 54, title);
    }

    @Override public @NotNull Inventory getInventory() { return inventory; }

    void set(int slot, ItemStack icon, BiConsumer<Player, Boolean> action) {
        inventory.setItem(slot, icon);
        if (action != null) buttons.put(slot, action);
    }

    void button(int slot, Material material, Component title, Consumer<Player> action) {
        var item = new ItemStack(material);
        RecipeBookGui.rename(item, title);
        set(slot, item, action == null ? null : (player, right) -> action.accept(player));
    }

    void pager(Player player, int page, int pages, BiConsumer<Player, Integer> change, Consumer<Player> back) {
        if (page > 0) button(45, Material.ARROW, text(player, "previous"), p -> change.accept(p, page - 1));
        if (page + 1 < pages) button(53, Material.ARROW, text(player, "next"), p -> change.accept(p, page + 1));
        button(49, Material.OAK_DOOR, text(player, back == null ? "close" : "back"),
                back == null ? Player::closeInventory : back);
    }

    static Component text(Player player, String key) { return I18n.getComponent("food." + key, player); }

    static Component field(Player player, String key, Object value) {
        var content = value instanceof Component component ? component : Component.text(String.valueOf(value));
        return text(player, key).replaceText(b -> b.matchLiteral("{value}").replacement(content));
    }
}
