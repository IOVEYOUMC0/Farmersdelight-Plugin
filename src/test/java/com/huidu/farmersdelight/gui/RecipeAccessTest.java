package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecipeAccessTest {
    @Test
    void linksOnlyAcceptBoundedIdsAndRejectInjectedCommandArguments() {
        assertEquals(RecipeDiscoveryManager.TYPE_COOKING_POT, RecipeAccess.typeId("pot"));
        assertEquals(RecipeDiscoveryManager.TYPE_CUTTING_BOARD, RecipeAccess.typeId("board"));
        assertEquals("addon:oven", RecipeAccess.typeId("addon:oven"));
        assertTrue(RecipeAccess.valid("addon:foods/beef_stew"));
        assertTrue(RecipeAccess.valid("x".repeat(100)));
        assertFalse(RecipeAccess.valid(null));
        for (String bad : List.of("", "apple debug", "apple\nop", "apple:extra:tokens",
                "a@b", "<click:run_command>", "a;b", "x".repeat(101))) {
            assertFalse(RecipeAccess.valid(bad));
            assertNull(RecipeAccess.target(bad, "example"));
            assertNull(RecipeAccess.target("pot", bad));
        }
    }

    @Test
    void resolvingAShortRecipeDoesNotPermitForgedNamespace() {
        String pot = RecipeDiscoveryManager.TYPE_COOKING_POT;
        assertTrue(RecipeAccess.matchesNamespace(pot, "beef_stew", "farmersdelight:beef_stew"));
        assertTrue(RecipeAccess.matchesNamespace(pot, "farmersdelight:beef_stew", "beef_stew"));
        assertTrue(RecipeAccess.matchesNamespace(pot, "addon:stew", "addon:stew"));
        assertFalse(RecipeAccess.matchesNamespace(pot, "other:beef_stew", "beef_stew"));
        assertFalse(RecipeAccess.matchesNamespace(pot, "other:stew", "addon:stew"));
        assertFalse(RecipeAccess.canView(null, new JumpTarget(pot, "beef_stew")));
    }

    @Test
    void vanillaTitleOnlyDropsGraphics() {
        assertEquals("<white><black><lang:gui.recipe.detail_title> 4/5", RecipePreview.plainTitle(
                "<white><shift:-2><image:farmersdelight:cooking_pot_menu><shift:-163><black><lang:gui.recipe.detail_title> 4/5"));
        assertEquals("custom", RecipePreview.plainTitle("custom"));
    }
}
