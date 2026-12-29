package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** A session remembers one stable target. A drawn button also binds the current pot and recipe revisions. */
record PotRepeat(Target target, long generation, long inventoryVersion, int slot) {
    private static final Map<UUID, Target> LAST = new ConcurrentHashMap<>();

    record Target(JumpTarget recipe, String group, boolean custom) {
        CookingPotRecipe resolve(CookingPotRecipeManager recipes, String activeGroup) {
            if (!RecipeDiscoveryManager.TYPE_COOKING_POT.equals(recipe.typeId()) || !Objects.equals(activeGroup, group)) {
                return null;
            }
            var current = recipes.getRecipe(group, recipe.recipeId());
            // A removed group override must not silently select an identically named default recipe.
            if (current == null || custom != (current != recipes.getRecipe(recipe.recipeId()))) return null;
            return current;
        }
    }

    static void remember(UUID player, String group, CookingPotRecipe selected, CookingPotRecipeManager recipes,
                         PotFillPlan<?> plan) {
        if (!IngredientPolicy.repeatEnabled() || plan.status() != PotFillPlan.Status.READY || plan.moved() == 0
                || !plan.missing().isEmpty() || recipes.getRecipe(group, selected.getId()) != selected) return;
        var target = new Target(new JumpTarget(RecipeDiscoveryManager.TYPE_COOKING_POT, selected.getId()),
                group, selected != recipes.getRecipe(selected.getId()));
        synchronized (IngredientPolicy.class) {
            if (IngredientPolicy.repeatEnabled()) LAST.put(player, target);
        }
    }

    static Target last(UUID player) {
        return IngredientPolicy.repeatEnabled() ? LAST.get(player) : null;
    }

    static void forget(UUID player) {
        LAST.remove(player);
    }

    static void clear() {
        LAST.clear();
    }

    static PotFillPlan.Mode mode(ClickType click) {
        return click == ClickType.LEFT ? PotFillPlan.Mode.ONE
                : click == ClickType.SHIFT_LEFT ? PotFillPlan.Mode.ALL : null;
    }

    static int slot(int configured, int fallback, String fallbackType) {
        if (configured >= 0) return configured;
        return "background".equals(fallbackType) ? fallback : -1;
    }

    boolean current(UUID player, long recipes, long potVersion) {
        return target == last(player) && recipes == generation && potVersion == inventoryVersion;
    }

    PotRepeat refreshed(UUID player, long recipes, long potVersion, Supplier<PotRepeat> redraw) {
        return current(player, recipes, potVersion) ? this : redraw.get();
    }

    static ItemStack icon(GuiConfig.GuiItem configured, Player player, CookingPotRecipe recipe, int count) {
        var item = configured == null ? new ItemStack(Material.CLOCK) : configured.createItem();
        var meta = item.getItemMeta();
        if (meta == null) return item;
        var title = meta.displayName();
        if (title == null || title instanceof TextComponent text && text.content().isBlank() && text.children().isEmpty()) {
            meta.displayName(I18n.getComponent("pot-repeat.title", player));
        }
        var original = meta.lore();
        var lore = original == null ? new ArrayList<Component>() : new ArrayList<>(original);
        var name = ItemUtils.getDisplayComponent(recipe.getResult(), player);
        lore.add(I18n.getComponent("pot-repeat.last", player)
                .replaceText(builder -> builder.matchLiteral("{recipe}").replacement(name)));
        lore.add(I18n.getComponent("pot-repeat.available", player, Map.of("count", String.valueOf(count))));
        lore.add(I18n.getComponent("pot-repeat.controls", player));
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }
}
