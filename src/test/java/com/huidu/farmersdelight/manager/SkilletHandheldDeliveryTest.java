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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkilletHandheldDeliveryTest {

    @Test
    void cancelledSecondOverflowDropRemovesTheFirstAndRestoresInventory() {
        ItemStack[] slots = {new Stack(64), new Stack(1)};
        Player player = player(slots);
        AtomicBoolean firstEntityValid = new AtomicBoolean(true);
        List<Item> spawned = new ArrayList<>();
        int[] calls = {0};

        var result = SkilletHandheldCooking.settleHandheldOutputs(player,
                new ItemStack[]{new Stack(64), new Stack(1)}, List.of(new Stack(2), new Stack(3)),
                (at, stack, entities) -> {
                    if (++calls[0] == 2) return false;
                    Item entity = proxy(Item.class, (object, method, args) -> switch (method.getName()) {
                        case "isValid" -> firstEntityValid.get();
                        case "remove" -> { firstEntityValid.set(false); yield null; }
                        default -> throw new AssertionError(method.getName());
                    });
                    spawned.add(entity);
                    entities.add(entity);
                    return true;
                });

        assertFalse(result.delivered());
        assertTrue(result.rolledBack());
        assertEquals(64, slots[0].getAmount());
        assertEquals(1, slots[1].getAmount());
        assertFalse(firstEntityValid.get());
    }

    @Test
    void acceptedOverflowDropsAllRemainders() {
        ItemStack[] slots = {new Stack(64)};
        Player player = player(slots);
        int[] delivered = {0};
        var result = SkilletHandheldCooking.settleHandheldOutputs(player,
                new ItemStack[]{new Stack(64)}, List.of(new Stack(2), new Stack(3)),
                (at, stack, entities) -> { delivered[0] += stack.getAmount(); return true; });
        assertTrue(result.delivered());
        assertEquals(5, delivered[0]);
    }

    private static Player player(ItemStack[] slots) {
        PlayerInventory inventory = proxy(PlayerInventory.class, (object, method, args) -> switch (method.getName()) {
            case "getInventory" -> null;
            case "setContents" -> { ItemStack[] next = (ItemStack[]) args[0]; System.arraycopy(next, 0, slots, 0, slots.length); yield null; }
            default -> throw new AssertionError(method.getName());
        });
        World world = proxy(World.class, (object, method, args) -> null);
        return proxy(Player.class, (object, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getLocation" -> new Location(world, 0, 64, 0);
            case "getWorld" -> world;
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
