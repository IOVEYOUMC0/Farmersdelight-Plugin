package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CookingPotConcurrencyTest {

    private static final int OUTPUT_SLOT = 8;  // CookingPotLayout.DEFAULT's single output slot.

    @Test
    void concurrentTakesNeverOverDeliver_eightViewersOneAtATime() throws Exception {
        CookingPotBlockEntity be = freshPot();
        seedOutput(be, 64);

        int viewers = 8;
        int takesPerViewer = 8;  // 8 viewers × 8 takes × 1 each = 64 → exactly drains the stack.
        AtomicInteger taken = new AtomicInteger(0);
        runConcurrently(viewers, () -> {
            for (int i = 0; i < takesPerViewer; i++) {
                CookingPotBlockEntity.TakenMeal meal = be.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, 1);
                if (meal != null && meal.item() != null) {
                    taken.addAndGet(meal.item().getAmount());
                }
            }
        });

        assertEquals(64, taken.get(),
                "8 viewers × 8 takes × 1 should sum to the original 64 — never higher (dup) or lower (lost).");
        CookingPotBlockEntity.TakenMeal residual = be.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, 1);
        assertNull(residual, "Output slot must be empty after exactly 64 single-item takes.");
    }

    @Test
    void oversubscribedConcurrentTakesAreCappedByStock() throws Exception {
        CookingPotBlockEntity be = freshPot();
        seedOutput(be, 64);

        int viewers = 8;
        int requestedPerTake = 16;  // 8 × 16 = 128 requested, but stock is only 64.
        AtomicInteger taken = new AtomicInteger(0);
        runConcurrently(viewers, () -> {
            CookingPotBlockEntity.TakenMeal meal = be.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, requestedPerTake);
            if (meal != null && meal.item() != null) {
                taken.addAndGet(meal.item().getAmount());
            }
        });

        assertEquals(64, taken.get(),
                "Oversubscribed take requests must total exactly the stock — clamped by inventoryLock.");
    }

    @Test
    void takeFromClearedSlotReturnsNull_simulatingBlockBreakRace() {
        CookingPotBlockEntity be = freshPot();
        seedOutput(be, 32);
        // closeOpenGuisAt(world,x,y,z) tears the BE state down ahead of the actual block break to
        // prevent a click from racing in after; the test simulates the clear here and asserts a stray click
        // can't manufacture an item.
        be.setInventorySlotInternal(OUTPUT_SLOT, null);
        assertNull(be.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, 1),
                "Take from a cleared slot must return null — the dup the closeOpenGuisAt comment warns about.");
    }

    @Test
    void interleavedClearsAndTakesNeverDuplicateAcrossClears() throws Exception {
        CookingPotBlockEntity be = freshPot();

        int rounds = 32;
        int stackPerRound = 16;
        AtomicInteger stocked = new AtomicInteger(0);
        AtomicInteger taken = new AtomicInteger(0);

        AtomicInteger cleared = new AtomicInteger();
        List<Runnable> work = new ArrayList<>();
        work.add(() -> {
            for (int i = 0; i < rounds; i++) {
                be.setInventorySlotInternal(OUTPUT_SLOT, new StubStack(stackPerRound));
                stocked.addAndGet(stackPerRound);
                Thread.yield();
                be.withInventoryLock(() -> {
                    var remaining = be.getInventorySlot(OUTPUT_SLOT);
                    if (remaining != null) cleared.addAndGet(remaining.getAmount());
                    be.setInventorySlotInternal(OUTPUT_SLOT, null);
                });
            }
        });
        for (int v = 0; v < 4; v++) {
            work.add(() -> {
                for (int i = 0; i < rounds * stackPerRound; i++) {
                    var meal = be.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, 1);
                    if (meal != null) taken.addAndGet(meal.item().getAmount());
                }
            });
        }
        runConcurrently(work);
        assertEquals(rounds * stackPerRound, stocked.get());
        assertEquals(stocked.get(), taken.get() + cleared.get());
        assertNull(be.getInventorySlot(OUTPUT_SLOT));
    }

    @Test
    void pausedDeliveryBlocksOtherTakesAndRetainsTheSavedSource() throws Exception {
        var pot = freshPot();
        seedOutput(pot, 4);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> pot.deliverOutput(OUTPUT_SLOT, 3, offered -> {
                assertFalse(Thread.holdsLock(pot.getLock()));
                started.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
                return false;
            }));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                pool.submit(() -> {
                    assertTrue(pot.hasOutputReservation());
                    assertNull(pot.deliverOutput(OUTPUT_SLOT, 2, item -> true));
                    assertNull(pot.takeMealPortion(1));
                    assertFalse(pot.removeForAutomation(OUTPUT_SLOT, pot.getInventorySlot(OUTPUT_SLOT), new StubStack(4), 1));
                    assertNull(pot.takeOutputSlotPortionForDelivery(OUTPUT_SLOT, 1));
                    pot.tryMovePendingToOutput();
                    var saved = CookingPotBlockEntityController.snapshot(pot, false);
                    assertEquals(4, saved.items()[OUTPUT_SLOT].getAmount());
                }).get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            assertNull(first.get(5, TimeUnit.SECONDS));
        }
        assertFalse(pot.hasOutputReservation());
        assertEquals(4, pot.deliverOutput(OUTPUT_SLOT, 10, item -> true).getAmount());
        assertNull(pot.getInventorySlot(OUTPUT_SLOT));
    }

    @Test
    void throwingCallbackReleasesTheReservationAndDoesNotMutateTheSource() {
        var pot = freshPot();
        seedOutput(pot, 4);
        assertThrows(IllegalStateException.class, () -> pot.deliverOutput(OUTPUT_SLOT, 3, item -> {
            item.setAmount(0);
            throw new IllegalStateException("refused");
        }));
        assertEquals(4, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
        assertEquals(3, pot.deliverOutput(OUTPUT_SLOT, 3, item -> {
            item.setAmount(0);
            return true;
        }).getAmount());
        assertEquals(1, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
    }

    @Test
    void competingRecipeFillsOnlyRefundTheOriginalStackToOneViewer() throws Exception {
        var pot = freshPot();
        pot.setInventorySlot(0, new StubStack(3, Material.APPLE));
        var next = pot.getInventory();
        long version = pot.getInventoryVersion();
        next[0] = new StubStack(1);
        AtomicInteger succeeded = new AtomicInteger();
        runConcurrently(2, () -> {
            ItemStack[] storage = {new StubStack(2), null};
            ItemStack[] after = {new StubStack(1), new StubStack(3, Material.APPLE)};
            boolean filled = CookingPotTransfer.commit(pot, version, next, storage.clone(), after, 64,
                    i -> storage[i], (i, stack) -> storage[i] = stack);
            assertEquals(Material.STONE, storage[0].getType());
            assertEquals(filled ? 1 : 2, storage[0].getAmount());
            if (filled) {
                succeeded.incrementAndGet();
                assertEquals(Material.APPLE, storage[1].getType());
                assertEquals(3, storage[1].getAmount());
            } else {
                assertNull(storage[1]);
            }
        });
        assertEquals(1, succeeded.get());
        assertEquals(Material.STONE, pot.getInventorySlot(0).getType());
        assertEquals(1, pot.getInventorySlot(0).getAmount());
    }

    @Test
    void hopperAndViewersCannotBothClaimTheLastPortion() throws Exception {
        var pot = freshPot();
        seedOutput(pot, 1);
        var observed = pot.getInventorySlot(OUTPUT_SLOT);
        AtomicInteger taken = new AtomicInteger();
        Runnable viewer = () -> {
            if (pot.deliverOutput(OUTPUT_SLOT, 1, item -> true) != null) taken.incrementAndGet();
        };
        Runnable hopper = () -> {
            if (pot.removeForAutomation(OUTPUT_SLOT, observed, observed, 1)) taken.incrementAndGet();
        };
        runConcurrently(List.of(viewer, viewer, hopper, hopper));
        assertEquals(1, taken.get());
        assertNull(pot.getInventorySlot(OUTPUT_SLOT));
        assertFalse(pot.removeForAutomation(OUTPUT_SLOT, observed, observed, 1));
    }

    @Test
    void staleHopperCannotTakeFromChangedStackOrFromReplacedDish() {
        var pot = freshPot();
        seedOutput(pot, 4);
        var observed = pot.getInventorySlot(OUTPUT_SLOT);
        assertEquals(1, pot.deliverOutput(OUTPUT_SLOT, 1, item -> true).getAmount());
        assertFalse(pot.removeForAutomation(OUTPUT_SLOT, observed, observed, 1));
        assertFalse(pot.removeForAutomation(OUTPUT_SLOT, new StubStack(3, Material.DIRT), new StubStack(3, Material.DIRT), 1));
        assertEquals(3, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
        assertTrue(pot.removeForAutomation(OUTPUT_SLOT, pot.getInventorySlot(OUTPUT_SLOT), new StubStack(3), 1));
        assertEquals(2, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
    }

    @Test
    void replacingOrGrowingAnExposedStackCannotWithdrawAnUnrelatedItem() {
        var pot = freshPot();
        seedOutput(pot, 7);
        var baseline = pot.getInventorySlot(OUTPUT_SLOT);
        assertFalse(pot.removeForAutomation(OUTPUT_SLOT, baseline, new StubStack(7, Material.DIRT), 1));
        assertFalse(pot.removeForAutomation(OUTPUT_SLOT, baseline, new StubStack(8), 1));
        assertEquals(7, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
        assertTrue(pot.removeForAutomation(OUTPUT_SLOT, baseline, new StubStack(7), 1));
        assertEquals(6, pot.getInventorySlot(OUTPUT_SLOT).getAmount());
    }

    @Test
    void concurrentSavesKeepTheLedgerProgressContainerAndPendingBatchTogether() throws Exception {
        var pot = freshPot();
        installBatch(pot, 1);
        var original = CookingPotBlockEntityController.snapshot(pot, false);
        runConcurrently(List.of(() -> {
            for (int i = 0; i < 2000; i++) installBatch(pot, 1 + i % 2);
        }, () -> {
            for (int i = 0; i < 2000; i++) {
                var saved = CookingPotBlockEntityController.snapshot(pot, false);
                int n = saved.items()[6].getAmount();
                assertEquals(n, saved.container().getAmount());
                assertEquals(n, saved.recipes().getInt("dish"));
                assertEquals(n, saved.progress().ticks());
                assertEquals("dish" + n, saved.progress().recipe());
                assertEquals(100 + n, saved.progress().duration());
                var packed = CookingPotBlockEntityController.snapshot(pot, true);
                assertEquals(packed.items()[6].getAmount(), packed.container().getAmount());
                assertEquals(0, packed.progress().ticks());
                assertNull(packed.progress().recipe());
                assertNull(packed.recipes());
                assertNull(packed.items()[0]);
            }
        }));
        assertEquals(1, original.items()[6].getAmount());
        assertEquals(1, original.recipes().getInt("dish"));
    }

    private static void installBatch(CookingPotBlockEntity pot, int n) {
        var items = new ItemStack[9];
        items[0] = new StubStack(n);
        items[6] = new StubStack(n);
        var ledger = new net.momirealms.craftengine.libraries.nbt.CompoundTag();
        ledger.putInt("dish", n);
        pot.restoreInventory(CookingPotLayout.DEFAULT, items, ledger,
                new CookingPotBlockEntity.Progress("dish" + n, null, n, 100 + n), new StubStack(n));
    }

    // ----- helpers -----

    private static CookingPotBlockEntity freshPot() {
        // null World keeps syncWorldlyContainer() a no-op so CE's block manager is not dragged into the test.
        return new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0), null, CookingPotLayout.DEFAULT, null);
    }

    private static void seedOutput(CookingPotBlockEntity be, int amount) {
        be.setInventorySlotInternal(OUTPUT_SLOT, new StubStack(amount));
        assertNotNull(be.getMealDisplayItem(), "Stub stack must land in the output slot before the race starts.");
    }

    private static void runConcurrently(int threads, Runnable body) throws Exception {
        runConcurrently(java.util.Collections.nCopies(threads, body));
    }

    private static void runConcurrently(List<Runnable> work) throws Exception {
        var start = new CyclicBarrier(work.size());
        List<Callable<Void>> calls = new ArrayList<>();
        for (Runnable worker : work) {
            calls.add(() -> {
                start.await(5, TimeUnit.SECONDS);
                worker.run();
                return null;
            });
        }
        try (var pool = Executors.newFixedThreadPool(work.size())) {
            for (var future : pool.invokeAll(calls, 15, TimeUnit.SECONDS)) future.get();
        }
    }

    static final class StubStack extends ItemStack {
        private int amount;
        private final Material type;
        private final int maxStackSize;

        StubStack(int amount) {
            this(amount, Material.STONE);
        }

        StubStack(int amount, Material type) {
            this(amount, type, 64);
        }

        StubStack(int amount, Material type, int maxStackSize) {
            super();
            this.amount = amount;
            this.type = type;
            this.maxStackSize = maxStackSize;
        }

        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int n) { this.amount = n; }
        @Override public Material getType() { return type; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public boolean hasItemMeta() { return false; }
        @Override public ItemMeta getItemMeta() { return null; }
        @Override public ItemStack clone() { return new StubStack(amount, type, maxStackSize); }
        @Override public int getMaxStackSize() { return maxStackSize; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack && type == other.getType(); }
    }
}
