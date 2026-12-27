package com.huidu.farmersdelight.recipe;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Uses the production matcher with preordered recipes and simulated material and tag identities. */
public final class SimulatedCookingPotRecipes extends CookingPotRecipeManager {
    public static final String GROUP = "custom";
    public ItemStack receivedContainer;
    public int lookups;
    public boolean republishOnNextMatch;

    public SimulatedCookingPotRecipes(List<CookingPotRecipe> defaults, List<CookingPotRecipe> group) {
        super(null);
        restorePublished(new PublishedState(byId(defaults), Map.of(GROUP, byId(group)), Map.of(), Map.of(),
                defaults, Map.of(), Map.of(GROUP, group), Map.of(), Set.of(), 0, false));
    }

    private static Map<String, CookingPotRecipe> byId(List<CookingPotRecipe> recipes) {
        return recipes.stream().collect(Collectors.toMap(CookingPotRecipe::id, Function.identity()));
    }

    @Override
    public CookingPotRecipe matchRecipe(List<ItemStack> inputs, ItemStack container, String group) {
        lookups++;
        receivedContainer = container;
        CookingPotRecipe matched = super.matchRecipe(inputs, container, group);
        if (republishOnNextMatch) {
            republishOnNextMatch = false;
            restorePublished(capturePublished());
        }
        return matched;
    }

    @Override
    String getItemKey(ItemStack item) {
        if (item == null || item.isEmpty()) return "none";
        if (item.getType() == Material.WHEAT) return "farmersdelight:rice";
        return "minecraft:" + item.getType().name().toLowerCase(Locale.ROOT);
    }

    @Override
    boolean matchIngredient(ItemStack item, RecipeIngredient ingredient) {
        return switch (ingredient) {
            case RecipeIngredient.Item exact -> exact.key().toString().equals(getItemKey(item));
            case RecipeIngredient.Tag tag -> switch (tag.key().toString()) {
                case "c:crops/rice" -> item.getType() == Material.WHEAT;
                case "c:vegetables" -> item.getType() == Material.CARROT || item.getType() == Material.POTATO;
                default -> false;
            };
            case RecipeIngredient.Choice choice -> choice.options().stream().anyMatch(i -> matchIngredient(item, i));
        };
    }
}
