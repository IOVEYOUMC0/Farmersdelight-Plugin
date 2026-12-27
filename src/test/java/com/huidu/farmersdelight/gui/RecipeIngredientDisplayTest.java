package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import com.huidu.farmersdelight.config.RecipeModules;
import org.bukkit.configuration.file.YamlConfiguration;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.recipe.SimulatedCookingPotRecipes;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.UUID;
import org.bukkit.persistence.PersistentDataContainer;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeIngredientDisplayTest {
    @Test
    void unresolvedAndEmptyIngredientsHaveNoRealIconToClone() {
        assertNull(RecipeIngredientDisplay.copyIngredientIcon(null));
        assertNull(RecipeIngredientDisplay.copyIngredientIcon(new Stack(Material.AIR, 0)));
    }

    @Test
    void displayChangesCannotModifyTheResolvedIngredient() {
        ItemStack ingredient = new Stack(Material.BEEF, 3);
        ItemStack icon = RecipeIngredientDisplay.copyIngredientIcon(ingredient);
        assertNotSame(ingredient, icon);
        assertEquals(Material.BEEF, icon.getType());
        icon.setAmount(1);
        assertEquals(3, ingredient.getAmount());
    }

    @Test
    void recentRecipesMoveToFrontAndRemainBounded() {
        var ids = java.util.stream.IntStream.range(0, 12).mapToObj(Integer::toString).toList();
        var moved = RecipeBookmarks.prepend(ids, "7");
        assertEquals(12, moved.size());
        assertEquals("7", moved.getFirst());
        assertEquals(12, moved.stream().distinct().count());
        var added = RecipeBookmarks.prepend(moved, "new");
        assertEquals(12, added.size());
        assertEquals(false, added.contains("11"));
    }

    @Test
    void clickTargetsMustMatchTheDrawnPage() {
        RecipePage page = new RecipePage();
        page.bind(4, "stew");
        assertEquals(true, page.matches(4, "stew"));
        assertEquals(false, page.matches(4, "soup"));
        assertEquals(false, page.matches(3, "stew"));
        page.clear();
        assertEquals(false, page.matches(4, "stew"));
    }

    @Test
    void stackedPotInputsMayNotMaskMissingOccupiedSlots() {
        record Slot(String kind, int size) {}
        var rice = new Slot("rice", 64);
        var carrot = new Slot("carrot", 1);
        var required = List.of("any", "rice");
        java.util.function.BiPredicate<Slot, String> matches = (slot, key) -> key.equals("any") || slot.kind().equals(key);
        var partial = PotIngredientPlan.firstBatch(required, List.of(rice), 1, matches, Slot::size, true);
        assertEquals(1, partial.missing().size());
        assertNull(PotIngredientPlan.firstBatch(required, List.of(rice), 1, matches, Slot::size, false));
        var complete = PotIngredientPlan.firstBatch(required, List.of(rice, carrot), 1, matches, Slot::size, false);
        assertEquals(1, complete.sources()[0]);
        assertEquals(0, complete.sources()[1]);
        assertEquals(0, PotIngredientPlan.firstBatch(required, List.of(rice), 0, matches, Slot::size, false).missing().size());
        assertEquals(false, PotIngredientPlan.compatible(List.of("rice"), List.of(rice, carrot), matches));
    }

    @Test
    void ingredientSearchUsesEachLocalizedItemOncePerDrawAndNeverSharesViewerAnswers() {
        RecipeIngredient carrot = ingredient("minecraft:carrot");
        var soup = new CookingPotRecipe("vegetable_soup", List.of(carrot), null, false,
                new Stack(Material.MUSHROOM_STEW, 1, "蔬菜汤"), 0, 100, null, 0);
        var board = new CuttingBoardRecipe("slice", carrot, null, List.of(), List.of(), null, 0);
        AtomicInteger builds = new AtomicInteger();
        var chinese = new RecipeSearch("胡萝卜", stack -> ((Stack) stack).name, item -> {
            builds.incrementAndGet();
            return new Stack(Material.CARROT, 1, "胡萝卜");
        }, null);
        assertTrue(chinese.matches(soup));
        assertTrue(chinese.matches(recipe("meal", 0, "minecraft:carrot|minecraft:potato")));
        assertTrue(chinese.matches(board));
        assertEquals(1, builds.get());
        var english = new RecipeSearch("胡萝卜", stack -> stack.getType().name(),
                item -> new Stack(Material.CARROT, 1), null);
        assertFalse(english.matches(soup));
        assertFalse(english.matches(board));
    }

    @Test
    void idTagAndHeldSearchShortCircuitBeforeConstructingAnIcon() {
        java.util.function.Function<RecipeIngredient.Item, ItemStack> noItems =
                item -> { throw new AssertionError("unexpected item lookup"); };
        var byId = new RecipeSearch("carrot", stack -> "", noItems, null);
        assertTrue(byId.matches(recipe("soup", 0, "minecraft:carrot")));
        assertTrue(byId.matches(recipe("CARROT_CAKE", 0, "minecraft:egg")));
        var byTag = new RecipeSearch("#c:vegetables", stack -> "", noItems, null);
        assertTrue(byTag.matches(recipe("meal", 0, "#c:vegetables")));
        AtomicInteger checks = new AtomicInteger();
        var held = new RecipeSearch("", stack -> "", noItems, candidate -> {
            checks.incrementAndGet();
            return candidate.equals(ingredient("minecraft:carrot"));
        });
        assertTrue(held.matches(recipe("soup", 0, "minecraft:carrot")));
        assertTrue(held.matches(recipe("cake", 0, "minecraft:carrot")));
        assertFalse(held.matches(recipe("carrot", 0, "minecraft:egg")));
        assertEquals(2, checks.get());
    }

    @Test
    void displayInvalidationDoesNotAdmitAnInFlightOldIcon() {
        String key = "pot|example|zh_cn|SAVE|meal";
        Stack old = new Stack(Material.CARROT, 1);
        Stack fresh = new Stack(Material.POTATO, 1);
        RecipeViewCache.clearDisplay();
        try {
            assertSame(old, RecipeViewCache.displayItem(key, () -> {
                RecipeViewCache.clearDisplay();
                assertSame(fresh, RecipeViewCache.displayItem(key, () -> fresh));
                return old;
            }));
            assertSame(fresh, RecipeViewCache.displayItem(key, () -> old));
        } finally {
            RecipeViewCache.clearDisplay();
        }
    }

    @Test
    void sharedListHintsNeverShowFavoritesInTheEditor() {
        for (boolean search : List.of(false, true)) {
            var on = new RecipeModules(search, true);
            var off = new RecipeModules(search, false);
            assertEquals(RecipeListRenderer.Hint.NONE, RecipeListRenderer.Hint.forViewer(true, true, on));
            assertEquals(RecipeListRenderer.Hint.NONE, RecipeListRenderer.Hint.forViewer(true, false, on));
            assertEquals(RecipeListRenderer.Hint.SAVE, RecipeListRenderer.Hint.forViewer(false, false, on));
            assertEquals(RecipeListRenderer.Hint.REMOVE, RecipeListRenderer.Hint.forViewer(false, true, on));
            assertEquals(RecipeListRenderer.Hint.NONE, RecipeListRenderer.Hint.forViewer(false, true, off));
            assertEquals(RecipeListRenderer.Hint.NONE, RecipeListRenderer.Hint.forViewer(false, false, off));
        }
    }

    @Test
    void fillSimulationSpreadsBeforeStackingWithoutChangingTheBackpack() {
        var source = new Stack(Material.BEEF, 3);
        var slots = new ItemStack[]{new Stack(Material.BEEF, 63), null, new Stack(Material.CARROT, 1)};
        assertEquals(true, PotFillPlan.insert(slots, source));
        assertEquals(1, slots[1].getAmount());
        assertEquals(63, slots[0].getAmount());
        slots[1].setAmount(64);
        assertEquals(true, PotFillPlan.insert(slots, source));
        assertEquals(64, slots[0].getAmount());
        assertEquals(false, PotFillPlan.insert(slots, source));
        assertEquals(1, slots[2].getAmount());
        assertEquals(3, source.getAmount());
    }

    @Test
    void stackedSpecificIngredientsLeaveFlexiblePositionsForNewInputs() {
        record Slot(String kind, int size) {}
        var slots = List.of(new Slot("rice", 3), new Slot("tomato", 1), new Slot("carrot", 1));
        var plan = PotIngredientPlan.firstBatch(List.of("rice", "rice", "any"), slots, 2,
                (slot, key) -> key.equals("any") || key.equals(slot.kind()), Slot::size, false);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{0, 0, 2}, plan.sources());
    }

    @Test
    void failedLookupEvaluatesEachFullStackOnce() {
        AtomicInteger probes = new AtomicInteger();
        assertNull(IngredientMatching.assignIngredients(List.of(1, 2, 3, 4, 5, 6),
                java.util.Collections.nCopies(36, 64), (stack, key) -> {
                    probes.incrementAndGet();
                    return false;
                }, Integer::intValue));
        assertEquals(36, probes.get());
    }

    @Test
    void queryNormalizationPreservesLocalizedNamesAndUsesRootLocale() {
        assertEquals("苹果 pie", RecipeViewGui.normalizeQuery("  苹果 PIE "));
        assertEquals(64, RecipeViewGui.normalizeQuery("a".repeat(65)).length());
    }

    private static PotFillPlan<Material> stew(PotFillPlan.Mode mode, ItemStack[] pot, ItemStack... storage) {
        return PotFillPlan.create(mode, List.of(Material.BEEF, Material.CARROT, Material.POTATO),
                (stack, ingredient) -> stack.getType() == ingredient, stack -> stack.getType() == Material.BOWL,
                CookingPotLayout.DEFAULT, pot, storage, 64);
    }

    @Test
    void onlyShiftRightCanRequestPartialIngredients() {
        for (ClickType click : ClickType.values()) {
            var actual = PotFillPlan.Mode.fromClick(click);
            switch (click) {
                case LEFT, RIGHT -> assertEquals(PotFillPlan.Mode.ONE, actual);
                case SHIFT_LEFT -> assertEquals(PotFillPlan.Mode.ALL, actual);
                case SHIFT_RIGHT -> assertEquals(PotFillPlan.Mode.PARTIAL, actual);
                default -> assertNull(actual);
            }
        }
    }

    @Test
    void noRefundOrBowlDebitForIncompleteNormalAndBulkClicks() {
        ItemStack[] pot = new ItemStack[9];
        pot[2] = new Stack(Material.APPLE, 3);
        var beef = new Stack(Material.BEEF, 4);
        var bowl = new Stack(Material.BOWL, 1);
        for (var mode : List.of(PotFillPlan.Mode.ONE, PotFillPlan.Mode.ALL)) {
            var result = stew(mode, pot, beef, bowl, null);
            assertEquals(PotFillPlan.Status.MISSING, result.status());
            assertEquals(List.of(Material.CARROT, Material.POTATO), result.missing());
            assertNull(result.pot());
            assertNull(result.storage());
            assertEquals(0, result.returned());
        }
        assertEquals(3, pot[2].getAmount());
        assertEquals(4, beef.getAmount());
        assertEquals(1, bowl.getAmount());
    }

    @Test
    void partialReturnsOnlyForeignInputsThenStopsWhenClickedAgain() {
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.BEEF, 3);
        pot[2] = new Stack(Material.APPLE, 4);
        pot[6] = new Stack(Material.BREAD, 2);
        pot[7] = new Stack(Material.BUCKET, 1);
        pot[8] = new Stack(Material.BREAD, 5);
        var apples = new Stack(Material.APPLE, 63);
        var carrots = new Stack(Material.CARROT, 12);
        var result = stew(PotFillPlan.Mode.PARTIAL, pot, apples, carrots, new Stack(Material.BOWL, 2), null);
        assertEquals(PotFillPlan.Status.READY, result.status());
        assertEquals(1, result.moved());
        assertEquals(4, result.returned());
        assertEquals(List.of(Material.POTATO), result.missing());
        assertEquals(64, result.storage()[0].getAmount());
        assertEquals(3, result.storage()[3].getAmount());
        assertEquals(11, result.storage()[1].getAmount());
        assertEquals(2, result.storage()[2].getAmount());
        assertEquals(3, result.pot()[0].getAmount());
        assertEquals(Material.CARROT, result.pot()[1].getType());
        assertNull(result.pot()[2]);
        for (int slot : List.of(6, 7, 8)) org.junit.jupiter.api.Assertions.assertSame(pot[slot], result.pot()[slot]);
        assertEquals(63, apples.getAmount());
        assertEquals(12, carrots.getAmount());
        assertEquals(4, pot[2].getAmount());
        assertEquals(PotFillPlan.Status.MISSING, stew(PotFillPlan.Mode.PARTIAL, result.pot(), result.storage()).status());
    }

    @Test
    void returnsMustFitBeforeAnyIngredientCanFreeASlot() {
        ItemStack[] pot = new ItemStack[9];
        pot[1] = new Stack(Material.APPLE, 2);
        var apples = new Stack(Material.APPLE, 63);
        var beef = new Stack(Material.BEEF, 1);
        for (var mode : PotFillPlan.Mode.values()) {
            var result = stew(mode, pot, beef, apples, new Stack(Material.CARROT, 1), new Stack(Material.POTATO, 1));
            assertEquals(PotFillPlan.Status.INVENTORY_FULL, result.status());
            assertNull(result.storage());
            assertNull(result.pot());
        }
        assertEquals(63, apples.getAmount());
        assertEquals(1, beef.getAmount());
        assertEquals(2, pot[1].getAmount());
    }

    @Test
    void refundRespectsComponentsAndStorageLimits() {
        var ordinary = new Stack(Material.APPLE, 1);
        var named = new Stack(Material.APPLE, 6, "named");
        ItemStack[] bag = {ordinary, null, null};
        assertEquals(true, PotFillPlan.refund(bag, named, 4));
        assertEquals(1, ordinary.getAmount());
        assertEquals(4, bag[1].getAmount());
        assertEquals(2, bag[2].getAmount());
        assertEquals(true, named.isSimilar(bag[1]) && named.isSimilar(bag[2]));
    }

    @Test
    void noUsefulBackpackInputCannotJustClearThePot() {
        ItemStack[] pot = new ItemStack[9];
        pot[2] = new Stack(Material.APPLE, 3);
        pot[3] = new Stack(Material.CARROT, 1);
        var result = stew(PotFillPlan.Mode.PARTIAL, pot, new Stack(Material.BOWL, 3), null);
        assertEquals(PotFillPlan.Status.MISSING, result.status());
        assertNull(result.pot());
        assertNull(result.storage());
    }

    @Test
    void completeRecipeReturnsForeignInputsAndUsesOnlyOneServingBowl() {
        for (var mode : PotFillPlan.Mode.values()) {
            ItemStack[] pot = new ItemStack[9];
            pot[0] = new Stack(Material.APPLE, 3);
            var result = stew(mode, pot, new Stack(Material.BEEF, 5), new Stack(Material.CARROT, 3),
                    new Stack(Material.POTATO, 2), new Stack(Material.BOWL, 4), null);
            assertEquals(PotFillPlan.Status.READY, result.status());
            assertEquals(mode == PotFillPlan.Mode.ALL ? 6 : 3, result.moved());
            assertEquals(3, result.returned());
            assertEquals(3, result.storage()[4].getAmount());
            assertEquals(Material.APPLE, result.storage()[4].getType());
            assertEquals(1, result.pot()[7].getAmount());
            assertEquals(3, result.storage()[3].getAmount());
        }
    }

    @Test
    void overflowingAdditionalBatchIsDiscardedWithoutPartialDebits() {
        var layout = CookingPotLayout.custom(2, 1, 1, 0);
        var result = PotFillPlan.create(PotFillPlan.Mode.ALL, List.of(Material.BEEF, Material.CARROT),
                (stack, ingredient) -> stack.getType() == ingredient, null, layout, new ItemStack[layout.size()],
                new ItemStack[]{new Stack(Material.BEEF, 4), new Stack(Material.CARROT, 1),
                        new Stack(Material.CARROT, 1, "named")}, 64);
        assertEquals(PotFillPlan.Status.READY, result.status());
        assertEquals(2, result.moved());
        assertEquals(1, result.pot()[0].getAmount());
        assertEquals(3, result.storage()[0].getAmount());
        assertNull(result.storage()[1]);
        assertEquals(1, result.storage()[2].getAmount());
    }

    @Test
    void servingBowlCannotBeDebitedTwiceOrTakenFromRefund() {
        var layout = CookingPotLayout.custom(1, 1, 1, 1);
        var result = PotFillPlan.create(PotFillPlan.Mode.ALL, List.of(Material.BOWL),
                (stack, ingredient) -> stack.getType() == ingredient, stack -> stack.getType() == Material.BOWL,
                layout, new ItemStack[layout.size()], new ItemStack[]{new Stack(Material.BOWL, 4)}, 64);
        assertEquals(3, result.pot()[0].getAmount());
        assertEquals(1, result.pot()[3].getAmount());
        assertNull(result.storage()[0]);
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.BOWL, 3);
        var stew = stew(PotFillPlan.Mode.ONE, pot, new Stack(Material.BEEF, 1), new Stack(Material.CARROT, 1),
                new Stack(Material.POTATO, 1), null);
        assertNull(stew.pot()[7]);
        assertEquals(3, stew.storage()[3].getAmount());
    }

    @Test
    void mixedInventoriesConserveEveryItemVariantAndOnlyPublishWholeBulkBatches() {
        var random = new java.util.Random(82317);
        var types = List.of(Material.BEEF, Material.CARROT, Material.POTATO, Material.APPLE, Material.BOWL);
        for (int trial = 0; trial < 300; trial++) {
            ItemStack[] pot = new ItemStack[9];
            ItemStack[] storage = new ItemStack[12];
            for (var slots : List.of(pot, storage)) {
                for (int i = 0; i < slots.length; i++) {
                    if (random.nextInt(4) > 0) slots[i] = new Stack(types.get(random.nextInt(types.size())),
                            1 + random.nextInt(8), random.nextBoolean() ? "" : "special");
                }
            }
            var before = totals(pot, storage);
            for (var mode : PotFillPlan.Mode.values()) {
                var plan = stew(mode, pot, storage);
                assertEquals(before, totals(pot, storage));
                if (plan.status() != PotFillPlan.Status.READY) {
                    assertNull(plan.pot());
                    assertNull(plan.storage());
                    continue;
                }
                assertEquals(before, totals(plan.pot(), plan.storage()));
                if (mode != PotFillPlan.Mode.PARTIAL) assertEquals(List.of(), plan.missing());
                for (int slot : CookingPotLayout.DEFAULT.inputSlots()) {
                    ItemStack stack = plan.pot()[slot];
                    if (stack != null) assertEquals(true, types.subList(0, 3).contains(stack.getType()));
                }
            }
        }
    }

    @Test
    void plannedPotUsesTheProductionMatcherToRejectAWinningAlternative() {
        CookingPotRecipe selected = recipe("mushroom_rice", 0,
                "minecraft:brown_mushroom", "minecraft:red_mushroom", "#c:crops/rice", "minecraft:carrot|minecraft:potato");
        CookingPotRecipe stew = recipe("mushroom_stew", 10,
                "minecraft:red_mushroom", "minecraft:brown_mushroom");
        var manager = new SimulatedCookingPotRecipes(List.of(stew, selected), List.of());
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.RED_MUSHROOM, 1);
        pot[1] = new Stack(Material.BROWN_MUSHROOM, 1);
        pot[7] = new Stack(Material.BOWL, 1);

        assertEquals(stew, PotFillValidation.winningRecipe(manager, pot, CookingPotLayout.DEFAULT, null));
        assertSame(pot[7], manager.receivedContainer);

        ItemStack[] storage = {pot[0], pot[1], pot[7], null};
        ItemStack[] empty = new ItemStack[9];
        var rejected = checked(manager, selected, PotFillPlan.Mode.PARTIAL, empty, storage);
        assertNull(rejected.plan());
        assertSame(stew, rejected.conflict());
        assertTrue(totals(empty).isEmpty());
        assertSame(pot[0], storage[0]);
        assertSame(pot[1], storage[1]);
        assertSame(pot[7], storage[2]);
        assertEquals(totals(pot), totals(storage));

        ItemStack[] brown = {new Stack(Material.BROWN_MUSHROOM, 1), null};
        var safe = checked(manager, selected, PotFillPlan.Mode.PARTIAL, empty, brown).plan();
        assertEquals(PotFillPlan.Status.READY, safe.status());
        assertEquals(1, safe.moved());
        assertEquals(3, safe.missing().size());
        assertEquals(Material.BROWN_MUSHROOM, safe.pot()[0].getType());
        assertNull(safe.storage()[0]);
        assertEquals(totals(brown), totals(safe.pot(), safe.storage()));
    }

    @Test
    void exactSelectedLayoutWinsOverARecipeThatNeedsMoreRepeatedInputs() {
        CookingPotRecipe selected = recipe("fried_rice", 0,
                "minecraft:carrot", "minecraft:potato");
        CookingPotRecipe repeated = recipe("large_rice", 20,
                "minecraft:carrot", "minecraft:carrot", "minecraft:potato", "minecraft:potato");
        var manager = new SimulatedCookingPotRecipes(List.of(repeated, selected), List.of());
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.CARROT, 2);
        pot[1] = new Stack(Material.POTATO, 2);

        assertEquals(selected, PotFillValidation.winningRecipe(manager, pot, CookingPotLayout.DEFAULT, null));
        ItemStack[] spread = {new Stack(Material.CARROT, 1), new Stack(Material.POTATO, 1),
                new Stack(Material.CARROT, 1), new Stack(Material.POTATO, 1), null, null, null, null, null};
        assertSame(repeated, PotFillValidation.winningRecipe(manager, spread, CookingPotLayout.DEFAULT, null));
        ItemStack[] storage = {pot[0], pot[1]};
        var bulk = checked(manager, selected, PotFillPlan.Mode.ALL, new ItemStack[9], storage).plan();
        assertEquals(4, bulk.moved());
        assertEquals(2, bulk.pot()[0].getAmount());
        assertEquals(2, bulk.pot()[1].getAmount());
        assertNull(bulk.pot()[2]);
        assertEquals(totals(storage), totals(bulk.pot(), bulk.storage()));
        assertSame(selected, PotFillValidation.winningRecipe(manager, bulk.pot(), CookingPotLayout.DEFAULT, null));
        bulk.pot()[0].setAmount(1);
        bulk.pot()[1].setAmount(1);
        assertSame(selected, PotFillValidation.winningRecipe(manager, bulk.pot(), CookingPotLayout.DEFAULT, null));
        assertEquals(2, storage[0].getAmount());
        assertEquals(2, storage[1].getAmount());
    }

    @Test
    void simulatedRiceTagRejectsCookedRiceBeforeRefundsOrContainerChanges() {
        var selected = recipe("fried_rice", 0, "#c:crops/rice", "#c:eggs", "#c:crops/carrot", "#c:crops/onion");
        var rice = recipe("cooked_rice", 0, "#c:crops/rice");
        var manager = new SimulatedCookingPotRecipes(List.of(rice, selected), List.of());
        ItemStack[] storage = {new Stack(Material.WHEAT, 1), new Stack(Material.BOWL, 3), null};
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.APPLE, 2, "named");
        pot[6] = new Stack(Material.BREAD, 2);
        pot[7] = new Stack(Material.BOWL, 1);
        pot[8] = new Stack(Material.BEEF, 2);
        var before = totals(pot, storage);
        var rejected = checked(manager, selected, PotFillPlan.Mode.PARTIAL, pot, storage);
        assertNull(rejected.plan());
        assertSame(rice, rejected.conflict());
        assertEquals(before, totals(pot, storage));
        assertEquals(Material.APPLE, pot[0].getType());
        assertEquals(Material.BREAD, pot[6].getType());
        assertEquals(Material.BOWL, pot[7].getType());
        assertEquals(Material.BEEF, pot[8].getType());
        assertEquals(Material.WHEAT, storage[0].getType());
        assertNull(storage[2]);
    }

    @Test
    void matchingUsesTheEffectiveGroupAndRejectsRepublishedSnapshotsEvenWithIdenticalObjects() {
        var selected = recipe("same", 0, "minecraft:potato", "minecraft:carrot");
        var fallback = recipe("same", 0, "minecraft:carrot");
        var manager = new SimulatedCookingPotRecipes(List.of(fallback), List.of(selected));
        var pot = new ItemStack[9];
        ItemStack[] storage = {new Stack(Material.CARROT, 1), null};
        var other = checked(manager, selected, PotFillPlan.Mode.PARTIAL, pot, storage);
        assertSame(fallback, other.conflict());
        assertNull(other.plan());
        storage[1] = new Stack(Material.POTATO, 1);
        assertEquals(PotFillPlan.Status.READY, checked(manager, selected, PotFillPlan.Mode.ONE, pot, storage).plan().status());
        manager.republishOnNextMatch = true;
        var stale = checked(manager, selected, PotFillPlan.Mode.ONE, pot, storage);
        assertNull(stale.plan());
        assertNull(stale.conflict());
        assertTrue(totals(pot).isEmpty());
        assertEquals(1, storage[0].getAmount());
        assertEquals(1, storage[1].getAmount());
    }

    @Test
    void laterDishesAreRejectedAndAConflictingExpansionRetainsTheSafePrefix() {
        var selected = recipe("meal", 0, "minecraft:carrot", "minecraft:potato");
        var leftover = recipe("leftover", 0, "minecraft:carrot");
        var expanded = recipe("expanded", 10, "minecraft:carrot", "minecraft:carrot", "minecraft:potato");
        var manager = new SimulatedCookingPotRecipes(List.of(expanded, selected, leftover), List.of());
        ItemStack[] pot = new ItemStack[9];
        pot[2] = new Stack(Material.CARROT, 2);
        ItemStack[] one = {new Stack(Material.POTATO, 1)};
        var rejected = checked(manager, selected, PotFillPlan.Mode.ONE, pot, one);
        assertNull(rejected.plan());
        assertSame(leftover, rejected.conflict());
        assertEquals(2, pot[2].getAmount());
        assertEquals(1, one[0].getAmount());

        ItemStack[] storage = {new Stack(Material.CARROT, 3), new Stack(Material.POTATO, 4),
                new Stack(Material.CARROT, 1, "named")};
        var safe = checked(manager, selected, PotFillPlan.Mode.ALL, new ItemStack[9], storage).plan();
        assertEquals(6, safe.moved());
        assertEquals(3, safe.pot()[0].getAmount());
        assertEquals(3, safe.pot()[1].getAmount());
        assertNull(safe.pot()[2]);
        assertEquals(1, safe.storage()[1].getAmount());
        assertTrue(safe.storage()[2].isSimilar(storage[2]));
        assertEquals(totals(storage), totals(safe.pot(), safe.storage()));
    }

    @Test
    void sharedStacksSkipEquivalentRoundsAndStillCheckTheFinalLeftover() {
        var selected = recipe("meal", 0, "minecraft:carrot", "minecraft:carrot", "minecraft:potato");
        var leftover = recipe("potato", 0, "minecraft:potato");
        ItemStack[] pot = new ItemStack[9];
        pot[0] = new Stack(Material.CARROT, 64);
        pot[1] = new Stack(Material.POTATO, 32);
        pot[2] = new Stack(Material.POTATO, 1, "named");
        var before = totals(pot);
        var manager = new SimulatedCookingPotRecipes(List.of(selected), List.of());
        var safe = checked(manager, selected, PotFillPlan.Mode.ALL, pot, new ItemStack[0]).plan();
        assertEquals(PotFillPlan.Status.READY, safe.status());
        assertEquals(32, safe.batches());
        assertEquals(before, totals(safe.pot(), safe.storage()));
        assertTrue(manager.lookups <= 4);

        var alternatives = new SimulatedCookingPotRecipes(List.of(selected, leftover), List.of());
        var rejected = checked(alternatives, selected, PotFillPlan.Mode.ONE, pot, new ItemStack[0]);
        assertNull(rejected.plan());
        assertSame(leftover, rejected.conflict());
        assertTrue(alternatives.lookups <= 4);
        assertEquals(before, totals(pot));
    }

    @Test
    void bulkFillsUnevenExistingStacksWithoutCountingUnusableLeftovers() {
        var selected = recipe("sauce", 0, "minecraft:carrot", "minecraft:carrot");
        var manager = new SimulatedCookingPotRecipes(List.of(selected), List.of());
        for (int start = 0; start < 2; start++) {
            ItemStack[] pot = new ItemStack[9];
            pot[0] = new Stack(Material.CARROT, 8);
            if (start > 0) pot[1] = new Stack(Material.CARROT, start);
            ItemStack[] bag = {new Stack(Material.CARROT, 4 - start)};
            var safe = checked(manager, selected, PotFillPlan.Mode.ALL, pot, bag).plan();
            assertEquals(4, safe.batches());
            assertEquals(4 - start, safe.moved());
            assertEquals(8, safe.pot()[0].getAmount());
            assertEquals(4, safe.pot()[1].getAmount());
            assertNull(safe.storage()[0]);
            assertEquals(totals(pot, bag), totals(safe.pot(), safe.storage()));
        }
    }

    @Test
    void bulkAppleCiderUsesOneAppleFromEachOccupiedSlotBeforeChargingForAnotherBatch() {
        var cider = recipe("apple_cider", 0, "minecraft:apple", "minecraft:apple", "minecraft:sugar");
        var manager = new SimulatedCookingPotRecipes(List.of(cider), List.of());
        for (int apples : new int[]{1, 3}) {
            ItemStack[] pot = new ItemStack[9];
            pot[0] = new Stack(Material.APPLE, 8);
            pot[1] = new Stack(Material.APPLE, 1);
            pot[2] = new Stack(Material.SUGAR, 1);
            int sugar = apples == 1 ? 1 : 5;
            ItemStack[] bag = {new Stack(Material.APPLE, apples), new Stack(Material.SUGAR, sugar)};
            var before = totals(pot, bag);
            var safe = checked(manager, cider, PotFillPlan.Mode.ALL, pot, bag).plan();
            assertEquals(1 + apples, safe.batches());
            assertEquals(2 * apples, safe.moved());
            assertEquals(8, safe.pot()[0].getAmount());
            assertEquals(1 + apples, safe.pot()[1].getAmount());
            assertEquals(1 + apples, safe.pot()[2].getAmount());
            assertNull(safe.storage()[0]);
            if (apples == 1) assertNull(safe.storage()[1]);
            else assertEquals(2, safe.storage()[1].getAmount());
            assertEquals(before, totals(safe.pot(), safe.storage()));
            assertEquals(before, totals(pot, bag));
        }
    }

    @Test
    void bulkFillsRespectUnstackableIngredientsAndSmallerStackLimits() {
        var selected = recipe("batter", 0, "minecraft:milk_bucket", "minecraft:egg");
        var manager = new SimulatedCookingPotRecipes(List.of(selected), List.of());
        var pot = new ItemStack[9];
        ItemStack[] storage = {new Stack(Material.MILK_BUCKET, 1), new Stack(Material.MILK_BUCKET, 1),
                new Stack(Material.EGG, 16)};
        var safe = checked(manager, selected, PotFillPlan.Mode.ALL, pot, storage).plan();
        assertEquals(2, safe.batches());
        assertEquals(Material.MILK_BUCKET, safe.pot()[0].getType());
        assertEquals(1, safe.pot()[0].getAmount());
        assertEquals(Material.MILK_BUCKET, safe.pot()[2].getType());
        assertEquals(1, safe.pot()[2].getAmount());
        assertEquals(2, safe.pot()[1].getAmount());
        assertEquals(14, safe.storage()[2].getAmount());
        assertEquals(totals(storage), totals(safe.pot(), safe.storage()));

        var eggs = recipe("eggs", 0, "minecraft:egg");
        var other = new SimulatedCookingPotRecipes(List.of(eggs), List.of());
        ItemStack[] full = {new Stack(Material.EGG, 16), new Stack(Material.EGG, 1)};
        var split = checked(other, eggs, PotFillPlan.Mode.ALL, pot, full).plan();
        assertEquals(17, split.batches());
        assertEquals(16, split.pot()[0].getAmount());
        assertEquals(1, split.pot()[1].getAmount());
        assertEquals(totals(full), totals(split.pot(), split.storage()));
    }

    @Test
    void repeatedIngredientsAndOverlappingTagsPreserveIndependentSlotsOnCustomLayouts() {
        var recipe = recipe("large", 0, "#c:vegetables", "minecraft:carrot", "minecraft:carrot");
        var manager = new SimulatedCookingPotRecipes(List.of(recipe), List.of());
        var layout = new CookingPotLayout(new int[]{3, 1, 4, 7}, new int[]{0}, new int[]{6}, new int[]{2, 5});
        ItemStack[] pot = new ItemStack[layout.size()];
        pot[5] = new Stack(Material.BOWL, 2);
        ItemStack[] storage = {new Stack(Material.POTATO, 32), new Stack(Material.CARROT, 64)};
        var safe = PotFillValidation.planFill(manager, manager.recipeGeneration(), null, recipe,
                PotFillPlan.Mode.ALL, layout, pot, storage, 64, null).plan();
        assertEquals(96, safe.moved());
        assertSame(pot[5], manager.receivedContainer);
        assertEquals(1, manager.lookups);
        assertEquals(32, safe.pot()[3].getAmount());
        assertEquals(32, safe.pot()[1].getAmount());
        assertEquals(32, safe.pot()[4].getAmount());
        assertNull(safe.pot()[7]);
        assertEquals(totals(pot, storage), totals(safe.pot(), safe.storage()));
    }

    @Test
    void clearingFavoritesLeavesRecentEntriesAndAllowsAFullHiddenListToRecover() {
        var config = new YamlConfiguration();
        config.set("recipe-favorites.enabled", true);
        RecipeModules.reload(config);
        try {
            checkBookmarkStorage(config);
        } finally {
            RecipeModules.reset();
        }
    }

    private void checkBookmarkStorage(YamlConfiguration config) {
        Map<NamespacedKey, Object> values = new HashMap<>();
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(), new Class<?>[]{PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> {
                        values.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "getOrDefault" -> values.getOrDefault(args[0], args[2]);
                    case "remove" -> {
                        values.remove(args[0]);
                        yield null;
                    }
                    default -> defaultValue(method.getReturnType());
                });
        UUID id = UUID.randomUUID();
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getPersistentDataContainer" -> {
                        assertTrue(RecipeModules.current().favorites(), "disabled bookmarks must not access player data");
                        yield pdc;
                    }
                    default -> defaultValue(method.getReturnType());
                });
        RecipeBookmarks bookmarks = new RecipeBookmarks(true);
        for (int i = 0; i < 64; i++) assertTrue(bookmarks.toggle(player, "recipe-" + i));
        assertFalse(bookmarks.toggle(player, "recipe-overflow"));
        bookmarks.remember(player, "recent");
        var before = bookmarks.favoriteSnapshot(player);
        RecipeModules.reset();
        assertTrue(bookmarks.favoriteSnapshot(player).isEmpty());
        assertTrue(bookmarks.read(player, RecipeBookmarks.View.RECENT).isEmpty());
        assertFalse(bookmarks.toggle(player, "recipe-0"));
        assertFalse(bookmarks.clearFavorites(player, before));
        bookmarks.remember(player, "untracked");
        RecipeModules.reload(config);
        assertEquals(before, bookmarks.favoriteSnapshot(player));
        assertEquals(List.of("recent"), bookmarks.read(player, RecipeBookmarks.View.RECENT));
        assertTrue(bookmarks.clearFavorites(player));
        assertEquals(0, bookmarks.favoriteCount(player));
        assertEquals(List.of("recent"), bookmarks.read(player, RecipeBookmarks.View.RECENT));
        assertTrue(bookmarks.toggle(player, "recipe-new"));
    }

    private static PotFillValidation checked(CookingPotRecipeManager manager, CookingPotRecipe selected,
                                                        PotFillPlan.Mode mode, ItemStack[] pot, ItemStack[] storage) {
        return PotFillValidation.planFill(manager, manager.recipeGeneration(), SimulatedCookingPotRecipes.GROUP,
                selected, mode, CookingPotLayout.DEFAULT, pot, storage, 64, stack -> stack.getType() == Material.BOWL);
    }

    private static CookingPotRecipe recipe(String id, int priority, String... ingredients) {
        return new CookingPotRecipe(id, java.util.Arrays.stream(ingredients)
                .map(RecipeIngredientDisplayTest::ingredient).toList(), null, false, null,
                0.0F, 100, null, priority);
    }

    private static RecipeIngredient ingredient(String value) {
        if (value.startsWith("#")) return new RecipeIngredient.Tag(Key.of(value.substring(1)));
        if (value.contains("|")) return new RecipeIngredient.Choice(java.util.Arrays.stream(value.split("\\|"))
                .map(RecipeIngredientDisplayTest::ingredient).toList());
        return new RecipeIngredient.Item(Key.of(value));
    }

    private static java.util.Map<String, Integer> totals(ItemStack[]... arrays) {
        var totals = new java.util.TreeMap<String, Integer>();
        for (var slots : arrays) for (var stack : slots) {
            if (stack == null) continue;
            assertEquals(true, stack.getAmount() > 0 && stack.getAmount() <= stack.getMaxStackSize());
            totals.merge(stack.getType().name() + ((Stack) stack).name, stack.getAmount(), Integer::sum);
        }
        return totals;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0F;
        if (type == double.class) return 0.0D;
        if (type == char.class) return '\0';
        return null;
    }

    private static final class Stack extends ItemStack {
        private final Material material;
        private int amount;

        private final String name;

        Stack(Material material, int amount) {
            this(material, amount, "");
        }

        Stack(Material material, int amount, String name) {
            this.name = name;
            this.material = material;
            this.amount = amount;
        }

        @Override public Material getType() { return material; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int value) { amount = value; }
        @Override public int getMaxStackSize() {
            return switch (material) {
                case MILK_BUCKET -> 1;
                case EGG -> 16;
                default -> 64;
            };
        }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof Stack s && material == s.material && name.equals(s.name); }
        @Override public boolean isEmpty() { return material == Material.AIR || amount <= 0; }
        @Override public ItemStack clone() { return new Stack(material, amount, name); }
    }

    @Test
    void mergedTagPreviewChecksEachSourceAgainstTheSameExclusionsBeforeSearching() {
        Key vegetables = Key.of("pack:vegetables");
        Key avoided = Key.of("c:avoid");
        Key potato = Key.of("minecraft:potato");
        var ingredient = new RecipeIngredient.Tag(vegetables, Set.of(potato), Set.of(avoided));
        var candidates = new java.util.LinkedHashMap<String, ItemStack>();
        candidates.put("pack:red", new Stack(Material.BEETROOT, 1, "pack:red"));
        candidates.put("minecraft:potato", new Stack(Material.POTATO, 1, "minecraft:potato"));
        candidates.put("pack:green", new Stack(Material.CARROT, 1, "pack:green"));
        AtomicInteger checks = new AtomicInteger();
        RecipeIngredientIcons.filterTagExclusions(candidates.values(), ingredient, (item, key, items, tags) -> {
            checks.incrementAndGet();
            assertEquals(vegetables, key);
            assertEquals(Set.of(potato), items);
            assertEquals(Set.of(avoided), tags);
            String id = ((Stack) item).name;
            return !items.contains(Key.of(id)) && !(tags.contains(avoided) && id.equals("pack:red"));
        });
        assertEquals(3, checks.get());
        assertEquals(Set.of("pack:green"), candidates.keySet());
        assertFalse(RecipeIngredientIcons.matchesTagPreview(List.copyOf(candidates.values()), 4,
                item -> ((Stack) item).name.equals("pack:red")));
        RecipeIngredientIcons.filterTagExclusions(candidates.values(), new RecipeIngredient.Tag(vegetables),
                (item, key, items, tags) -> { throw new AssertionError("no exclusions to check"); });
    }

    @Test
    void tagSearchOnlyReadsPreviewTemplatesAndStopsAtTheFirstHit() {
        List<ItemStack> options = List.of(new Stack(Material.CARROT, 1), new Stack(Material.POTATO, 1),
                new Stack(Material.WHEAT, 1), new Stack(Material.BEETROOT, 1), new Stack(Material.APPLE, 1));
        AtomicInteger reads = new AtomicInteger();
        assertFalse(RecipeIngredientIcons.matchesTagPreview(options, 4, stack -> {
            assertSame(options.get(reads.getAndIncrement()), stack);
            return stack.getType() == Material.APPLE;
        }));
        assertEquals(4, reads.get());
        reads.set(0);
        assertTrue(RecipeIngredientIcons.matchesTagPreview(options, 4, stack -> {
            reads.incrementAndGet();
            return stack.getType() == Material.POTATO;
        }));
        assertEquals(2, reads.get());
    }
}
