package com.huidu.farmersdelight.manager;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import com.huidu.farmersdelight.api.util.ItemDelivery;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkilletHandheldDeliveryTest {

    @Test
    void rejectedPartialMergeRestoresOnlyPaymentAndInsertedAmount() {
        ItemStack[] slots = {new Stack(63), new Stack(1), new Stack(9)};
        Player player = player(slots, false);
        assertFalse(ItemDelivery.settleHandheld(player, player.getInventory(), 1, new Stack(2), new Stack(5), true));
        assertEquals(63, slots[0].getAmount());
        assertEquals(2, slots[1].getAmount());
        assertEquals(8, slots[2].getAmount());
    }

    @Test
    void acceptedOverflowAfterExceptionCommitsOnce() {
        ItemStack[] slots = {new Stack(63), new Stack(1), new Stack(9)};
        Player player = player(slots, true);
        assertTrue(ItemDelivery.settleHandheld(player, player.getInventory(), 1, new Stack(2), new Stack(5), true));
        assertEquals(64, slots[0].getAmount());
        assertEquals(1, slots[1].getAmount());
        assertEquals(8, slots[2].getAmount());
    }

    @SuppressWarnings("unchecked")
    private static Player player(ItemStack[] slots, boolean accepted) {
        PlayerInventory inventory = proxy(PlayerInventory.class, (object, method, args) -> switch (method.getName()) {
            case "getStorageContents" -> slots.clone();
            case "getItem" -> slots[(int) args[0]];
            case "setItem" -> { slots[(int) args[0]] = (ItemStack) args[1]; yield null; }
            case "addItem" -> {
                slots[0].setAmount(64);
                yield new HashMap<>(Map.of(0, new Stack(4)));
            }
            default -> throw new AssertionError(method.getName());
        });
        World world = proxy(World.class, (object, method, args) -> {
            if (!method.getName().equals("dropItemNaturally")) throw new AssertionError(method.getName());
            slots[2].setAmount(8);
            Item item = proxy(Item.class, (entity, operation, params) -> switch (operation.getName()) {
                case "isValid" -> accepted;
                case "getItemStack" -> args[1];
                default -> throw new AssertionError(operation.getName());
            });
            ((java.util.function.Consumer<Item>) args[2]).accept(item);
            if (accepted) throw new IllegalStateException("after spawn");
            return item;
        });
        return proxy(Player.class, (object, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getLocation" -> new Location(world, 0, 64, 0);
            default -> throw new AssertionError(method.getName());
        });
    }

    private static final class Stack extends ItemStack {
        private int amount;
        Stack(int amount) { this.amount = amount; }
        @Override public Material getType() { return Material.COD; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof Stack; }
        @Override public ItemStack clone() { return new Stack(amount); }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
