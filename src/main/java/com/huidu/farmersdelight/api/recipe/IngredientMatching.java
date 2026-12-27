package com.huidu.farmersdelight.api.recipe;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.ToIntFunction;

public final class IngredientMatching {

    private IngredientMatching() {
    }

    public static <Slot, Ingredient> boolean matchesIngredients(
            List<Ingredient> required,
            List<Slot> slots,
            boolean exactSlots,
            BiPredicate<Slot, Ingredient> matcher,
            ToIntFunction<Slot> initialAmount) {
        int n = slots.size();
        int requiredCount = required.size();

        if (exactSlots) {
            if (requiredCount != n) {
                return false;
            }
        } else {
            if (n < requiredCount) {
                return false;
            }
            for (Slot slot : slots) {
                boolean usable = false;
                for (Ingredient ingredient : required) {
                    if (matcher.test(slot, ingredient)) {
                        usable = true;
                        break;
                    }
                }
                if (!usable) {
                    return false;
                }
            }
        }

        return assignIngredients(required, slots, matcher, initialAmount) != null;
    }

    public static <Slot, Ingredient> boolean containsIngredients(
            List<Ingredient> required,
            List<Slot> slots,
            BiPredicate<Slot, Ingredient> matcher,
            ToIntFunction<Slot> initialAmount) {
        return assignIngredients(required, slots, matcher, initialAmount) != null;
    }

    /** Returns one source slot index per ingredient, or null when no assignment exists. */
    public static <Slot, Ingredient> int[] assignIngredients(
            List<Ingredient> required,
            List<Slot> slots,
            BiPredicate<Slot, Ingredient> matcher,
            ToIntFunction<Slot> initialAmount) {
        int n = slots.size();
        int requiredCount = required.size();

        // Units in a slot share one match result. Prefix offsets preserve the original
        // first-fit order and allow overlapping specifications to displace earlier owners.
        int[] offsets = new int[n + 1];
        for (int i = 0; i < n; i++) {
            int amount = Math.max(0, initialAmount.applyAsInt(slots.get(i)));
            offsets[i + 1] = offsets[i] + Math.min(amount, requiredCount);
        }
        if (offsets[n] < requiredCount) return null;
        int[] owners = new int[offsets[n]];
        Arrays.fill(owners, -1);
        int[] visited = new int[owners.length];
        int[] assignment = new int[requiredCount];
        for (int k = 0; k < requiredCount; k++) {
            if (!assign(k, k + 1, required, slots, offsets, owners, visited, assignment, matcher)) {
                return null;
            }
        }
        return assignment;
    }

    private static <Slot, Ingredient> boolean assign(
            int k, int pass, List<Ingredient> required, List<Slot> slots,
            int[] offsets, int[] owners, int[] visited, int[] assignment,
            BiPredicate<Slot, Ingredient> matcher) {
        Ingredient ingredient = required.get(k);
        for (int slot = 0; slot < slots.size(); slot++) {
            int unit = offsets[slot];
            int end = offsets[slot + 1];
            while (unit < end && visited[unit] == pass) unit++;
            if (unit == end || !matcher.test(slots.get(slot), ingredient)) continue;
            for (; unit < end; unit++) {
                if (visited[unit] == pass) continue;
                visited[unit] = pass;
                if (owners[unit] == -1 || assign(owners[unit], pass, required, slots,
                        offsets, owners, visited, assignment, matcher)) {
                    owners[unit] = k;
                    assignment[k] = slot;
                    return true;
                }
            }
        }
        return false;
    }
}
