package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.gui.PlanCalculator.Input;
import com.huidu.farmersdelight.gui.PlanCalculator.Part;
import com.huidu.farmersdelight.gui.PlanCalculator.Quantity;
import com.huidu.farmersdelight.gui.PlanCalculator.Role;
import com.huidu.farmersdelight.gui.PlanCalculator.Route;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe.ToolRequirement;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PlanCalculatorTest {
    private static JumpTarget target(String id) { return new JumpTarget("test:station", id); }
    private static Quantity q(int id, int amount) { return new Quantity(id, amount); }
    private static Route step(int product, int count, Quantity... children) {
        return new Route(target("node_" + product), product, List.of(q(product, count)), List.of(children));
    }
    private static Part material(Route route, Integer... slots) { return new Part(Role.MATERIAL, List.of(slots), route); }
    private static Input graph(Route root, int count, List<Integer> stock, Part... parts) {
        return new Input(root, count, false, List.of(parts), stock, Collections.nCopies(stock.size(), 1), 8, 256);
    }

    @Test
    void overlappingChoiceTagAndExactMatchShareOneCarrot() {
        var root = step(9, 1, q(0, 1), q(1, 1));
        var single = PlanCalculator.calculate(graph(root, 1, List.of(1), material(null, 0), material(null, 0)));
        assertEquals(50, single.percent());
        assertEquals(1, single.missing());
        assertFalse(single.ready());
        var moved = PlanCalculator.calculate(graph(root, 1, List.of(1, 1), material(null, 0, 1), material(null, 0)));
        assertTrue(moved.ready());
        assertEquals(2, moved.allocated());
        var tooMuch = PlanCalculator.calculate(graph(root, 1, List.of(64), material(null, 0), material(null)));
        assertEquals(1, tooMuch.allocated());
    }

    @Test
    void anExpandableExactItemYieldsStockToALeafRegardlessOfOrder() {
        for (var root : List.of(step(9, 1, q(0, 1), q(1, 1)), step(9, 1, q(1, 1), q(0, 1)))) {
            var exact = material(step(0, 1, q(2, 1)), 0);
            var tag = material(null, 0);
            var base = material(null, 1);
            var result = PlanCalculator.calculate(graph(root, 1, List.of(1, 1), exact, tag, base));
            assertTrue(result.ready());
            assertEquals(2, result.allocated());
            assertEquals(2, result.needed());
            assertEquals(1, result.lines().stream().filter(row -> row.index() == 0).findFirst().orElseThrow().batches());
            assertFalse(PlanCalculator.calculate(graph(root, 1, List.of(1, 0), exact, tag, base)).ready());
        }
    }

    @Test
    void sameLookingAxeSelectorsKeepAllTheirExclusions() {
        Key axe = Key.of("farmersdelight:axe_dig");
        var unrestricted = PlanCapture.Key.tool(List.of(new ToolRequirement(axe)));
        var noIron = PlanCapture.Key.tool(List.of(new ToolRequirement(
                axe, Set.of(Key.of("minecraft:iron_axe")), Set.of())));
        var noRare = PlanCapture.Key.tool(List.of(new ToolRequirement(
                axe, Set.of(), Set.of(Key.of("example:rare_tools")))));
        assertEquals(unrestricted.ingredient(), noIron.ingredient(), "same display expression");
        assertEquals(3, Set.of(unrestricted, noIron, noRare).size());
        assertEquals(noIron, PlanCapture.Key.tool(noIron.tools()));
    }

    @Test
    void containerKeysKeepComponentsButIgnoreStackSize() {
        class Bowl extends ItemStack {
            final String name;
            final int amount;
            Bowl(String name, int amount) { this.name = name; this.amount = amount; }
            @Override public ItemStack asOne() { return new Bowl(name, 1); }
            @Override public boolean equals(Object other) {
                return other instanceof Bowl bowl && bowl.name.equals(name) && amount == bowl.amount;
            }
            @Override public int hashCode() { return name.hashCode() * 31 + amount; }
        }
        var plain = PlanCapture.Key.container("minecraft:bowl", new Bowl("", 1));
        assertEquals(plain, PlanCapture.Key.container("minecraft:bowl", new Bowl("", 20)));
        assertNotEquals(plain, PlanCapture.Key.container("minecraft:bowl", new Bowl("rare", 1)));
        assertNotEquals(PlanCapture.Key.container("example:bowl", null),
                PlanCapture.Key.container("another:bowl", null));
    }

    @Test
    void assignedReportsMovableAmountsAfterDisplacementAndExcludesReservations() {
        var amounts = new IngredientMatching.Amounts(List.of(1, 2), List.of(List.of(0, 1), List.of(0), List.of(1)));
        assertEquals(1, amounts.take(0, 1));
        assertEquals(1, amounts.assigned(0, 0));
        assertEquals(1, amounts.take(1, 1));
        assertEquals(0, amounts.assigned(0, 0));
        assertEquals(1, amounts.assigned(0, 1));
        assertEquals(1, amounts.assigned(1, 0));
        assertEquals(1, amounts.reserve(2));
        assertEquals(0, amounts.assigned(2, 1));
        assertEquals(0, amounts.take(0, 1));
    }

    @Test
    void containerCompetesWithAllOtherDemandsAndServesEveryProducedUnit() {
        var root = step(9, 3, q(0, 1), q(1, 3));
        var result = PlanCalculator.calculate(graph(root, 4, List.of(7), material(null, 0),
                new Part(Role.CONTAINER, List.of(0), null)));
        assertEquals(2, result.batches());
        assertEquals(8, result.needed());
        assertEquals(7, result.allocated());
        assertEquals(1, result.missing());
        assertEquals(Map.of(9, 2), result.leftovers());
    }

    @Test
    void sharedSubrecipeMergedBeforeBatchRoundingEvenWithUnequalDepth() {
        // Two branches of lengths 1 and 2 consume the same intermediate, plus a direct demand.
        var root = step(9, 1, q(0, 1), q(1, 1), q(3, 1));
        var result = PlanCalculator.calculate(graph(root, 1, List.of(1, 2),
                material(step(0, 1, q(3, 1))), material(step(1, 1, q(2, 1))),
                material(step(2, 1, q(3, 1))), material(step(3, 2, q(4, 2)), 0),
                material(null, 1)));
        var intermediate = result.lines().stream().filter(row -> row.index() == 3).findFirst().orElseThrow();
        assertEquals(3, intermediate.needed());
        assertEquals(1, intermediate.allocated());
        assertEquals(1, intermediate.batches());
        assertTrue(result.ready());
        assertEquals(3, result.needed());
        assertTrue(result.leftovers().isEmpty());
    }

    @Test
    void repeatedMaterialAndReturnedContainerDoNotCreateFreeInputs() {
        var root = new Route(target("food"), 9, List.of(q(9, 1), q(7, 1)),
                List.of(q(0, 1), q(0, 1), q(1, 1)));
        var result = PlanCalculator.calculate(graph(root, 2, List.of(2), material(null, 0), material(null, 0)));
        assertEquals(6, result.needed());
        assertEquals(4, result.missing());
        assertEquals(2, result.leftovers().get(7));
        assertEquals(2, result.lines().size());
    }

    @Test
    void deterministicByproductsCoverAnotherBranchOnlyOnce() {
        var outputs = List.of(q(1, 2), q(2, 1));
        var first = new Route(target("cut"), 1, outputs, List.of(q(2, 1)));
        var second = new Route(target("cut"), 2, outputs, List.of(q(2, 1)));
        var result = PlanCalculator.calculate(graph(step(9, 1, q(0, 3), q(1, 2)), 1,
                List.of(2), material(first), material(second), material(null, 0)));
        assertEquals(2, result.needed());
        assertTrue(result.ready());
        assertEquals(Map.of(1, 1), result.leftovers());
    }

    @Test
    void zeroOrProbabilityOutputsNeverSupplyASubrecipe() {
        assertFalse(PlanCapture.guaranteed(0));
        assertFalse(PlanCapture.guaranteed(0.999));
        assertFalse(PlanCapture.guaranteed(Double.NaN));
        assertFalse(PlanCapture.guaranteed(Double.POSITIVE_INFINITY));
        assertTrue(PlanCapture.guaranteed(1));
        assertThrows(IllegalArgumentException.class, () -> q(1, 0));
    }

    @Test
    void legacyAddonEstimatesNeverAnnounceReadyEvenWhenEveryVisibleInputIsPresent() {
        ViewableRecipe legacy = new ViewableRecipe() {
            public String id() { return "legacy"; }
            public List<ItemStack> inputs() { return List.of(); }
            public ItemStack result() { return null; }
        };
        assertFalse(legacy.deterministicPlanning());
        var result = PlanCalculator.calculate(new Input(step(1, 1, q(0, 1)), 1, true,
                List.of(material(null, 0)), List.of(1), List.of(1), 8, 16));
        assertEquals(100, result.percent());
        assertFalse(result.ready());
    }

    @Test
    void cycleStopsAtTheBackEdgeAndKeepsIndependentBranches() {
        var root = step(9, 1, q(0, 1), q(2, 1));
        var result = PlanCalculator.calculate(graph(root, 1, List.of(1),
                material(step(0, 1, q(1, 1))), material(step(1, 1, q(0, 1))),
                material(null, 0)));
        assertEquals(1, result.lines().stream().filter(PlanCalculator.Line::blocked).count());
        assertTrue(result.lines().stream().anyMatch(row -> row.blocked() && row.index() == 1));
        assertEquals(1, result.missing());
        assertEquals(2, result.needed());
    }

    @Test
    void onlyOneReservationPerReusableToolUntilItsDurabilityRunsOut() {
        var root = step(9, 1, q(0, 1), q(1, 1));
        var parts = List.of(new Part(Role.TOOL, List.of(0, 1), null), material(null, 0, 1, 2));
        var result = PlanCalculator.calculate(new Input(root, 6, false, parts,
                List.of(1, 1, 5), List.of(4, 2, 1), 8, 16));
        assertEquals(2, result.lines().getFirst().needed());
        assertEquals(1, result.missing(), "both tools were reserved");
        var reusable = PlanCalculator.calculate(new Input(root, 6, false, parts,
                List.of(1, 1, 5), List.of(6, 2, 1), 8, 16));
        assertEquals(1, reusable.lines().getFirst().needed());
        assertTrue(reusable.ready());
    }

    @Test
    void differentToolExpressionsShareOnlyRemainingDurabilityOfAcceptedStacks() {
        var root = step(9, 1, q(0, 2), q(1, 3));
        var exact = new Part(Role.TOOL, List.of(0), null);
        var tag = new Part(Role.TOOL, List.of(0, 1), null);
        var parts = List.of(exact, tag);
        var shared = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 0), List.of(5, 3), 8, 16));
        assertTrue(shared.ready());
        assertEquals(1, shared.needed());
        assertEquals(1, shared.allocated());
        assertEquals(3, shared.lines().getLast().uses());
        var worn = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 0), List.of(4, 3), 8, 16));
        assertEquals(1, worn.missing());
        assertFalse(worn.ready());
        var different = PlanCalculator.calculate(new Input(root, 1, false,
                List.of(exact, new Part(Role.TOOL, List.of(1), null)),
                List.of(1, 0), List.of(Integer.MAX_VALUE, 3), 8, 16));
        assertFalse(different.ready());
    }

    @Test
    void broadToolCanMoveOffTheOnlyExactBladeAndOutOfAConsumableSlot() {
        var root = step(9, 1, q(0, 1), q(1, 1));
        var broad = new Part(Role.TOOL, List.of(0, 1), null);
        var exact = new Part(Role.TOOL, List.of(0), null);
        for (Part other : List.of(exact, material(null, 0), new Part(Role.CONTAINER, List.of(0), null))) {
            var result = PlanCalculator.calculate(graph(root, 1, List.of(1, 1), broad, other));
            assertTrue(result.ready(), other.role().name());
            assertEquals(2, result.allocated());
            assertFalse(PlanCalculator.calculate(graph(root, 1, List.of(1, 0), broad, other)).ready());
        }
    }

    @Test
    void equallyBroadToolRowsCanDisplaceEarlierDurabilityWithoutReusingCuttingUses() {
        var root = step(9, 1, q(0, 2), q(1, 2), q(2, 2));
        var either = new Part(Role.TOOL, List.of(0, 1), null);
        var parts = List.of(new Part(Role.TOOL, List.of(0, 2), null), either,
                new Part(Role.TOOL, List.of(1, 0), null));
        var ready = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 1, 1), List.of(2, 2, 2), 8, 16));
        assertTrue(ready.ready());
        assertEquals(3, ready.allocated());
        assertEquals(6, ready.lines().stream().mapToInt(PlanCalculator.Line::uses).sum());
        var shortOne = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 1, 1), List.of(2, 2, 1), 8, 16));
        assertFalse(shortOne.ready());
        assertEquals(1, shortOne.missing());
    }

    @Test
    void sharedSlotsCanMoveConsumablesWithoutSpendingAReservedTool() {
        var root = step(9, 1, q(0, 1), q(1, 1), q(2, 1), q(3, 1), q(4, 1));
        var parts = List.of(material(null, 2, 1), new Part(Role.CONTAINER, List.of(2, 3), null),
                new Part(Role.TOOL, List.of(2, 0, 1), null), new Part(Role.TOOL, List.of(3, 1), null),
                new Part(Role.TOOL, List.of(3, 0, 1), null));
        var ready = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 1, 1, 1), List.of(1, 1, 2, 2), 8, 16));
        assertTrue(ready.ready(), "use slots 1 and 2 as consumables, 0 and 3 as tools");
        assertEquals(4, ready.allocated());
        var worn = PlanCalculator.calculate(new Input(root, 1, false, parts,
                List.of(1, 1, 1, 1), List.of(1, 1, 1, 1), 8, 16));
        assertFalse(worn.ready());
        assertEquals(1, worn.missing());
        assertEquals(1, worn.lines().getFirst().allocated());
        assertEquals(1, worn.lines().get(1).allocated());
    }

    @Test
    void smallMixedToolAndMaterialAssignmentsAgreeWithExhaustiveSearch() {
        var random = new Random(77);
        var root = step(9, 1, q(0, 1), q(1, 1), q(2, 1), q(3, 1), q(4, 1));
        for (int run = 0; run < 3000; run++) {
            var parts = new ArrayList<Part>();
            var durability = random.ints(4, 1, 4).boxed().toList();
            int consumables = random.nextInt(4);
            for (int row = 0; row < 5; row++) {
                var slots = new ArrayList<Integer>();
                for (int slot = 0; slot < 4; slot++) if (random.nextBoolean()) slots.add(slot);
                slots.sort(java.util.Comparator.comparingInt(durability::get).reversed());
                parts.add(new Part(row < consumables ? Role.MATERIAL : Role.TOOL, slots, null));
            }
            var input = new Input(root, 1, false, parts, List.of(1, 1, 1, 1), durability, 8, 16);
            assertEquals(exhaustiveMixed(0, parts, new int[4], durability), PlanCalculator.calculate(input).ready(),
                    () -> parts + " with durability " + durability);
        }
    }

    private static boolean exhaustiveMixed(int row, List<Part> parts, int[] spent, List<Integer> durability) {
        if (row == parts.size()) return true;
        var part = parts.get(row);
        for (int slot : part.slots()) {
            int cost = part.role() == Role.TOOL ? 1 : durability.get(slot);
            if (spent[slot] + cost > durability.get(slot)) continue;
            spent[slot] += cost;
            if (exhaustiveMixed(row + 1, parts, spent, durability)) return true;
            spent[slot] -= cost;
        }
        return false;
    }

    @Test
    void largeSharedSearchFallsBackWithoutDoubleCountingStock() {
        var slots = java.util.stream.IntStream.range(0, 36).boxed().toList();
        var root = step(9, 1, q(0, 36), q(1, 1));
        var result = PlanCalculator.calculate(new Input(root, 1, false, List.of(
                new Part(Role.MATERIAL, slots, null), new Part(Role.TOOL, slots, null)),
                Collections.nCopies(36, 1), Collections.nCopies(36, Integer.MAX_VALUE), 8, 16));
        assertFalse(result.ready());
        assertEquals(36, result.lines().getFirst().allocated());
        assertEquals(0, result.lines().getLast().allocated());
        assertEquals(1, result.missing());
    }

    @Test
    void overflowAndExtremeQueriesFailClosedWithoutAllocatingPerItem() {
        var huge = step(9, 1, q(0, Integer.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> PlanCalculator.calculate(graph(huge, 2, List.of(), material(null))));
        assertThrows(IllegalArgumentException.class, () -> graph(huge, 257, List.of(), material(null)));
        var full = PlanCalculator.calculate(graph(huge, 1, List.of(Integer.MAX_VALUE), material(null, 0)));
        assertTrue(full.ready());
        assertEquals(100, full.percent());
    }

    @Test
    void capacityMatchingAgreesWithExhaustiveSmallAssignments() {
        var random = new Random(12);
        for (int run = 0; run < 400; run++) {
            var options = new ArrayList<List<Integer>>();
            int[] stock = random.ints(3, 0, 3).toArray();
            var expanded = new ArrayList<List<Integer>>();
            int[] counts = random.ints(4, 0, 3).toArray();
            for (int count : counts) {
                var slots = new ArrayList<Integer>();
                for (int i = 0; i < 3; i++) if (random.nextBoolean()) slots.add(i);
                options.add(slots);
                for (int i = 0; i < count; i++) expanded.add(slots);
            }
            var allocation = new IngredientMatching.Amounts(java.util.Arrays.stream(stock).boxed().toList(), options);
            int total = 0;
            for (int i = 0; i < counts.length; i++) total += allocation.take(i, counts[i]);
            assertEquals(exhaustive(0, expanded, stock), total, options.toString());
        }
    }

    private static int exhaustive(int row, List<List<Integer>> options, int[] stock) {
        if (row == options.size()) return 0;
        int best = exhaustive(row + 1, options, stock);
        for (int slot : options.get(row)) {
            if (stock[slot] == 0) continue;
            stock[slot]--;
            best = Math.max(best, 1 + exhaustive(row + 1, options, stock));
            stock[slot]++;
        }
        return best;
    }
}
