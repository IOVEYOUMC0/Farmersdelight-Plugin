package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Plans a two-way transfer on detached snapshots. No inventory setters run during planning. */
record PotFillPlan<I>(Status status, ItemStack[] pot, ItemStack[] storage, int moved, int returned, List<I> missing,
                      int batches, int beforeExpansion) {
    // Slots may share an ItemStack reference. Each gets an independent budget while matching sees the
    // same immutable snapshot on every retry, so the per-click ingredient memo can be reused.
    private static final class Source {
        final ItemStack item;
        final int storageSlot;
        int remaining;

        Source(ItemStack item, int storageSlot) {
            this.item = item;
            this.storageSlot = storageSlot;
            this.remaining = item.getAmount();
        }
    }

    enum Status { READY, MISSING, INVENTORY_FULL, POT_FULL, PROTECTED }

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
        return create(mode, required, matches, container, layout, pot, storage, storageLimit, Integer.MAX_VALUE);
    }

    static <I> PotFillPlan<I> create(Mode mode, List<I> required, BiPredicate<ItemStack, I> matches,
                                      Predicate<ItemStack> container, CookingPotLayout layout,
                                      ItemStack[] pot, ItemStack[] storage, int storageLimit, int maxBatches) {
        return create(mode, required, matches, container, layout, pot, storage, storageLimit, maxBatches, null);
    }

    static <I> PotFillPlan<I> create(Mode mode, List<I> required, BiPredicate<ItemStack, I> matches,
                                      Predicate<ItemStack> container, CookingPotLayout layout, ItemStack[] pot,
                                      ItemStack[] storage, int storageLimit, int maxBatches, BiPredicate<ItemStack, I> priority) {
        int[] inputs = layout.inputSlots();
        if (required.isEmpty() || required.size() > inputs.length || pot.length != layout.size()) {
            return rejected(Status.POT_FULL, List.of());
        }
        ItemStack[] result = pot.clone();
        ItemStack[] bag = storage.clone();
        ItemStack[] simulated = new ItemStack[inputs.length];
        List<Source> available = new ArrayList<>(inputs.length + storage.length);
        BiPredicate<Source, I> accepts = (source, ingredient) -> matches.test(source.item, ingredient);
        BiPredicate<Source, I> prefer = priority == null ? null
                : (source, ingredient) -> priority.test(source.item, ingredient);
        int returned = 0;
        boolean space = true;
        for (int i = 0; i < inputs.length; i++) {
            ItemStack stack = pot[inputs[i]];
            if (empty(stack)) continue;
            if (PotIngredientPlan.matchesAny(required, stack, matches)) {
                simulated[i] = stack;
                available.add(new Source(stack, -1));
            } else {
                space = space && refund(bag, stack, storageLimit);
                returned += stack.getAmount();
            }
        }
        int existing = available.size();
        // Only the original storage is eligible as a source, even for serving containers.
        for (int slot = 0; slot < storage.length; slot++) {
            if (empty(storage[slot])) continue;
            available.add(new Source(storage[slot], slot));
        }
        var batch = PotIngredientPlan.firstBatch(required, available, existing, accepts, s -> s.remaining, true, prefer);
        if (mode == Mode.ALL && existing >= required.size() && required.size() > 1 && batch.missing().isEmpty()) {
            // If the pot already covers the recipe, account for what the first real cook will consume.
            var strict = PotIngredientPlan.assign(required, available.subList(0, existing), accepts, s -> 1, false);
            if (strict != null) batch = strict;
        }
        List<I> missing = batch.missing();
        if (!missing.isEmpty() && (mode != Mode.PARTIAL || !usesBackpack(batch.sources(), existing))) {
            return rejected(Status.MISSING, missing);
        }
        if (!space) return rejected(Status.INVENTORY_FULL, List.of());

        int moved = 0;
        int batches = 0;
        int beforeExpansion = 0;
        while (batch != null) {
            boolean first = batches == 0;
            // Each insertion replaces its target with a copy. Discard a whole overflowing batch.
            ItemStack[] next = simulated.clone();
            boolean fits = true;
            for (int source : batch.sources()) {
                if (source >= existing && !insert(next, available.get(source).item, first)) {
                    fits = false;
                    break;
                }
            }
            if (!fits) {
                if (first) return rejected(Status.POT_FULL, List.of());
                break;
            }
            // A new occupied slot can change the winning recipe. Keep a complete batch boundary for retry.
            for (int i = 0; !first && i < next.length; i++) {
                if (empty(simulated[i]) && !empty(next[i])) {
                    beforeExpansion = batches;
                    break;
                }
            }
            simulated = next;
            batches++;
            for (int source : batch.sources()) {
                available.get(source).remaining--;
                if (source >= existing) moved++;
            }
            if (first && missing.isEmpty() && container != null) {
                addContainer(result, layout.containerSlots(), available, existing, container);
            }
            if (mode != Mode.ALL || batches >= maxBatches) break;
            batch = nextBatch(required, available, existing, accepts, prefer);
        }
        for (int i = 0; i < inputs.length; i++) result[inputs[i]] = simulated[i];
        for (int i = existing; i < available.size(); i++) {
            Source source = available.get(i);
            int debit = source.item.getAmount() - source.remaining;
            int slot = source.storageSlot;
            if (debit > 0) bag[slot] = withAmount(bag[slot], bag[slot].getAmount() - debit);
        }
        return new PotFillPlan<>(Status.READY, result, bag, moved, returned, missing, batches, beforeExpansion);
    }

    private static <I> PotIngredientPlan<I> nextBatch(List<I> required, List<Source> available, int existing,
                                                     BiPredicate<Source, I> accepts, BiPredicate<Source, I> prefer) {
        if (existing == 0 || required.size() == 1) {
            return PotIngredientPlan.assign(required, available, accepts, s -> s.remaining, false, prefer);
        }
        // Each retained input contributes one unit per cook when possible. A backpack source can
        // supply several slots. Spending two units from a tall stack first would strand shorter ones.
        var strict = PotIngredientPlan.assign(required, available, accepts,
                s -> s.storageSlot < 0 ? Math.min(1, s.remaining) : s.remaining, false, prefer);
        if (strict != null) return strict;
        var stacked = PotIngredientPlan.assign(required, available, accepts, s -> s.remaining, false, prefer);
        if (stacked == null) return null;
        int occupied = 0;
        for (int i = 0; i < existing; i++) if (available.get(i).remaining > 0) occupied++;
        for (int source : stacked.sources()) if (source >= existing) occupied++;
        return occupied >= required.size() ? stacked : null;
    }

    private static boolean usesBackpack(int[] sources, int existing) {
        for (int source : sources) if (source >= existing) return true;
        return false;
    }

    static <I> PotFillPlan<I> rejected(Status status, List<I> missing) {
        return new PotFillPlan<>(status, null, null, 0, 0, missing, 0, 0);
    }

    private static void addContainer(ItemStack[] pot, int[] targets, List<Source> available,
                                    int start, Predicate<ItemStack> matches) {
        int target = -1;
        for (int slot : targets) {
            if (empty(pot[slot])) {
                if (target < 0) target = slot;
            } else if (matches.test(pot[slot])) {
                return;
            }
        }
        if (target < 0) return;
        for (int i = start; i < available.size(); i++) {
            Source source = available.get(i);
            if (source.remaining == 0 || !matches.test(source.item)) continue;
            pot[target] = withAmount(source.item, 1);
            source.remaining--;
            return;
        }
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
        return insert(slots, item, true);
    }

    // Spread the first batch to meet the matcher's slot minimum. Top up compatible stacks in later batches.
    private static boolean insert(ItemStack[] slots, ItemStack item, boolean spread) {
        int target = -1;
        int free = -1;
        int amount = Integer.MAX_VALUE;
        for (int i = 0; i < slots.length; i++) {
            ItemStack current = slots[i];
            if (empty(current)) {
                if (spread) {
                    slots[i] = withAmount(item, 1);
                    return true;
                }
                if (free < 0) free = i;
                continue;
            }
            if (current.getAmount() < amount && current.getAmount() < current.getMaxStackSize()
                    && current.isSimilar(item)) {
                amount = current.getAmount();
                target = i;
            }
        }
        if (target >= 0) slots[target] = withAmount(slots[target], amount + 1);
        else if (free >= 0) slots[free] = withAmount(item, 1);
        else return false;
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
