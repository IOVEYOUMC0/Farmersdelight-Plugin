package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatchMemo;
import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

/** One assignment per ingredient, with pot inputs ahead of backpack slots. */
record PotIngredientPlan<I>(int[] sources, List<I> missing) {
    static IngredientMatchMemo<ItemStack, RecipeIngredient> memo(CookingPotRecipeManager recipes) {
        return memo(recipes, null);
    }

    static IngredientMatchMemo<ItemStack, RecipeIngredient> memo(CookingPotRecipeManager recipes, IngredientPolicy policy) {
        // Stable keys sort choice and exclusion lists. Compute them once per expression per draw or click.
        var keys = new IdentityHashMap<RecipeIngredient, String>();
        return IngredientMatchMemo.of((stack, ingredient) -> (policy == null || policy.accepts(stack, ingredient))
                        && recipes.matchesIngredient(stack, ingredient),
                ingredient -> keys.computeIfAbsent(ingredient, RecipeIngredient::stableKey));
    }

    static List<ItemStack> inputs(CookingPotBlockEntity pot) {
        List<ItemStack> inputs = new ArrayList<>();
        if (pot != null) {
            for (int slot : pot.getLayout().inputSlots()) {
                ItemStack stack = pot.getInventorySlot(slot);
                if (stack != null && !stack.isEmpty()) inputs.add(stack);
            }
        }
        return inputs;
    }

    // A pot needs at least as many filled inputs as recipe entries. An existing
    // stack can supply several units only once that minimum occupancy is met.
    static <S, I> PotIngredientPlan<I> firstBatch(List<I> required, List<S> available,
                                                  int inputs, BiPredicate<S, I> matches,
                                                  ToIntFunction<S> amount, boolean partial) {
        return firstBatch(required, available, inputs, matches, amount, partial, null);
    }

    static <S, I> PotIngredientPlan<I> firstBatch(List<I> required, List<S> available,
                                                  int inputs, BiPredicate<S, I> matches,
                                                  ToIntFunction<S> amount, boolean partial, BiPredicate<S, I> preferred) {
        if (inputs == 0 || inputs >= required.size()) {
            return assign(required, available, matches, amount, partial, preferred);
        }
        var existing = java.util.Collections.newSetFromMap(new IdentityHashMap<S, Boolean>());
        existing.addAll(available.subList(0, inputs));
        var strict = assign(required, available, matches, slot -> existing.contains(slot) ? 1 : amount.applyAsInt(slot),
                false, preferred);
        if (strict != null) return strict;
        var stacked = assign(required, available, matches, amount, false, preferred);
        if (stacked != null) {
            int occupied = inputs;
            for (int source : stacked.sources()) if (source >= inputs) occupied++;
            if (occupied >= required.size()) return stacked;
            if (available.size() > inputs) {
                var alternative = withNewInputs(required, available, inputs, matches, amount);
                if (alternative != null) return alternative;
            }
        }
        if (!partial) return null;
        return assign(required, available, matches, slot -> existing.contains(slot) ? 1 : amount.applyAsInt(slot),
                true, preferred);
    }

    // A stack can satisfy several ingredients while a compatible backpack item is still
    // needed to occupy an empty slot. Match units to ingredient positions in reverse so
    // the required number of backpack units stays in the assignment during augmentation.
    private static <S, I> PotIngredientPlan<I> withNewInputs(List<I> required, List<S> available,
                                                            int inputs, BiPredicate<S, I> matches,
                                                            ToIntFunction<S> amount) {
        int needed = required.size() - inputs;
        List<Integer> units = new ArrayList<>(required.size());
        int[] positions = null;
        for (int pass = 0; pass < 2; pass++) {
            int start = pass == 0 ? inputs : 0;
            int end = pass == 0 ? available.size() : inputs;
            for (int i = start; i < end && units.size() < required.size(); i++) {
                int count = amount.applyAsInt(available.get(i));
                for (int j = 0; j < count && units.size() < required.size(); j++) {
                    units.add(i);
                    int[] next = IngredientMatching.assignIngredients(units, required,
                            (ingredient, source) -> matches.test(available.get(source), ingredient), ignored -> 1);
                    if (next == null) {
                        units.removeLast();
                        break;
                    }
                    positions = next;
                }
            }
            if (units.size() < needed) return null;
        }
        if (positions == null || positions.length != required.size()) return null;
        int[] sources = new int[required.size()];
        for (int i = 0; i < positions.length; i++) sources[positions[i]] = units.get(i);
        return new PotIngredientPlan<>(sources, List.of());
    }

    static <S, I> boolean compatible(List<I> required, List<S> inputs, BiPredicate<S, I> matches) {
        for (S input : inputs) {
            if (!matchesAny(required, input, matches)) return false;
        }
        return true;
    }

    static <S, I> boolean matchesAny(List<I> required, S input, BiPredicate<S, I> matches) {
        for (I ingredient : required) if (matches.test(input, ingredient)) return true;
        return false;
    }

    static <S, I> PotIngredientPlan<I> assign(List<I> required, List<S> available,
                                               BiPredicate<S, I> matches, ToIntFunction<S> amount, boolean partial) {
        return assign(required, available, matches, amount, partial, null);
    }

    static <S, I> PotIngredientPlan<I> assign(List<I> required, List<S> available, BiPredicate<S, I> matches,
                                             ToIntFunction<S> amount, boolean partial, BiPredicate<S, I> preferred) {
        int[] full = IngredientMatching.assignIngredients(required, available, matches, amount, preferred);
        if (full != null) return new PotIngredientPlan<>(full, List.of());
        if (!partial) return null;
        List<I> chosen = new ArrayList<>();
        List<I> missing = new ArrayList<>();
        int[] sources = new int[0];
        for (I ingredient : required) {
            chosen.add(ingredient);
            int[] next = IngredientMatching.assignIngredients(chosen, available, matches, amount, preferred);
            if (next == null) {
                chosen.removeLast();
                missing.add(ingredient);
            } else {
                sources = next;
            }
        }
        return new PotIngredientPlan<>(sources, List.copyOf(missing));
    }
}
