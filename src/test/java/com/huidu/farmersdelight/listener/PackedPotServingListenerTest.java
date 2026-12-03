package com.huidu.farmersdelight.listener;

import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class PackedPotServingListenerTest {

    @Test
    void requiresExactlyTwoOccupiedSlotsInEitherCraftingGrid() {
        StubStack first = new StubStack("container", 4, 64);
        StubStack second = new StubStack("pot", 1, 1);
        assertArrayEquals(new int[]{1, 3},
                PackedPotServingListener.ingredientSlots(new ItemStack[]{null, first, null, second}));
        assertArrayEquals(new int[]{2, 8}, PackedPotServingListener.ingredientSlots(
                new ItemStack[]{null, null, second, null, null, null, null, null, first}));
        assertNull(PackedPotServingListener.ingredientSlots(new ItemStack[]{first, second, first, null}));
        assertNull(PackedPotServingListener.ingredientSlots(new ItemStack[]{first, null, null, null}));
        assertNull(PackedPotServingListener.ingredientSlots(new ItemStack[]{first, second}));
    }

    @Test
    void shiftPlanningRespectsItemAndInventoryLimitsWithoutEditingOriginalStacks() {
        StubStack original = new StubStack("meal", 14, 16);
        StubStack other = new StubStack("other", 64, 64);
        ItemStack[] storage = {original, other, null};
        assertEquals(18, PackedPotServingListener.insert(storage, original, 20, 64));
        assertEquals(16, storage[0].getAmount());
        assertSame(other, storage[1]);
        assertEquals(16, storage[2].getAmount());
        assertEquals(14, original.getAmount());
        assertEquals(0, PackedPotServingListener.insert(storage, original, 1, 64));

        ItemStack[] limited = new ItemStack[2];
        assertEquals(16, PackedPotServingListener.insert(limited, original, 20, 8));
        assertEquals(8, limited[0].getAmount());
        assertEquals(8, limited[1].getAmount());
    }

    private static final class StubStack extends ItemStack {
        private final String id;
        private final int amount;
        private final int limit;

        private StubStack(String id, int amount, int limit) {
            this.id = id;
            this.amount = amount;
            this.limit = limit;
        }

        @Override public boolean isEmpty() { return amount == 0; }
        @Override public int getAmount() { return amount; }
        @Override public int getMaxStackSize() { return limit; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack stack && id.equals(stack.id); }
        @Override public ItemStack asQuantity(int count) { return new StubStack(id, count, limit); }
    }
}
