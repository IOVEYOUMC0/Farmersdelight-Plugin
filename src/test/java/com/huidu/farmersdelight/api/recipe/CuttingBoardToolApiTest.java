package com.huidu.farmersdelight.api.recipe;

import com.huidu.farmersdelight.recipe.CuttingBoardRecipe.ToolRequirement;
import net.momirealms.craftengine.core.util.Key;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CuttingBoardToolApiTest {
    @Test
    void distinguishesToolIdsFromTagsAndPreservesExclusions() {
        Key axe = Key.of("minecraft:iron_axe");
        Key knives = Key.of("farmersdelight:tools/knives");
        assertEquals(List.of("minecraft:iron_axe", "#farmersdelight:tools/knives", "minecraft:iron_axe,!#demo:broken"),
                FarmersDelightRecipes.cuttingBoardTools(List.of(new ToolRequirement(axe), new ToolRequirement(knives, true),
                        new ToolRequirement(axe, false, Set.of(), Set.of(Key.of("demo:broken"))))));
    }
}
