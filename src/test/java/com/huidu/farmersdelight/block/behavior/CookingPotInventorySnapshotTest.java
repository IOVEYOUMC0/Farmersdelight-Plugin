package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CookingPotInventorySnapshotTest {

    @Test
    void getInventoryReturnsADeepSnapshot() {
        CookingPotBlockEntity pot = new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0), null,
                CookingPotLayout.DEFAULT, null);
        pot.setInventorySlotInternal(8, new StubStack(3));

        ItemStack[] snapshot = pot.getInventory();
        snapshot[8].setAmount(64);

        assertEquals(3, pot.getInventory()[8].getAmount(),
                "mutating a returned snapshot must not change the pot inventory");
    }

    @Test
    void publicWritesAreLimitedToInputAndContainerSlots() {
        CookingPotBlockEntity pot = new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0), null,
                CookingPotLayout.DEFAULT, null);

        pot.setInventorySlot(0, new StubStack(2));
        pot.setInventorySlot(7, new StubStack(1));
        pot.setInventorySlot(6, new StubStack(3));
        pot.setInventorySlot(8, new StubStack(4));

        assertEquals(2, pot.getInventorySlot(0).getAmount());
        assertEquals(1, pot.getInventorySlot(7).getAmount());
        assertNull(pot.getInventorySlot(6), "pending output is owned by cooking settlement");
        assertNull(pot.getInventorySlot(8), "output is owned by cooking settlement");
    }

    private final CookingPotBlockEntity transferPot = new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0),
            null, CookingPotLayout.DEFAULT, null);
    private final ItemStack[] storage = {new StubStack(2), null};
    private final ItemStack[] before = {new StubStack(2), null};
    private final ItemStack[] after = {new StubStack(1), new StubStack(3, Material.APPLE)};

    private ItemStack[] prepare() {
        transferPot.setInventorySlot(0, new StubStack(3, Material.APPLE));
        ItemStack[] next = transferPot.getInventory();
        next[0] = new StubStack(1);
        return next;
    }

    private boolean commit(long version, ItemStack[] next, java.util.function.BiConsumer<Integer, ItemStack> write) {
        return CookingPotTransfer.commit(transferPot, version, next, before, after, 64, i -> storage[i], write);
    }

    @Test
    void recordedFillChecksTheOffhandAndRestoresStorageIfItsWriteIsRejected() {
        long version = transferPot.getInventoryVersion();
        ItemStack[] next = transferPot.getInventory();
        next[0] = new StubStack(1);
        next[1] = new StubStack(1, Material.APPLE);
        before[1] = new StubStack(1, Material.APPLE);
        after[1] = null;
        storage[1] = new StubStack(1, Material.WHEAT);
        assertEquals(false, commit(version, next, (slot, value) -> {
            throw new AssertionError("a different offhand item invalidates the entire plan");
        }));
        storage[1] = before[1].clone();
        assertEquals(false, commit(version, next, (slot, value) -> {
            if (slot == 0) storage[slot] = value;
        }));
        assertEquals(2, storage[0].getAmount());
        assertEquals(Material.APPLE, storage[1].getType());
        assertNull(transferPot.getInventorySlot(0));
        assertNull(transferPot.getInventorySlot(1));
        assertEquals(version, transferPot.getInventoryVersion());
        assertEquals(true, commit(version, next, (slot, value) -> storage[slot] = value));
        assertEquals(1, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(Material.APPLE, transferPot.getInventorySlot(1).getType());
    }

    @Test
    void creativeRecordedFillStillRequiresEveryUnitAndNeverReplacesExistingItems() {
        long version = transferPot.getInventoryVersion();
        var next = transferPot.getInventory();
        next[0] = new StubStack(1);
        next[1] = new StubStack(1);
        after[1] = null;
        java.util.function.BiConsumer<Integer, ItemStack> noWrite = (slot, value) -> {
            throw new AssertionError("a creative copy cannot write the inventory");
        };
        // Only one unit was accounted for, even though the proposed pot contains two.
        assertEquals(false, CookingPotTransfer.commit(transferPot, version, next, before, after,
                64, slot -> storage[slot], noWrite, true));
        after[0] = null;
        storage[0] = new StubStack(2, Material.APPLE);
        assertEquals(false, CookingPotTransfer.commit(transferPot, version, next, before, after,
                64, slot -> storage[slot], noWrite, true));
        storage[0] = before[0].clone();
        assertEquals(true, CookingPotTransfer.commit(transferPot, version, next, before, after,
                64, slot -> storage[slot], noWrite, true));
        assertEquals(2, storage[0].getAmount());
        assertEquals(1, transferPot.getInventorySlot(0).getAmount());
        assertEquals(1, transferPot.getInventorySlot(1).getAmount());
        next[0] = new StubStack(3);
        assertEquals(false, CookingPotTransfer.commit(transferPot, transferPot.getInventoryVersion(), next,
                before, after, 64, slot -> storage[slot], noWrite, true));
        assertEquals(1, transferPot.getInventorySlot(0).getAmount());
    }

    @Test
    void successfulExchangeIsDetachedAndCannotBeReplayed() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        assertEquals(true, commit(version, next, (slot, value) -> storage[slot] = value));
        assertEquals(false, commit(version, next, (slot, value) -> storage[slot] = value));
        next[0].setAmount(42);
        after[1].setAmount(42);
        assertEquals(1, transferPot.getInventorySlot(0).getAmount());
        assertEquals(1, storage[0].getAmount());
        assertEquals(Material.APPLE, storage[1].getType());
        assertEquals(3, storage[1].getAmount());
    }

    @Test
    void refusesAnOversizedDebitEvenIfItsRemainderWouldFit() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        for (int limit : new int[]{4, 128}) {
            int maximum = Math.min(limit, 64);
            storage[0] = new StubStack(maximum + 1);
            before[0] = storage[0].clone();
            after[0] = new StubStack(maximum);

            assertEquals(false, CookingPotTransfer.commit(transferPot, version, next, before, after, limit,
                    slot -> storage[slot], (slot, value) -> {
                        throw new AssertionError("a capped rollback would lose the original excess");
                    }));
            assertEquals(maximum + 1, storage[0].getAmount());
            assertNull(storage[1]);
            assertEquals(version, transferPot.getInventoryVersion());
            assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        }
    }

    @Test
    void anUnchangedOversizedSlotDoesNotBlockOtherTransfers() {
        ItemStack[] next = prepare();
        ItemStack untouched = new StubStack(65, Material.WHEAT);
        ItemStack[] original = {before[0], before[1], untouched.clone()};
        ItemStack[] target = {after[0], after[1], untouched.clone()};
        // The read and write callbacks only have access to slots 0 and 1.
        assertEquals(true, CookingPotTransfer.commit(transferPot, transferPot.getInventoryVersion(),
                next, original, target, 64, slot -> storage[slot], (slot, value) -> storage[slot] = value));
        assertEquals(1, storage[0].getAmount());
        assertEquals(3, storage[1].getAmount());
        assertEquals(1, transferPot.getInventorySlot(0).getAmount());
    }

    @Test
    void aSilentRejectionRestoresEarlierDebits() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        assertEquals(false, commit(version, next, (slot, value) -> {
            if (slot == 0) storage[slot] = value;
        }));
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(version, transferPot.getInventoryVersion());
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
    }

    @Test
    void cappedRefundIsRemovedBeforeRestoringTheOriginalDebit() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        assertEquals(false, commit(version, next, (slot, value) -> {
            if (slot == 1 && value != null) value.setAmount(1);
            storage[slot] = value;
        }));
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void cappedRefundIsReversedEvenIfTheSetterThrowsAfterWriting() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        var rejected = new IllegalArgumentException("capped");
        assertSame(rejected, assertThrows(IllegalArgumentException.class, () ->
                commit(version, next, (slot, value) -> {
                    storage[slot] = value;
                    if (slot == 1 && value != null) {
                        value.setAmount(1);
                        throw rejected;
                    }
                })));
        assertEquals(0, rejected.getSuppressed().length);
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(3, after[1].getAmount());
        assertEquals(Material.APPLE, transferPot.getInventorySlot(0).getType());
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void cappedRefundIsReversedIfTheFirstReadbackThrows() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        var rejected = new IllegalArgumentException("readback");
        boolean[] failed = {false};
        assertSame(rejected, assertThrows(IllegalArgumentException.class, () ->
                CookingPotTransfer.commit(transferPot, version, next, before, after, 64, slot -> {
                    if (slot == 1 && storage[slot] != null && !failed[0]) {
                        failed[0] = true;
                        throw rejected;
                    }
                    return storage[slot];
                }, (slot, value) -> {
                    if (slot == 1 && value != null) value.setAmount(1);
                    storage[slot] = value;
                })));
        assertEquals(0, rejected.getSuppressed().length);
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void aReplacementAfterCappingIsNeverOverwrittenDuringRollback() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        int[] reads = {0};
        assertThrows(IllegalStateException.class, () ->
                CookingPotTransfer.commit(transferPot, version, next, before, after, 64, slot -> {
                    if (slot == 1 && storage[slot] != null && ++reads[0] == 2) storage[slot].setAmount(2);
                    return storage[slot];
                }, (slot, value) -> {
                    if (slot == 1 && value != null) value.setAmount(1);
                    storage[slot] = value;
                }));
        assertEquals(2, storage[0].getAmount());
        assertEquals(2, storage[1].getAmount());
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void foreignStackSurvivesAndRollbackReportsFailureWithoutHidingTheSetterError() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        var rejected = new IllegalArgumentException("interrupted");
        var foreign = new StubStack(1, Material.WHEAT);
        assertSame(rejected, assertThrows(IllegalArgumentException.class, () ->
                commit(version, next, (slot, value) -> {
                    if (slot == 1 && value != null) {
                        value.setAmount(1);
                        storage[slot] = foreign;
                        throw rejected;
                    }
                    storage[slot] = value;
                })));
        assertEquals(1, rejected.getSuppressed().length);
        assertEquals(2, storage[0].getAmount());
        assertSame(foreign, storage[1]);
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void failureAfterCreditingTheRefundRestoresBothSlots() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        assertThrows(IllegalArgumentException.class, () ->
                commit(version, next, (slot, value) -> {
                    storage[slot] = value;
                    if (slot == 1 && value != null) throw new IllegalArgumentException("rejected");
                }));
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(version, transferPot.getInventoryVersion());
    }

    @Test
    void reentrantPotMutationAbortsAndRevertsStorage() {
        ItemStack[] next = prepare();
        assertEquals(false, commit(transferPot.getInventoryVersion(), next, (slot, value) -> {
            storage[slot] = value;
            if (slot == 1 && value != null) transferPot.setInventorySlot(2, new StubStack(4));
        }));
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(4, transferPot.getInventorySlot(2).getAmount());
    }

    @Test
    void refusesStaleStorageImbalanceAndOutputEditsBeforeAnyWrite() {
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        java.util.function.BiConsumer<Integer, ItemStack> reject = (slot, value) -> {
            throw new AssertionError("unexpected storage write");
        };
        storage[0] = new StubStack(2, Material.APPLE);
        assertEquals(false, commit(version, next, reject));
        storage[0] = new StubStack(2);
        next[0] = new StubStack(2);
        assertEquals(false, commit(version, next, reject));
        next[0] = new StubStack(1, Material.APPLE);
        assertEquals(false, commit(version, next, reject));
        next[0] = null;
        for (int slot : new int[]{6, 8}) {
            next[slot] = new StubStack(1);
            assertEquals(false, commit(version, next, reject));
            next[slot] = null;
        }
    }

    @Test
    void hopperTakingAnOutputInvalidatesTheFillWithoutTouchingEitherStorageSlot() {
        transferPot.setInventorySlotInternal(8, new StubStack(2));
        ItemStack[] next = prepare();
        long version = transferPot.getInventoryVersion();
        ItemStack observed = transferPot.getInventorySlot(8);
        assertEquals(true, transferPot.removeForAutomation(8, observed, observed, 1));
        assertEquals(false, commit(version, next, (slot, value) -> {
            throw new AssertionError("stale pot snapshot must not reach storage");
        }));
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(3, transferPot.getInventorySlot(0).getAmount());
        assertEquals(1, transferPot.getInventorySlot(8).getAmount());
    }

    @Test
    void refusesFillDuringOutputDelivery() {
        transferPot.setInventorySlotInternal(8, new StubStack(2));
        ItemStack[] next = prepare();
        transferPot.deliverOutput(8, 1, portion -> {
            assertEquals(false, commit(transferPot.getInventoryVersion(), next, (i, item) -> storage[i] = item));
            return false;
        });
        assertEquals(2, storage[0].getAmount());
        assertNull(storage[1]);
        assertEquals(2, transferPot.getInventorySlot(8).getAmount());
    }

    private static final class StubStack extends ItemStack {
        private int amount;

        private final Material type;

        StubStack(int amount) {
            this(amount, Material.STONE);
        }

        StubStack(int amount, Material type) {
            super();
            this.type = type;
            this.amount = amount;
        }

        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int value) { this.amount = value; }
        @Override public Material getType() { return type; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public boolean hasItemMeta() { return false; }
        @Override public ItemMeta getItemMeta() { return null; }
        @Override public ItemStack clone() { return new StubStack(amount, type); }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack stack && stack.type == type; }
    }
}
