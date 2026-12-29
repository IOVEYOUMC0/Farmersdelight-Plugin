package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.block.behavior.CookingPotCraftingHandler;
import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Validates detached plans against real recipe selection and consumption. Rejected plans expose no inventory. */
record PotFillValidation(PotFillPlan<RecipeIngredient> plan, CookingPotRecipe conflict) {
    private static final PotFillValidation STALE = new PotFillValidation(null, null);

    static PotFillValidation planFill(CookingPotRecipeManager recipes, long generation, String group,
                                CookingPotRecipe selected, PotFillPlan.Mode mode, CookingPotLayout layout,
                                ItemStack[] pot, ItemStack[] storage, int limit, Predicate<ItemStack> container) {
        return planFill(recipes, generation, group, selected, mode, layout, pot, storage, limit, container, null);
    }

    static PotFillValidation planFill(CookingPotRecipeManager recipes, long generation, String group,
                                CookingPotRecipe selected, PotFillPlan.Mode mode, CookingPotLayout layout,
                                ItemStack[] pot, ItemStack[] storage, int limit, Predicate<ItemStack> container,
                                IngredientPolicy policy) {
        // Do not take a protected item from a shared pot, including by automatically refunding it.
        if (policy != null && !policy.canChangePot(layout, pot)) {
            return new PotFillValidation(PotFillPlan.rejected(PotFillPlan.Status.PROTECTED, List.of()), null);
        }
        var matches = PotIngredientPlan.memo(recipes, policy);
        var preferred = policy == null || !policy.hasPreferences() ? null
                : policy.priority(Arrays.stream(layout.inputSlots()).mapToObj(slot -> pot[slot]).toList());
        Predicate<ItemStack> serving = container == null || policy == null ? container
                : stack -> policy.allowed(stack) && container.test(stack);
        var strict = policy != null && selected.getIngredients().stream().anyMatch(policy::strict);
        int maxBatches = Integer.MAX_VALUE;
        // Retry the last layout before an extra slot opened, then a single batch. Never retry per item.
        for (int pass = 0; ; pass++) {
            if (recipes.recipeGeneration() != generation || recipes.getRecipe(group, selected.getId()) != selected) {
                return STALE;
            }
            var plan = PotFillPlan.create(mode, selected.getIngredients(), matches, serving,
                    layout, pot, storage, limit, maxBatches, preferred);
            if (strict && plan.missing().stream().anyMatch(policy::strict)) {
                return new PotFillValidation(PotFillPlan.rejected(PotFillPlan.Status.MISSING, plan.missing()), null);
            }
            var checked = plan.status() == PotFillPlan.Status.READY
                    ? checkBatches(recipes, group, selected, layout, pot, plan, strict ? matches : null)
                    : new PotFillValidation(plan, null);
            if (recipes.recipeGeneration() != generation) return STALE;
            // A preferred input may need an extra slot or change the real recipe winner. Keep hard
            // restrictions in the matcher and retry once with the normal pot-first ordering.
            if (preferred != null && (checked.plan() == null || plan.status() == PotFillPlan.Status.POT_FULL)) {
                preferred = null;
                pass = -1;
                continue;
            }
            if (checked.plan() != null || plan.batches() <= 1) return checked;
            maxBatches = pass == 0 ? Math.max(1, plan.beforeExpansion()) : 1;
        }
    }

