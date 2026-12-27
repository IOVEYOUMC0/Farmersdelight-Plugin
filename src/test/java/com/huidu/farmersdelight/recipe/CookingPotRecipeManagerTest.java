package com.huidu.farmersdelight.recipe;

import net.momirealms.craftengine.core.util.Key;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CookingPotRecipeManagerTest {

    @Test
    void candidateLookupKeepsMixedCaseChoicesWithoutRelaxingTheFinalProviderCheck() {
        var input = new ItemStack() {};
        for (String provider : List.of("minecraft", "mmoitems", "strict")) {
            String wanted = provider + ":WHEAT";
            var choice = new RecipeIngredient.Choice(List.of(new RecipeIngredient.Item(Key.of(wanted)),
                    new RecipeIngredient.Item(Key.of("minecraft:carrot"))));
            var first = recipe("a", choice);
            var second = recipe("b", new RecipeIngredient.Item(Key.of(provider + ":wheat")));
            var manager = new CookingPotRecipeManager(null) {
                @Override
                boolean matchIngredient(ItemStack stack, RecipeIngredient ingredient) {
                    if (ingredient instanceof RecipeIngredient.Choice) return super.matchIngredient(stack, ingredient);
                    String id = ((RecipeIngredient.Item) ingredient).key().toString();
                    String actual = provider + ":wheat";
                    return provider.equals("strict") ? actual.equals(id) : actual.equalsIgnoreCase(id);
                }
            };
            var index = new HashMap<String, Set<String>>();
            manager.indexRecipe(index, first.id(), first);
            manager.indexRecipe(index, second.id(), second);
            var candidates = index.get(CookingPotRecipeManager.itemCandidateKey(provider + ":Wheat"));
            assertEquals(Set.of("a", "b"), candidates);
            assertSame(provider.equals("strict") ? second : first,
                    manager.matchFirstRecipe(List.of(first, second), candidates, null, List.of(input)));
        }
    }

    @Test
    void aHigherPriorityVanillaTagSurvivesAnIndexedExactIdAndStillChecksExclusions() {
        Key planks = Key.of("minecraft:planks");
        Key oak = Key.of("minecraft:oak_planks");
        Key birch = Key.of("minecraft:birch_planks");
        var tagRecipe = new CookingPotRecipe("any_plank", List.of(new RecipeIngredient.Tag(planks)),
                null, false, null, 0.0F, 100, null, 5);
        var excluded = new CookingPotRecipe("except_oak",
                List.of(new RecipeIngredient.Tag(planks, Set.of(oak), Set.of())),
                null, false, null, 0.0F, 100, null, 10);
        var specific = recipe("oak_only", new RecipeIngredient.Item(oak));
        var ordered = List.of(excluded, tagRecipe, specific);
        var defaults = new HashMap<String, Set<String>>();
        defaults.put("#" + planks, Set.of(excluded.id(), tagRecipe.id()));
        defaults.put(oak.toString(), new HashSet<>(Set.of(specific.id())));
        var custom = new HashMap<String, Set<String>>();
        custom.put("#" + planks, Set.of("custom_plank"));
        int[] resolutions = {0};
        CookingPotRecipeManager.indexVanillaTagMembers(defaults, Map.of("custom", custom), tag -> {
            assertEquals(planks, tag);
            resolutions[0]++;
            return Set.of(oak.toString(), birch.toString());
        });
        assertEquals(1, resolutions[0]);
        assertEquals(Set.of("except_oak", "any_plank", "oak_only"), defaults.get(oak.toString()));
        assertEquals(Set.of("except_oak", "any_plank"), defaults.get(birch.toString()));
        assertEquals(Set.of("except_oak", "any_plank"), defaults.get("#" + planks));
        assertEquals(Set.of("custom_plank"), custom.get(oak.toString()));

        ItemStack oakStack = new ItemStack() {};
        ItemStack customStack = new ItemStack() {};
        var manager = new CookingPotRecipeManager(null) {
            @Override
            boolean matchIngredient(ItemStack stack, RecipeIngredient ingredient) {
                if (stack != oakStack) return false;
                if (ingredient instanceof RecipeIngredient.Tag tag) {
                    return tag.key().equals(planks) && !tag.excludedItems().contains(oak);
                }
                return ingredient instanceof RecipeIngredient.Item item && item.key().equals(oak);
            }
        };
        Set<String> candidates = defaults.get(oak.toString());
        assertSame(tagRecipe, manager.matchFirstRecipe(ordered, candidates, null, List.of(oakStack)));
        assertSame(specific, manager.matchFirstRecipe(List.of(excluded, specific), candidates, null, List.of(oakStack)));
        assertNull(manager.matchFirstRecipe(ordered, candidates, null, List.of(customStack)),
                "a custom item sharing the vanilla material must still satisfy the full predicate");
    }

    // "container: none" (also "air" or an empty string) is how a recipe declares that it needs no container even
    // though its result declares a remainder, so the loader must not infer one for those entries. A real item id,
    // a custom-item snapshot map and a missing value all keep the inference active.
    @Test
    void recognisesTheExplicitNoContainerValues() {
        assertTrue(CookingPotRecipeManager.isContainerOptOut("none"));
        assertTrue(CookingPotRecipeManager.isContainerOptOut("None"));
        assertTrue(CookingPotRecipeManager.isContainerOptOut("  NONE  "));
        assertTrue(CookingPotRecipeManager.isContainerOptOut("air"));
        assertTrue(CookingPotRecipeManager.isContainerOptOut(""));
        assertTrue(CookingPotRecipeManager.isContainerOptOut("   "));

        assertFalse(CookingPotRecipeManager.isContainerOptOut("minecraft:bowl"));
        assertFalse(CookingPotRecipeManager.isContainerOptOut("farmersdelight:milk_bottle"));
        assertFalse(CookingPotRecipeManager.isContainerOptOut(Map.of("item", "minecraft:bowl")));
        assertFalse(CookingPotRecipeManager.isContainerOptOut(null));
    }

    // A corn dog's remainder is a stick and a ham's is a bone: those are tools, not the container the meal is
    // served in, so the configured exclusions keep them from becoming a recipe's required container. Either id
    // form matches and the comparison ignores case, while bowls/bottles/buckets stay usable.
    @Test
    void toolRemaindersAreNeverUsedAsAContainer() {
        var excluded = Set.of("minecraft:stick", "minecraft:bone");

        assertTrue(CookingPotRecipeManager.isExcludedRemainder(excluded, null, "minecraft:stick"));
        assertTrue(CookingPotRecipeManager.isExcludedRemainder(excluded, "corndelight:corn_dog", "minecraft:stick"));
        assertTrue(CookingPotRecipeManager.isExcludedRemainder(excluded, "endsdelight:ham", "Minecraft:Bone"));

        assertFalse(CookingPotRecipeManager.isExcludedRemainder(excluded, null, "minecraft:bowl"));
        assertFalse(CookingPotRecipeManager.isExcludedRemainder(excluded, "farmersdelight:milk_bottle", "minecraft:honey_bottle"));
        assertFalse(CookingPotRecipeManager.isExcludedRemainder(Set.of(), null, "minecraft:stick"));
        assertFalse(CookingPotRecipeManager.isExcludedRemainder(excluded, null, null));
    }

    // Only an Item ingredient with an nbt snapshot makes matching depend on the item's data. A tag and a plain
    // item match on ids, and a choice is as data-sensitive as any of its options.
    @Test
    void nbtConstrainedIngredientsAreDetected() {
        Key diamond = Key.of("minecraft:diamond");

        assertFalse(CookingPotRecipeManager.ingredientConstrainsNbt(new RecipeIngredient.Item(diamond)));
        assertTrue(CookingPotRecipeManager.ingredientConstrainsNbt(new RecipeIngredient.Item(diamond, "AQID")));
        assertFalse(CookingPotRecipeManager.ingredientConstrainsNbt(new RecipeIngredient.Tag(Key.of("c:foods"))));
        assertFalse(CookingPotRecipeManager.ingredientConstrainsNbt(new RecipeIngredient.Choice(
                List.of(new RecipeIngredient.Item(diamond), new RecipeIngredient.Item(Key.of("minecraft:coal"))))));
        assertTrue(CookingPotRecipeManager.ingredientConstrainsNbt(new RecipeIngredient.Choice(
                List.of(new RecipeIngredient.Item(diamond), new RecipeIngredient.Item(diamond, "AQID")))));
    }

    // One such ingredient anywhere in the loaded set is enough to make the cache key carry item data, including
    // when the recipe only lives in a custom group, since a pot cooking from one shares both caches.
    @Test
    void anyLoadedRecipeCanFlipTheNbtFlag() {
        Key diamond = Key.of("minecraft:diamond");
        CookingPotRecipe plain = recipe("plain", new RecipeIngredient.Item(diamond));
        CookingPotRecipe constrained = recipe("constrained", new RecipeIngredient.Item(diamond, "AQID"));

        assertFalse(CookingPotRecipeManager.anyRecipeConstrainsNbt(Map.of("plain", plain), Map.of()));
        assertTrue(CookingPotRecipeManager.anyRecipeConstrainsNbt(Map.of("plain", plain),
                Map.of("drinks", Map.of("constrained", constrained))));
        assertTrue(CookingPotRecipeManager.anyRecipeConstrainsNbt(Map.of("constrained", constrained), Map.of()));
    }

    // With no data-constrained recipe the per-input part is exactly the id and the amount clamped to the
    // matcher's unit cap, which is the string the cache was always keyed on.
    @Test
    void slotKeyKeepsTheOriginalIdAndAmountWithoutAFingerprint() {
        assertEquals("minecraft:diamond:1", CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, null));
        assertEquals("minecraft:diamond:4", CookingPotRecipeManager.slotKey("minecraft:diamond", 9, 4, null));
        assertEquals("none:1", CookingPotRecipeManager.slotKey("none", 1, 4, null));
    }

    // Two inputs that share an id and an amount but differ in item data must not share a key: the matcher
    // compares the data, so a shared entry would answer one of them with the other's recipe (or with a miss).
    @Test
    void aFingerprintSeparatesInputsThatShareAnId() {
        String withoutData = CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, null);
        String named = CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, "AQID");
        String otherName = CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, "BAUG");

        assertNotEquals(withoutData, named);
        assertNotEquals(named, otherName);
        assertEquals(named, CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, "AQID"));
        assertEquals("minecraft:diamond:1#AQID", named);
    }

    // The assembled key keeps the pre-existing shape at every position, so a server whose recipes constrain no
    // item data uses byte-identical keys to before; with a fingerprint present the data still reaches the key.
    @Test
    void assembledKeyKeepsTheOriginalFormat() {
        assertEquals("a:1;b:2;|container=minecraft:bowl",
                CookingPotRecipeManager.assembleCacheKey(List.of("b:2", "a:1"), "minecraft:bowl", null));
        assertEquals("a:1;|container=none|group=drinks",
                CookingPotRecipeManager.assembleCacheKey(List.of("a:1"), "none", "drinks"));

        String first = CookingPotRecipeManager.assembleCacheKey(
                List.of(CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, "AQID")), "none", null);
        String second = CookingPotRecipeManager.assembleCacheKey(
                List.of(CookingPotRecipeManager.slotKey("minecraft:diamond", 1, 4, "BAUG")), "none", null);
        assertEquals("minecraft:diamond:1#AQID;|container=none", first);
        assertNotEquals(first, second);
    }

    // A null key is the "this combination must not be cached" signal: the lookup still matches live, and it must
    // leave both tables exactly as they were. A cacheable lookup is run first so a write would be visible.
    @Test
    void anUncacheableLookupLeavesBothCachesUntouched() throws Exception {
        CookingPotRecipeManager manager = new CookingPotRecipeManager(null);

        assertNull(manager.matchWithCaches("seed", List.of(), null, null));
        assertEquals(Set.of("0:seed"), Set.copyOf(missesOf(manager)));

        assertNull(manager.matchWithCaches(null, List.of(), null, null));

        assertEquals(Set.of("0:seed"), Set.copyOf(missesOf(manager)));
        assertTrue(cacheOf(manager).isEmpty());
    }

    @Test
    void publishedMatcherPathReturnsTheRecipeWithoutAStubManager() {
        CookingPotRecipe recipe = recipe("published");
        CookingPotRecipeManager manager = new CookingPotRecipeManager(null);
        manager.restorePublished(new CookingPotRecipeManager.PublishedState(
                Map.of(recipe.getId(), recipe), Map.of(), Map.of(), Map.of(), List.of(recipe),
                Map.of(), Map.of(), Map.of(), Set.of(), 0, false));

        // matchWithCaches is the production matching core used by matchRecipe after its input/cache-key
        // preparation. An empty synthetic recipe keeps this unit test independent of Paper's live registry,
        // while still exercising the published snapshot, ordering and cache path instead of a stub override.
        assertEquals(recipe, manager.matchWithCaches("published-test", List.of(), null, null));
    }

    @Test
    void aLateResultCannotRepopulateEitherTableAfterPublicationOrExplicitClear() throws Exception {
        var manager = new CookingPotRecipeManager(null);
        var empty = manager.capturePublished();
        var recipe = recipe("old");
        for (boolean republish : List.of(true, false)) {
            var inFlight = new java.util.AbstractList<CookingPotRecipe>() {
                @Override
                public CookingPotRecipe get(int index) {
                    if (republish) manager.restorePublished(empty);
                    else manager.clearCache();
                    return recipe;
                }

                @Override
                public int size() { return 1; }
            };
            manager.restorePublished(new CookingPotRecipeManager.PublishedState(
                    Map.of("old", recipe), Map.of(), Map.of(), Map.of(), inFlight,
                    Map.of(), Map.of(), Map.of(), Set.of(), 0, false));
            long number = manager.recipeGeneration();
            assertEquals(recipe, manager.matchWithCaches("same", List.of(), null, null));
            assertEquals(number + (republish ? 1 : 0), manager.recipeGeneration());
            assertTrue(cacheOf(manager).isEmpty());
            assertTrue(missesOf(manager).isEmpty());
            if (republish) {
                assertNull(manager.matchWithCaches("same", List.of(), null, null));
                assertEquals(Set.of(manager.recipeGeneration() + ":same"), missesOf(manager));
            }
        }
    }

    @Test
    void concurrentReadersCaptureOnePublishedGeneration() throws Exception {
        CookingPotRecipeManager manager = new CookingPotRecipeManager(null);
        var first = manager.capturePublished();
        var second = new CookingPotRecipeManager.PublishedState(Map.of("a", recipe("a")),
                Map.of("group", Map.of("b", recipe("b"))), Map.of(), Map.of(), List.of(), Map.of(),
                Map.of(), Map.of(), Set.of("marker"), 2, true);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var writer = executor.submit(() -> {
                for (int i = 0; i < 2000; i++) manager.restorePublished(i % 2 == 0 ? first : second);
            });
            do {
                var state = manager.capturePublished();
                assertTrue(state == first || state == second);
                int total = manager.getAllRecipes().size();
                assertTrue(total == 0 || total == 2, "default and custom maps must come from one snapshot");
            } while (!writer.isDone());
            writer.get();
            assertEquals(2000, manager.recipeGeneration());
        } finally {
            executor.shutdownNow();
        }
    }

    private static Map<?, ?> cacheOf(CookingPotRecipeManager manager) throws Exception {
        return (Map<?, ?>) privateField(privateField(manager, "recipeMatchCache"), "hits");
    }

    private static Set<?> missesOf(CookingPotRecipeManager manager) throws Exception {
        return ((Map<?, ?>) privateField(privateField(manager, "recipeMatchCache"), "misses")).keySet();
    }

    private static Object privateField(Object manager, String name) throws Exception {
        Field field = manager.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(manager);
    }

    private static CookingPotRecipe recipe(String id, RecipeIngredient... ingredients) {
        return new CookingPotRecipe(id, List.of(ingredients), null, false, null, 0.0F, 100, null, 0);
    }
}
