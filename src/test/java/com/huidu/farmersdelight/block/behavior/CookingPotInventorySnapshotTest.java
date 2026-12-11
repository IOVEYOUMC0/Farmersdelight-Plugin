package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private static final class StubStack extends ItemStack {
        private int amount;

        StubStack(int amount) {
            super();
            this.amount = amount;
        }

        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int value) { this.amount = value; }
        @Override public Material getType() { return Material.STONE; }
        @Override public boolean hasItemMeta() { return false; }
        @Override public ItemMeta getItemMeta() { return null; }
        @Override public ItemStack clone() { return new StubStack(amount); }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack; }
    }
}
