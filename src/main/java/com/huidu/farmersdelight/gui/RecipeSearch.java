package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/** One filter pass for one viewer. No query, held stack or localized name survives a redraw. */
final class RecipeSearch {
    private final String query;
    private final Function<ItemStack, String> name;
    private final Function<RecipeIngredient.Item, ItemStack> resolve;
    private final Predicate<RecipeIngredient> heldMatch;
    private final Map<RecipeIngredient, Boolean> answers = new HashMap<>();

    static RecipeSearch forViewer(FarmersDelightPlugin plugin, Player player, String query, ItemStack held, boolean pot) {
        String locale = player == null ? null : player.locale().toString().toLowerCase(Locale.ROOT);
        Predicate<RecipeIngredient> matches = held == null ? null : pot
                ? ingredient -> plugin.getCookingPotRecipes().matchesIngredient(held, ingredient)
                : ingredient -> plugin.getCuttingBoardRecipes().matchesIngredient(held, ingredient);
        return new RecipeSearch(query, stack -> ItemUtils.getDisplayName(stack, locale),
                RecipeIngredient.Item::createStack, matches);
    }

    RecipeSearch(String query, Function<ItemStack, String> name,
                 Function<RecipeIngredient.Item, ItemStack> resolve, Predicate<RecipeIngredient> heldMatch) {
        this.query = query;
        this.name = name;
        this.resolve = resolve;
        this.heldMatch = heldMatch;
    }

    boolean matches(Object recipe) {
        if (recipe instanceof CookingPotRecipe pot) {
            if (heldMatch == null && (contains(pot.getId()) || matchesName(pot.getResult()))) return true;
            for (RecipeIngredient ingredient : pot.getIngredients()) if (matchesIngredient(ingredient)) return true;
            return false;
        }
        CuttingBoardRecipe board = (CuttingBoardRecipe) recipe;
        if (heldMatch != null) return matchesIngredient(board.getInput());
        if (contains(board.getId()) || matchesIngredient(board.getInput()) || matchesName(board.getInputDisplay())) return true;
        for (var result : board.getResults()) if (matchesName(result.getItem())) return true;
        return false;
    }

    private boolean matchesIngredient(RecipeIngredient ingredient) {
        Boolean previous = answers.get(ingredient);
        if (previous != null) return previous;
        // A choice can insert its own members into the same map during this lookup.
        boolean matches = heldMatch != null ? heldMatch.test(ingredient) : switch (ingredient) {
            case RecipeIngredient.Item item -> item.key().toString().contains(query) || matchesName(resolve.apply(item));
            case RecipeIngredient.Tag tag -> ("#" + tag.key()).contains(query)
                    || RecipeIngredientIcons.matchesTagPreview(tag, 4, this::matchesName);
            case RecipeIngredient.Choice choice -> choice.options().stream().anyMatch(this::matchesIngredient);
        };
        answers.put(ingredient, matches);
        return matches;
    }

    private boolean matchesName(ItemStack item) {
        return item != null && contains(name.apply(item));
    }

    private boolean contains(String text) {
        return text.toLowerCase(Locale.ROOT).contains(query);
    }
}
