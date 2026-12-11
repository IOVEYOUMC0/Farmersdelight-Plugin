package com.huidu.farmersdelight.recipe;

import org.bukkit.inventory.ItemStack;

import java.util.List;

/** A loaded cooking-pot recipe. The ingredient list and item stacks are defensively copied. */
public record CookingPotRecipe(String id, List<RecipeIngredient> ingredients, ItemStack container,
                               boolean needsContainer, ItemStack result, float experience, int cookTime,
                               String category, int priority, List<String> discoveryTags) {
    public CookingPotRecipe(String id, List<RecipeIngredient> ingredients, ItemStack container, boolean needsContainer,
                            ItemStack result, float experience, int cookTime, String category, int priority) {
        this(id, ingredients, container, needsContainer, result, experience, cookTime, category, priority, List.of());
    }

    public CookingPotRecipe {
        discoveryTags = List.copyOf(discoveryTags);
        ingredients = ingredients == null ? List.of() : List.copyOf(ingredients);
        container = cloneOrNull(container);
        result = cloneOrNull(result);
    }

    public String getId() {
        return id;
    }

    public List<RecipeIngredient> getIngredients() {
        return ingredients();
    }

    @Override
    public List<RecipeIngredient> ingredients() {
        return List.copyOf(ingredients);
    }

    public ItemStack getContainer() {
        return container();
    }

    @Override
    public ItemStack container() {
        return cloneOrNull(container);
    }

    public boolean getNeedsContainer() {
        return needsContainer;
    }

    public ItemStack getResult() {
        return result();
    }

    @Override
    public ItemStack result() {
        return cloneOrNull(result);
    }

    public float getExperience() {
        return experience;
    }

    public int getCookTime() {
        return cookTime;
    }

    public String getCategory() {
        return category;
    }

    public int getPriority() {
        return priority;
    }

    private static ItemStack cloneOrNull(ItemStack stack) {
        return stack == null ? null : stack.clone();
    }
}
