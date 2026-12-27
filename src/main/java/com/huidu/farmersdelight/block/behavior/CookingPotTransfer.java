package com.huidu.farmersdelight.block.behavior;

import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;

/** Commits a recipe button transfer on the owning player/region thread. */
final class CookingPotTransfer {
    private CookingPotTransfer() {}

    static boolean commit(CookingPotBlockEntity entity, long version, ItemStack[] pot,
                          ItemStack[] before, ItemStack[] after, int storageLimit,
                          IntFunction<ItemStack> read, BiConsumer<Integer, ItemStack> write) {
        synchronized (entity.getLock()) {
            ItemStack[] current = entity.getInventoryInternal();
            if (version != entity.getInventoryVersion() || entity.hasOutputReservation()
                    || current.length != pot.length || before.length != after.length) return false;

            CookingPotLayout layout = entity.getLayout();
            List<Balance> balances = new ArrayList<>();
            List<Integer> changes = new ArrayList<>();
            ItemStack[] prepared = new ItemStack[pot.length];
            for (int slot = 0; slot < pot.length; slot++) {
                if (same(current[slot], pot[slot])) continue;
                if (!layout.isInputSlot(slot) && !(layout.isContainerSlot(slot) && empty(current[slot]))) return false;
                if (!valid(pot[slot], Integer.MAX_VALUE)) return false;
                prepared[slot] = copy(pot[slot]);
                changes.add(slot);
                account(balances, current[slot], -1);
                account(balances, prepared[slot], 1);
            }
            List<Integer> writes = new ArrayList<>();
            for (int slot = 0; slot < before.length; slot++) {
                if (same(before[slot], after[slot])) continue;
                if (!same(before[slot], read.apply(slot)) || !valid(after[slot], storageLimit)) return false;
                writes.add(slot);
                account(balances, before[slot], -1);
                account(balances, after[slot], 1);
            }
            for (Balance balance : balances) if (balance.count != 0) return false;

            // Only the storage setters can reject a prepared write. Publish the pot last, using
            // already detached stacks and no callbacks, so no observer sees a half-written pot.
            int attempted = 0;
            int adjusted = -1;
            boolean published = false;
            try {
                for (int slot : writes) {
                    if (!same(before[slot], read.apply(slot))) return false;
                    attempted++;
                    write.accept(slot, copy(after[slot]));
                    ItemStack observed = read.apply(slot);
                    if (!same(after[slot], observed)) {
                        // A setter may cap the count. Only reverse a change attributable to this setter.
                        if (!empty(observed) && !empty(after[slot]) && observed.isSimilar(after[slot])
                                && observed.getAmount() < after[slot].getAmount()) adjusted = slot;
                        return false;
                    }
                }
                for (int slot : writes) if (!same(after[slot], read.apply(slot))) return false;
                if (version != entity.getInventoryVersion() || entity.hasOutputReservation()) return false;
                for (int slot : changes) entity.setSlot(slot, prepared[slot]);
                published = true;
                return true;
            } finally {
                if (!published) restore(writes, attempted, adjusted, before, after, read, write);
            }
        }
    }

    private static void restore(List<Integer> slots, int attempted, int adjusted, ItemStack[] before, ItemStack[] after,
                                IntFunction<ItemStack> read, BiConsumer<Integer, ItemStack> write) {
        IllegalStateException failure = null;
        for (int i = attempted - 1; i >= 0; i--) {
            int slot = slots.get(i);
            try {
                ItemStack live = read.apply(slot);
                if (same(live, before[slot])) continue;
                if (slot != adjusted && !same(live, after[slot])) {
                    throw new IllegalStateException("Unexpected storage change in slot " + slot);
                }
                write.accept(slot, copy(before[slot]));
                if (!same(read.apply(slot), before[slot])) throw new IllegalStateException("Cannot restore slot " + slot);
            } catch (RuntimeException error) {
                if (failure == null) failure = new IllegalStateException("Cooking pot transfer rollback failed");
                failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    private static final class Balance {
        final ItemStack sample;
        long count;
        Balance(ItemStack sample) { this.sample = sample; }
    }

    private static void account(List<Balance> balances, ItemStack item, int sign) {
        if (empty(item)) return;
        for (Balance balance : balances) {
            if (balance.sample.isSimilar(item)) {
                balance.count += (long) sign * item.getAmount();
                return;
            }
        }
        Balance balance = new Balance(item);
        balance.count = (long) sign * item.getAmount();
        balances.add(balance);
    }

    private static boolean valid(ItemStack item, int limit) {
        return empty(item) || item.getAmount() <= Math.min(limit, item.getMaxStackSize());
    }

    private static boolean same(ItemStack a, ItemStack b) {
        if (empty(a) || empty(b)) return empty(a) && empty(b);
        return a.getAmount() == b.getAmount() && a.isSimilar(b);
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.isEmpty();
    }

    private static ItemStack copy(ItemStack item) {
        return empty(item) ? null : item.clone();
    }
}
