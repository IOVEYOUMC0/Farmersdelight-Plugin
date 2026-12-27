package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Plans a two-way transfer on detached snapshots. No inventory setters run during planning. */
record PotFillPlan<I>(Status status, ItemStack[] pot, ItemStack[] storage, int moved, int returned, List<I> missing) {
    enum Status { READY, MISSING, INVENTORY_FULL, POT_FULL }

    enum Mode {
        ONE, ALL, PARTIAL;

        static Mode fromClick(ClickType click) {
            return switch (click) {
                case LEFT, RIGHT -> ONE;
                case SHIFT_LEFT -> ALL;
                case SHIFT_RIGHT -> PARTIAL;
                default -> null;
            };
        }
    }

    static <I> PotFillPlan<I> create(Mode mode, List<I> required, BiPredicate<ItemStack, I> matches,
                                      Predicate<ItemStack> container, CookingPotLayout layout,
                                      ItemStack[] pot, ItemStack[] storage, int storageLimit) {
        int[] inputs = layout.inputSlots();
        if (required.isEmpty() || required.size() > inputs.length || pot.length != layout.size()) {
            return rejected(Status.POT_FULL, List.of());
        }
        ItemStack[] result = pot.clone();
        ItemStack[] bag = storage.clone();
        ItemStack[] simulated = new ItemStack[inputs.length];
        List<ItemStack> available = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        int returned = 0;
        boolean space = true;
        for (int i = 0; i < inputs.length; i++) {
            ItemStack stack = pot[inputs[i]];
            if (empty(stack)) continue;
            if (PotIngredientPlan.matchesAny(required, stack, matches)) {
                simulated[i] = stack;
                available.add(stack.clone());
            } else {
                space = space && refund(bag, stack, storageLimit);
                returned += stack.getAmount();
            }
        }
        int existing = available.size();
        // Only the original storage is eligible as a source, even for serving containers.
        for (int slot = 0; slot < storage.length; slot++) {
            if (empty(storage[slot])) continue;
            available.add(storage[slot].clone());
            slots.add(slot);
        }
        var batch = PotIngredientPlan.firstBatch(required, available, existing, matches, ItemStack::getAmount, true);
        List<I> missing = batch.missing();
        if (!missing.isEmpty() && (mode != Mode.PARTIAL || !usesBackpack(batch.sources(), existing))) {
            return rejected(Status.MISSING, missing);
        }
        if (!space) return rejected(Status.INVENTORY_FULL, List.of());

        int[] debits = new int[storage.length];
        int moved = 0;
        boolean first = true;
        while (batch != null) {
            // Each insertion replaces its target with a copy. Discard a whole overflowing batch.
            ItemStack[] next = simulated.clone();
            boolean fits = true;
            for (int source : batch.sources()) {
                if (source >= existing && !insert(next, available.get(source))) {
                    fits = false;
                    break;
                }
            }
            if (!fits) {
                if (first) return rejected(Status.POT_FULL, List.of());
                break;
            }
            simulated = next;
            for (int source : batch.sources()) {
                ItemStack stack = available.get(source);
                stack.setAmount(stack.getAmount() - 1);
                if (source >= existing) {
                    debits[slots.get(source - existing)]++;
                    moved++;
                }
            }
            if (first && missing.isEmpty() && container != null) {
                int reserved = addContainer(result, layout.containerSlots(), available, existing, container);
                if (reserved >= 0) debits[slots.get(reserved - existing)]++;
            }
            if (mode != Mode.ALL) break;
            first = false;
            batch = PotIngredientPlan.assign(required, available, matches, ItemStack::getAmount, false);
        }
        for (int i = 0; i < inputs.length; i++) result[inputs[i]] = simulated[i];
        for (int i = 0; i < debits.length; i++) {
            if (debits[i] > 0) bag[i] = withAmount(bag[i], bag[i].getAmount() - debits[i]);
        }
        return new PotFillPlan<>(Status.READY, result, bag, moved, returned, missing);
    }

    private static boolean usesBackpack(int[] sources, int existing) {
        for (int source : sources) if (source >= existing) return true;
        return false;
    }

    private static <I> PotFillPlan<I> rejected(Status status, List<I> missing) {
        return new PotFillPlan<>(status, null, null, 0, 0, missing);
    }

    private static int addContainer(ItemStack[] pot, int[] targets, List<ItemStack> available,
                                    int start, Predicate<ItemStack> matches) {
        int target = -1;
        for (int slot : targets) {
            if (empty(pot[slot])) {
                if (target < 0) target = slot;
            } else if (matches.test(pot[slot])) {
                return -1;
            }
        }
        if (target < 0) return -1;
        for (int i = start; i < available.size(); i++) {
            ItemStack stack = available.get(i);
            if (empty(stack) || !matches.test(stack)) continue;
            pot[target] = withAmount(stack, 1);
            stack.setAmount(stack.getAmount() - 1);
            return i;
        }
        return -1;
    }

    // Returns use pre-fill capacity. Merge identical components first, then split across empty slots.
    static boolean refund(ItemStack[] bag, ItemStack stack, int limit) {
        int remaining = stack.getAmount();
        int max = Math.min(limit, stack.getMaxStackSize());
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < bag.length; i++) {
                ItemStack current = bag[i];
                boolean free = empty(current);
                if (pass == 0 ? free || !current.isSimilar(stack) : !free) continue;
                int amount = free ? 0 : current.getAmount();
                int added = Math.min(remaining, max - amount);
                if (added <= 0) continue;
                bag[i] = withAmount(free ? stack : current, amount + added);
                remaining -= added;
                if (remaining == 0) return true;
            }
        }
        return false;
    }

    static boolean insert(ItemStack[] slots, ItemStack item) {
        int target = -1;
        int amount = Integer.MAX_VALUE;
        for (int i = 0; i < slots.length; i++) {
            ItemStack current = slots[i];
            if (empty(current)) {
                target = i;
                amount = 0;
                break;
            }
            if (current.getAmount() < amount && current.getAmount() < current.getMaxStackSize()
                    && current.isSimilar(item)) {
                amount = current.getAmount();
                target = i;
            }
        }
        if (target < 0) return false;
        slots[target] = withAmount(amount == 0 ? item : slots[target], amount + 1);
        return true;
    }

    private static ItemStack withAmount(ItemStack stack, int amount) {
        if (amount == 0) return null;
        if (amount < 0) throw new IllegalArgumentException("Negative item count");
        ItemStack result = stack.clone();
        result.setAmount(amount);
        return result;
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.isEmpty();
    }
}
