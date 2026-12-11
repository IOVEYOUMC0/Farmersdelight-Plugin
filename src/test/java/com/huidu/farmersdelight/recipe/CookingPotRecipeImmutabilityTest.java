package com.huidu.farmersdelight.recipe;

import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CookingPotRecipeImmutabilityTest {

    @Test
    void constructorCopiesIngredientsAndStacks() {
        List<RecipeIngredient> ingredients = new ArrayList<>();
        ingredients.add(new RecipeIngredient.Item(Key.of("minecraft:apple")));
        ItemStack result = new StubStack(1);
        CookingPotRecipe recipe = new CookingPotRecipe("test:apple", ingredients, null, false, result, 1.0f, 100,
                "meals", 0);

        ingredients.clear();
        result.setAmount(64);

        assertEquals(1, recipe.getIngredients().size());
        assertEquals(1, recipe.getResult().getAmount());
    }

    @Test
    void gettersDoNotExposeTheInternalStacksOrList() {
        CookingPotRecipe recipe = new CookingPotRecipe("test:apple",
                List.of(new RecipeIngredient.Item(Key.of("minecraft:apple"))), new StubStack(1), false,
                new StubStack(1), 1.0f, 100, "meals", 0);

        assertNotSame(recipe.getResult(), recipe.getResult());
        assertNotSame(recipe.result(), recipe.result());
        assertNotSame(recipe.getContainer(), recipe.getContainer());
        assertNotSame(recipe.container(), recipe.container());
        recipe.getResult().setAmount(64);
        recipe.result().setAmount(64);
        recipe.container().setAmount(64);
        assertEquals(1, recipe.getResult().getAmount());
        assertEquals(1, recipe.result().getAmount());
        assertEquals(1, recipe.getContainer().getAmount());
        assertThrows(UnsupportedOperationException.class, () -> recipe.getIngredients().clear());
        assertThrows(UnsupportedOperationException.class, () -> recipe.ingredients().clear());
    }

    private static final class StubStack extends ItemStack {
        private int amount;

        StubStack(int amount) {
            super();
            this.amount = amount;
        }

        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int value) { this.amount = value; }
        @Override public Material getType() { return Material.STONE; }
        @Override public boolean hasItemMeta() { return false; }
        @Override public ItemMeta getItemMeta() { return null; }
        @Override public ItemStack clone() { return new StubStack(amount); }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack; }
    }
}
