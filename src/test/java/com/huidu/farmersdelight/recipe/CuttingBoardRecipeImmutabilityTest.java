package com.huidu.farmersdelight.recipe;

import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CuttingBoardRecipeImmutabilityTest {

    @Test
    void recordAccessorsDoNotExposeMutableResults() {
        ItemStack display = new StubStack(1);
        ItemStack result = new StubStack(1);
        List<CuttingBoardRecipe.ResultEntry> results = new ArrayList<>();
        results.add(new CuttingBoardRecipe.ResultEntry(result));
        CuttingBoardRecipe recipe = new CuttingBoardRecipe("test:board",
                new RecipeIngredient.Item(Key.of("minecraft:apple")), display, List.of(),
                results, "sound", 0);

        display.setAmount(64);
        result.setAmount(64);
        results.clear();

        assertEquals(1, recipe.getInputDisplay().getAmount());
        assertEquals(1, recipe.inputDisplay().getAmount());
        assertEquals(1, recipe.getResults().size());
        recipe.getResults().get(0).item().setAmount(64);
        assertEquals(1, recipe.getResults().get(0).item().getAmount());
        assertThrows(UnsupportedOperationException.class, () -> recipe.getResults().clear());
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
