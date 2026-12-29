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
        return commit(entity, version, pot, before, after, storageLimit, read, write, false);
    }

    // Recorded recipe items copy from a creative player's inventory. Even then each unit must
    // be backed by a real, unchanged source stack and may only occupy an empty input slot.
    static boolean commit(CookingPotBlockEntity entity, long version, ItemStack[] pot,
                          ItemStack[] before, ItemStack[] after, int storageLimit,
                          IntFunction<ItemStack> read, BiConsumer<Integer, ItemStack> write, boolean creativeCopy) {
        synchronized (entity.getLock()) {
            ItemStack[] current = entity.getInventoryInternal();
            if (entity.isInventoryLocked() || version != entity.getInventoryVersion() || entity.hasOutputReservation()
                    || current.length != pot.length || before.length != after.length) return false;

            CookingPotLayout layout = entity.getLayout();
            List<Balance> balances = new ArrayList<>();
            List<Integer> changes = new ArrayList<>();
            ItemStack[] prepared = new ItemStack[pot.length];
            for (int slot = 0; slot < pot.length; slot++) {
                if (same(current[slot], pot[slot])) continue;
                if (creativeCopy && (!empty(current[slot]) || !layout.isInputSlot(slot))) return false;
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
                // A later write may fail. The setter must also be able to restore the entire original stack.
                if (!valid(before[slot], storageLimit) || !valid(after[slot], storageLimit)
                        || !same(before[slot], read.apply(slot))) return false;
                if (creativeCopy && (empty(before[slot]) || !empty(after[slot])
                        && (!before[slot].isSimilar(after[slot]) || before[slot].getAmount() <= after[slot].getAmount()))) {
                    return false;
                }
                writes.add(slot);
                account(balances, before[slot], -1);
                account(balances, after[slot], 1);
            }
            for (Balance balance : balances) if (balance.count != 0) return false;

            // Only the storage setters can reject a prepared write. Publish the pot last, using
            // already detached stacks and no callbacks, so no observer sees a half-written pot.
            int attempted = 0;
            ItemStack pending = null;
            Throwable failure = null;
            boolean published = false;
            try {
                if (!creativeCopy) {
                    for (int slot : writes) {
                        if (!same(before[slot], read.apply(slot))) return false;
                        // A setter can cap its argument and then throw, before we get a readback.
                        pending = copy(after[slot]);
                        attempted++;
                        write.accept(slot, pending);
                        ItemStack observed = read.apply(slot);
                        if (!same(after[slot], observed)) {
                            pending = observed;
                            return false;
                        }
                        pending = null;
                    }
                }
                ItemStack[] expected = creativeCopy ? before : after;
                for (int slot : writes) if (!same(expected[slot], read.apply(slot))) return false;
                if (entity.isInventoryLocked() || version != entity.getInventoryVersion() || entity.hasOutputReservation()) return false;
                for (int slot : changes) entity.setSlot(slot, prepared[slot]);
                published = true;
                return true;
            } catch (RuntimeException | Error error) {
                failure = error;
                throw error;
            } finally {
                if (!published) {
                    try {
                        restore(writes, attempted, pending, before, after, read, write);
                    } catch (IllegalStateException rollback) {
                        if (failure == null) throw rollback;
                        failure.addSuppressed(rollback);
                    }
                }
            }
        }
    }

    private static void restore(List<Integer> slots, int attempted, ItemStack pending, ItemStack[] before, ItemStack[] after,
                                IntFunction<ItemStack> read, BiConsumer<Integer, ItemStack> write) {
        IllegalStateException failure = null;
        for (int i = attempted - 1; i >= 0; i--) {
            int slot = slots.get(i);
            try {
                ItemStack expected = after[slot];
                // Snapshot the capped count before reading again. A later replacement belongs to another writer.
                if (i == attempted - 1 && !empty(pending) && !empty(expected)
                        && pending.getAmount() < expected.getAmount() && pending.isSimilar(expected)) {
                    expected = copy(pending);
                }
                ItemStack live = read.apply(slot);
                if (same(live, before[slot])) continue;
                if (!same(live, expected)) {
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
