package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CookingPotInventorySnapshotTest {

    @Test
    void getInventoryReturnsADeepSnapshot() {
        CookingPotBlockEntity pot = new CookingPotBlockEntity(null, new BlockPosKey(0, 0, 0), null,
                CookingPotLayout.DEFAULT, null);
        pot.setInventorySlot(8, new StubStack(3));

        ItemStack[] snapshot = pot.getInventory();
        snapshot[8].setAmount(64);

        assertEquals(3, pot.getInventory()[8].getAmount(),
                "mutating a returned snapshot must not change the pot inventory");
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
