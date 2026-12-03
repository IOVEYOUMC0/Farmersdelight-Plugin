package com.huidu.farmersdelight.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The cooking pot tooltip draws a meal's icon by asking its own pack for <namespace>:meal_<item>, so the
 * id derivation has to keep the item's namespace and reject ids that cannot name an image.
 */
class MealGlyphIdTest {

    @Test
    void craftEngineMealKeepsItsOwnNamespace() {
        assertEquals("farmersdelight:meal_beef_stew", PackedCookingPotItem.mealGlyphId("farmersdelight:beef_stew", null));
        assertEquals("crabbersdelight:meal_seafood_gumbo",
                PackedCookingPotItem.mealGlyphId("crabbersdelight:seafood_gumbo", "minecraft:bowl"));
        assertEquals("endsdelight:meal_bubble_tea", PackedCookingPotItem.mealGlyphId("endsdelight:bubble_tea", null));
    }

    @Test
    void vanillaMealUsesThePluginsOwnNamespace() {
        assertEquals("farmersdelight:meal_beetroot_soup",
                PackedCookingPotItem.mealGlyphId(null, "minecraft:beetroot_soup"));
        assertEquals("farmersdelight:meal_mushroom_stew",
                PackedCookingPotItem.mealGlyphId(null, "minecraft:mushroom_stew"));
    }

    @Test
    void unusableIdsResolveToNoIcon() {
        assertNull(PackedCookingPotItem.mealGlyphId(null, null));
        assertNull(PackedCookingPotItem.mealGlyphId("", ""));
        // MMOItems ids carry two colons and have no CE image behind them.
        assertNull(PackedCookingPotItem.mealGlyphId("mmoitems:FOOD:TEST", null));
        assertNull(PackedCookingPotItem.mealGlyphId("farmersdelight:", null));
        assertNull(PackedCookingPotItem.mealGlyphId("beef_stew", null));
        assertNull(PackedCookingPotItem.mealGlyphId(null, "not_an_item_id"));
    }
}
