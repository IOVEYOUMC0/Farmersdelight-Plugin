package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The bridge maps a FarmersDelight recipe id into a stable Kaleidoscope key without inventing another namespace. */
class KaleidoscopeStockpotBridgeTest {

    @Test
    void theRecipeKeyKeepsTheFarmersDelightNamespace() {
        CookingPotRecipe recipe = recipe("beef_stew");
        assertEquals("farmersdelight:kc_beef_stew", KaleidoscopeStockpotBridge.recipeKey(recipe));
    }

    @Test
    void oddRecipeIdsAreReducedToKeyCharacters() {
        assertEquals("farmersdelight:kc_beef_stew", KaleidoscopeStockpotBridge.recipeKey(recipe("Beef Stew")));
        assertEquals("farmersdelight:kc_unknown", KaleidoscopeStockpotBridge.recipeKey(recipe(null)));
    }

    @Test
    void foodIdsAreNormalizedForTheOtherPluginsWhitelist() {
        assertEquals("minecraft:beef", KaleidoscopeStockpotBridge.stockpotFoodId(" Minecraft:Beef "));
        assertEquals("farmersdelight:beef_stew",
                KaleidoscopeStockpotBridge.stockpotFoodId("craftengine:farmersdelight:beef_stew"));
        assertEquals(null, KaleidoscopeStockpotBridge.stockpotFoodId("#c:foods/raw_beef"));
        assertEquals(null, KaleidoscopeStockpotBridge.stockpotFoodId("plain"));
    }

    private static CookingPotRecipe recipe(String id) {
        return new CookingPotRecipe(id, List.of(), null, false, null, 0.0f, 200,
                "meals", 0);
    }
}
