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
        return assignIngredients(required, slots, matcher, initialAmount, null);
    }

    /**
     * Tries preferred sources first for each requirement, including on displacement.
     * Preference never removes a viable edge. Strict restrictions belong in matcher.
     */
    public static <Slot, Ingredient> int[] assignIngredients(
            List<Ingredient> required,
            List<Slot> slots,
            BiPredicate<Slot, Ingredient> matcher,
            ToIntFunction<Slot> initialAmount,
            BiPredicate<Slot, Ingredient> preferred) {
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
            if (!assign(k, k + 1, required, slots, offsets, owners, visited, assignment, matcher, preferred)) {
                return null;
            }
        }
        return assignment;
    }

    private static <Slot, Ingredient> boolean assign(
            int k, int pass, List<Ingredient> required, List<Slot> slots,
            int[] offsets, int[] owners, int[] visited, int[] assignment,
            BiPredicate<Slot, Ingredient> matcher, BiPredicate<Slot, Ingredient> preferred) {
        Ingredient ingredient = required.get(k);
        // With preferences, first try the requested items and then avoid displacing a prior
        // preferred assignment when a different slot would work. Always allow displacement
        // on the final pass. Without preferences the original single pass is sufficient.
        for (int phase = preferred == null ? 2 : 0; phase <= 2; phase++) {
            for (int slot = 0; slot < slots.size(); slot++) {
                int unit = offsets[slot];
                int end = offsets[slot + 1];
                while (unit < end && visited[unit] == pass) unit++;
                if (unit == end || phase == 0 && !preferred.test(slots.get(slot), ingredient)
                        || !matcher.test(slots.get(slot), ingredient)) continue;
                for (; unit < end; unit++) {
                    if (visited[unit] == pass) continue;
                    if (phase == 1 && owners[unit] != -1
                            && preferred.test(slots.get(slot), required.get(owners[unit]))) continue;
                    visited[unit] = pass;
                    if (owners[unit] == -1 || assign(owners[unit], pass, required, slots,
                            offsets, owners, visited, assignment, matcher, preferred)) {
                        owners[unit] = k;
                        assignment[k] = slot;
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Incremental, capacity-based form of ingredient assignment for a partial shopping list.
     * A row contains the accepted source slot indices, in preference order. Later requests may
     * move previously allocated units to another matching stack, never reducing earlier totals.
     * One operation owns one instance. A unit of stock is never expanded into a Java object.
     */
    public static final class Amounts {
        private final int[] available;
        private final int[][] candidates;
        private final int[][] assigned;
        private final boolean[] visited;

        public Amounts(List<Integer> amounts, List<List<Integer>> acceptedSlots) {
            if (amounts.size() > 128 || acceptedSlots.size() > 1024) {
                throw new IllegalArgumentException("Too many slots or ingredient rows");
            }
            available = amounts.stream().mapToInt(n -> Math.max(0, n)).toArray();
            assigned = new int[acceptedSlots.size()][available.length];
            visited = new boolean[available.length];
            candidates = new int[acceptedSlots.size()][];
            for (int row = 0; row < candidates.length; row++) {
                List<Integer> slots = acceptedSlots.get(row);
                if (slots.size() > available.length) throw new IllegalArgumentException("Duplicate slots");
                Arrays.fill(visited, false);
                candidates[row] = new int[slots.size()];
                int i = 0;
                for (int slot : slots) {
                    if (slot < 0 || slot >= available.length) throw new IllegalArgumentException("Invalid slot");
                    if (visited[slot]) throw new IllegalArgumentException("Duplicate slots");
                    visited[slot] = true;
                    candidates[row][i++] = slot;
                }
            }
        }

        /** Returns the amount matched by this request, which may be less than requested. */
        public int take(int row, int amount) {
            int total = 0;
            while (total < amount) {
                Arrays.fill(visited, false);
                int moved = augment(row, amount - total);
                if (moved == 0) break;
                total += moved;
            }
            return total;
        }

        /** Current movable allocation. Read after the final take, as a later request may relocate units. */
        public int assigned(int row, int slot) {
            return assigned[row][slot];
        }

        /** Reserve one unit permanently when a later move would change its durability budget. */
        public int reserve(int row) {
            if (take(row, 1) == 0) return -1;
            for (int slot : candidates[row]) {
                if (assigned[row][slot] > 0) {
                    assigned[row][slot]--;
                    return slot;
                }
            }
            throw new IllegalStateException("Missing reserved unit");
        }

        private int augment(int row, int requested) {
            for (int slot : candidates[row]) {
                if (visited[slot]) continue;
                visited[slot] = true;
                int moved = Math.min(requested, available[slot]);
                if (moved > 0) {
                    available[slot] -= moved;
                    assigned[row][slot] += moved;
                    return moved;
                }
                for (int previous = 0; previous < assigned.length; previous++) {
                    if (previous == row || assigned[previous][slot] == 0) continue;
                    moved = augment(previous, Math.min(requested, assigned[previous][slot]));
                    if (moved > 0) {
                        assigned[previous][slot] -= moved;
                        assigned[row][slot] += moved;
                        return moved;
                    }
                }
            }
            return 0;
        }
    }
}
