package com.huidu.farmersdelight.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CookingPotRecipeMatchCacheTest {

    @Test
    void storesPositiveAndNegativeResultsAndClearsBoth() {
        CookingPotRecipeMatchCache cache = new CookingPotRecipeMatchCache();
        CookingPotRecipe recipe = new CookingPotRecipe("meal", List.of(), null, false,
                null, 0.0F, 100, null, 0);

        assertFalse(cache.lookup("positive").miss());
        assertNull(cache.lookup("positive").recipe());

        cache.store("positive", recipe);
        assertEquals(recipe, cache.lookup("positive").recipe());
        assertFalse(cache.lookup("positive").miss());

        cache.store("negative", null);
        assertTrue(cache.lookup("negative").miss());
        assertNull(cache.lookup("negative").recipe());

        cache.clear();
        assertNull(cache.lookup("positive").recipe());
        assertFalse(cache.lookup("positive").miss());
        assertFalse(cache.lookup("negative").miss());
    }

    @Test
    void boundsBothCachesAndIgnoresNullKeys() {
        CookingPotRecipeMatchCache cache = new CookingPotRecipeMatchCache();
        CookingPotRecipe recipe = new CookingPotRecipe("meal", List.of(), null, false,
                null, 0.0F, 100, null, 0);

        cache.store(null, recipe);
        cache.store(null, null);
        assertNull(cache.lookup(null).recipe());
        assertFalse(cache.lookup(null).miss());

        for (int i = 0; i <= CookingPotRecipeMatchCache.MAX_CACHE_SIZE; i++) {
            cache.store("positive-" + i, recipe);
            cache.store("negative-" + i, null);
        }

        assertNull(cache.lookup("positive-0").recipe());
        assertFalse(cache.lookup("positive-0").miss());
        assertFalse(cache.lookup("negative-0").miss());
        assertEquals(recipe, cache.lookup("positive-" + CookingPotRecipeMatchCache.MAX_CACHE_SIZE).recipe());
        assertTrue(cache.lookup("negative-" + CookingPotRecipeMatchCache.MAX_CACHE_SIZE).miss());

        // A positive read promotes the entry. Repeated misses retain their insertion order.
        assertEquals(recipe, cache.lookup("positive-1").recipe());
        assertTrue(cache.lookup("negative-1").miss());
        cache.store("another", recipe);
        cache.store("incomplete", null);
        assertEquals(recipe, cache.lookup("positive-1").recipe());
        assertNull(cache.lookup("positive-2").recipe());
        assertFalse(cache.lookup("negative-1").miss());
        assertTrue(cache.lookup("negative-2").miss());
    }

    @Test
    void replacingAResultCannotExposeAnOlderEntryFromTheOtherTable() {
        var cache = new CookingPotRecipeMatchCache();
        var recipe = new CookingPotRecipe("soup", List.of(), null, false, null, 0, 1, null, 0);
        cache.store("key", null);
        cache.store("key", recipe);
        assertEquals(recipe, cache.lookup("key").recipe());
        cache.store("key", null);
        assertTrue(cache.lookup("key").miss());
        assertNull(cache.lookup("key").recipe());
    }
}
