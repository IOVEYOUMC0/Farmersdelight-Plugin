package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import org.bukkit.event.inventory.ClickType;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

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
    void sharedListHintsNeverShowFavoritesInTheEditor() {
        assertEquals(RecipeListRenderer.Hint.EDIT, RecipeListRenderer.Hint.forViewer(true, true));
        assertEquals(RecipeListRenderer.Hint.EDIT, RecipeListRenderer.Hint.forViewer(true, false));
        assertEquals(RecipeListRenderer.Hint.SAVE, RecipeListRenderer.Hint.forViewer(false, false));
        assertEquals(RecipeListRenderer.Hint.REMOVE, RecipeListRenderer.Hint.forViewer(false, true));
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

    private static java.util.Map<String, Integer> totals(ItemStack[]... arrays) {
        var totals = new java.util.TreeMap<String, Integer>();
        for (var slots : arrays) for (var stack : slots) {
            if (stack == null) continue;
            assertEquals(true, stack.getAmount() > 0 && stack.getAmount() <= stack.getMaxStackSize());
            totals.merge(stack.getType().name() + ((Stack) stack).name, stack.getAmount(), Integer::sum);
        }
        return totals;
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
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof Stack s && material == s.material && name.equals(s.name); }
        @Override public boolean isEmpty() { return material == Material.AIR || amount <= 0; }
        @Override public ItemStack clone() { return new Stack(material, amount, name); }
    }
}
