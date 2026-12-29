package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

import static com.huidu.farmersdelight.gui.IngredientPolicy.Choice;
import static com.huidu.farmersdelight.gui.IngredientPolicy.Mode;

/** Personal annotations and controls on top of the original, unmodified ingredient templates. */
final class IngredientPreferenceMenu {
    private IngredientPreferenceMenu() {}

    static void decorate(Player viewer, RecipeIngredient ingredient, ItemStack source, ItemStack icon,
                         IngredientPolicy policy) {
        if (!IngredientPolicy.preferencesEnabled() && !policy.protects()) return;
        var meta = icon.getItemMeta();
        if (meta == null) return;
        var original = meta.lore();
        List<Component> lore = original == null ? new ArrayList<>() : new ArrayList<>(original);
        if (IngredientPolicy.preferencesEnabled()) {
            Choice current = policy.choice(ingredient);
            lore.add(status(viewer, current));
            if (!current.id().isEmpty() && current.id().equals(ItemUtils.resolveItemId(source))) {
                lore.add(I18n.getComponent("ingredient-choice.selected", viewer));
            }
            lore.add(I18n.getComponent("ingredient-choice.select", viewer));
            lore.add(I18n.getComponent("ingredient-choice.cycle", viewer));
        }
        if (!policy.allowed(source)) lore.add(I18n.getComponent("ingredient-choice.protected", viewer));
        meta.lore(lore);
        icon.setItemMeta(meta);
    }

    private static Component status(Player viewer, Choice choice) {
        String key = switch (choice.mode()) {
            case AUTO -> "ingredient-choice.auto";
            case VANILLA -> "ingredient-choice.vanilla";
            case POT -> "ingredient-choice.pot";
            case PREFER -> "ingredient-choice.prefer";
            case STRICT -> "ingredient-choice.strict";
        };
        return I18n.getComponent(key, viewer)
                .replaceText(builder -> builder.matchLiteral("{id}").replacement(Component.text(choice.id())));
    }

    static Choice next(Choice current, ClickType click, String id) {
        if (click == ClickType.SHIFT_LEFT) {
            return switch (current.mode()) {
                case VANILLA -> new Choice(Mode.POT, "");
                case POT -> Choice.AUTO;
                default -> new Choice(Mode.VANILLA, "");
            };
        }
        if (id == null || id.isBlank() || click != ClickType.RIGHT && click != ClickType.SHIFT_RIGHT) return null;
        Choice selected = new Choice(click == ClickType.RIGHT ? Mode.PREFER : Mode.STRICT, id);
        return selected.equals(current) ? Choice.AUTO : selected;
    }

    static boolean choose(Player viewer, RecipeIngredient ingredient, ItemStack source, ClickType click) {
        if (!IngredientPolicy.preferencesEnabled() || click == ClickType.LEFT) return false;
        if (click != ClickType.RIGHT && click != ClickType.SHIFT_RIGHT && click != ClickType.SHIFT_LEFT) return true;
        var policy = IngredientPolicy.forPlayer(viewer);
        Choice chosen = next(policy.choice(ingredient), click, ItemUtils.resolveItemId(source));
        if (chosen == null) return true;
        if (!chosen.id().isEmpty() && !policy.allowed(source)) {
            viewer.sendActionBar(I18n.getComponent("ingredient-choice.protected", viewer));
        } else if (!IngredientPolicy.choose(viewer.getUniqueId(), ingredient, chosen)) {
            viewer.sendActionBar(I18n.getComponent("ingredient-choice.limit", viewer));
        } else {
            viewer.sendActionBar(status(viewer, chosen));
        }
        return true;
    }

    static boolean reset(Player viewer, RecipeIngredient ingredient) {
        if (!IngredientPolicy.preferencesEnabled() || IngredientPolicy.forPlayer(viewer).choice(ingredient) == Choice.AUTO) {
            return false;
        }
        IngredientPolicy.choose(viewer.getUniqueId(), ingredient, Choice.AUTO);
        viewer.sendActionBar(status(viewer, Choice.AUTO));
        return true;
    }

    static List<ItemStack> preview(IngredientPolicy policy, RecipeIngredient ingredient, List<ItemStack> options) {
        if (!policy.protects() && policy.choice(ingredient).mode() == Mode.AUTO) return options;
        var selected = new ArrayList<ItemStack>();
        var others = new ArrayList<ItemStack>();
        for (var item : options) {
            if (!policy.accepts(item, ingredient)) continue;
            if (policy.rank(item, ingredient) == 0) selected.add(item);
            else others.add(item);
        }
        selected.addAll(others);
        return selected;
    }

    static void hint(List<Component> lore, Player viewer, RecipeIngredient ingredient) {
        if (!IngredientPolicy.preferencesEnabled()) return;
        var selection = IngredientPolicy.forPlayer(viewer).choice(ingredient);
        if (selection.mode() == Mode.AUTO) lore.add(I18n.getComponent("ingredient-choice.open", viewer));
        else {
            lore.add(status(viewer, selection));
            lore.add(I18n.getComponent("ingredient-choice.reset", viewer));
        }
    }
}
