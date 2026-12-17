package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.util.BlockPosKey;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks progress reset on recipe changes and two-tick idle regression per elapsed tick. */
class CookingPotProgressTest {

    @Test
    void savedProgressResumesOnlyForTheSameGroupAndDish() {
        var key = new BlockPosKey(0, 0, 0);
        var pot = new CookingPotBlockEntity(key, null, CookingPotLayout.DEFAULT, "group_a");
        pot.beginCookingRecipe("soup");
        pot.setCookingProgress(173);
        var tag = new CompoundTag();
        CookingPotBlockEntityController.saveProgress(tag, pot.progressSnapshot());
        var copy = new CookingPotBlockEntity(key, null, CookingPotLayout.DEFAULT, "group_a");
        copy.restoreProgress(CookingPotBlockEntityController.readProgress(tag));
        copy.beginCookingRecipe("soup");
        assertEquals(173, copy.getCookingProgress());
        var changed = new CookingPotBlockEntity(key, null, CookingPotLayout.DEFAULT, "group_a");
        changed.restoreProgress(CookingPotBlockEntityController.readProgress(tag));
        changed.beginCookingRecipe("stew");
        assertEquals(0, changed.getCookingProgress());
        var differentGroup = new CookingPotBlockEntity(key, null, CookingPotLayout.DEFAULT, "group_b");
        differentGroup.restoreProgress(CookingPotBlockEntityController.readProgress(tag));
        differentGroup.beginCookingRecipe("soup");
        assertEquals(0, differentGroup.getCookingProgress());
        copy.applyLayout(CookingPotLayout.DEFAULT, "group_b");
        copy.beginCookingRecipe("soup");
        assertEquals(0, copy.getCookingProgress());
    }

    @Test
    void aTickWithAStaleRecipeCannotAdvanceTheNewMatch() {
        var pot = new CookingPotBlockEntity(new BlockPosKey(0, 0, 0));
        var soup = new CookingPotRecipe("soup", null, null, false, null, 0, 200, "", 0);
        var stew = new CookingPotRecipe("stew", null, null, false, null, 0, 10, "", 0);
        assertTrue(pot.canCookInternal(1, () -> soup, recipe -> true));
        assertFalse(pot.advanceCooking(soup, 173));
        assertTrue(pot.canCookInternal(2, () -> stew, recipe -> true));
        assertFalse(pot.advanceCooking(soup, 40));
        assertEquals(173, pot.getCookingProgress());
        assertFalse(pot.advanceCooking(stew, 1));
        var saved = pot.progressSnapshot();
        assertEquals("stew", saved.recipe());
        assertEquals(1, saved.ticks());
        assertEquals(10, saved.duration());
        assertTrue(pot.advanceCooking(stew, 9));
    }

    @Test
    void legacyUntaggedProgressCannotCreditAnUnrelatedDish() {
        var tag = new CompoundTag();
        tag.putInt("cooking_progress", 173);
        var pot = new CookingPotBlockEntity(new BlockPosKey(0, 0, 0));
        pot.restoreProgress(CookingPotBlockEntityController.readProgress(tag));
        pot.beginCookingRecipe("soup");
        assertEquals(0, pot.getCookingProgress());
    }

    @Test
    void anotherDishRestartsTheBar() {
        assertTrue(CookingPotBlockEntity.isDifferentDish("farmersdelight:beef_stew", "farmersdelight:fish_stew"));
    }

    @Test
    void theSameDishResumesWhereItStopped() {
        assertFalse(CookingPotBlockEntity.isDifferentDish("farmersdelight:beef_stew", "farmersdelight:beef_stew"));
        // First match after placement / load: there is no earlier dish to restart from.
        assertFalse(CookingPotBlockEntity.isDifferentDish(null, "farmersdelight:beef_stew"));
    }

    @Test
    void cookingAdvancesAndCapsAtTheDuration() {
        assertEquals(30, CookingPotBlockEntity.advanceOrDecayProgress(20, 200, 10, true));
        assertEquals(200, CookingPotBlockEntity.advanceOrDecayProgress(195, 200, 10, true));
    }

    @Test
    void anIdlePotRegressesTwiceAsFastAndStopsAtZero() {
        assertEquals(80, CookingPotBlockEntity.advanceOrDecayProgress(100, 200, 10, false));
        assertEquals(0, CookingPotBlockEntity.advanceOrDecayProgress(5, 200, 10, false));
        assertEquals(7, CookingPotBlockEntity.advanceOrDecayProgress(7, 200, 0, false));
    }
}