    private static PotFillValidation checkBatches(CookingPotRecipeManager recipes, String group, CookingPotRecipe selected,
                                            CookingPotLayout layout, ItemStack[] original,
                                            PotFillPlan<RecipeIngredient> plan,
                                            BiPredicate<ItemStack, RecipeIngredient> strict) {
        ItemStack[] projection = plan.pot().clone();
        int[] slots = layout.inputSlots();
        int cooked = 0;
        // Strict assignments empty at least one slot per pass. Bound pathological overlapping stack assignments.
        for (int phase = 0; phase <= 2 * slots.length; phase++) {
            CookingPotRecipe winner = winningRecipe(recipes, projection, layout, group);
            if (winner == null) {
                if (cooked == 0 && !plan.missing().isEmpty()) return new PotFillValidation(plan, null);
                break;
            }
            if (winner != selected) return new PotFillValidation(null, winner);
            if (phase == 2 * slots.length) return STALE;
            int rounds = consumeEquivalentBatches(recipes, selected, projection, slots, strict);
            if (rounds == 0) return STALE;
            cooked += rounds;
        }
        if (cooked == 0) return STALE;
        if (cooked < plan.batches()) {
            // Uneven pre-existing stacks can supply enough units on paper but run out of occupied slots.
            // Only accept the smaller count when every added unit has been consumed in the projection.
            for (int slot : slots) {
                ItemStack left = projection[slot];
                if (left == null || left.isEmpty()) continue;
                ItemStack prior = original[slot];
                if (prior == null || !left.isSimilar(prior) || left.getAmount() > prior.getAmount()) return STALE;
            }
        }
        if (!plan.missing().isEmpty() || cooked < plan.batches()) {
            plan = new PotFillPlan<>(plan.status(), plan.pot(), plan.storage(), plan.moved(), plan.returned(),
                    List.of(), Math.min(cooked, plan.batches()), plan.beforeExpansion());
        }
        return new PotFillValidation(plan, null);
    }

    private static int consumeEquivalentBatches(CookingPotRecipeManager recipes, CookingPotRecipe selected,
                                                ItemStack[] projection, int[] slots,
                                                BiPredicate<ItemStack, RecipeIngredient> restriction) {
        List<ItemStack> available = new ArrayList<>(slots.length);
        for (int slot : slots) available.add(projection[slot]);
        int[] assignment = CookingPotCraftingHandler.assignConsumption(selected, available, recipes);
        if (assignment == null || assignment.length == 0) return 0;
        // The live cooker knows nothing about a viewer's preferences. Its exact consumed multiset
        // must admit a strict assignment too, even with overlapping tags or uneven existing stacks.
        if (restriction != null && !IngredientMatching.containsIngredients(selected.getIngredients(),
                Arrays.stream(assignment).mapToObj(available::get).toList(), restriction, ignored -> 1)) return 0;
        int[] used = new int[slots.length];
        boolean strict = true;
        for (int source : assignment) {
            if (++used[source] > 1) strict = false;
        }
        // Strict assignments remain stable until a slot empties. For shared stacks, IngredientMatching
        // caps each source at the ingredient count. Recheck as soon as one capped budget changes.
        int rounds = Integer.MAX_VALUE;
        for (int i = 0; i < used.length; i++) {
            if (used[i] == 0) continue;
            int amount = available.get(i).getAmount();
            int stable = strict ? amount : 1 + Math.max(0, amount - assignment.length) / used[i];
            rounds = Math.min(rounds, stable);
        }
        for (int i = 0; i < used.length; i++) {
            if (used[i] == 0) continue;
            int left = available.get(i).getAmount() - used[i] * rounds;
            projection[slots[i]] = left == 0 ? null : available.get(i).clone();
            if (left > 0) projection[slots[i]].setAmount(left);
        }
        return rounds;
    }

    static CookingPotRecipe winningRecipe(CookingPotRecipeManager recipes, ItemStack[] plannedPot,
                                          CookingPotLayout layout, String recipeGroupId) {
        if (recipes == null || plannedPot == null || layout == null) return null;
        List<ItemStack> inputs = new ArrayList<>();
        for (int slot : layout.inputSlots()) {
            ItemStack item = plannedPot[slot];
            if (item != null && !item.isEmpty()) inputs.add(item);
        }
        if (inputs.isEmpty()) return null;
        ItemStack container = null;
        for (int slot : layout.containerSlots()) {
            ItemStack item = plannedPot[slot];
            if (item != null && !item.isEmpty()) {
                container = item;
                break;
            }
        }
        return recipes.matchRecipe(inputs, container, recipeGroupId);
    }
}
