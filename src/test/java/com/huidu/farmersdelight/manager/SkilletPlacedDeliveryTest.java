package com.huidu.farmersdelight.manager;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class SkilletPlacedDeliveryTest {
    private final UUID owner = UUID.randomUUID();
    private int restored, credited, produced, launched, reviews;
    private boolean valid, failBeforeSpawn, failAfterSpawn, failVelocity;
    private String change = "";
    private ItemStack observed;
    private final Item drop = proxy(Item.class, (self, method, args) -> switch (method.getName()) {
        case "isValid" -> valid;
        case "getItemStack" -> {
            if (change.equals("unreadable")) throw new IllegalStateException("retired");
            yield observed;
        }
        case "setVelocity" -> {
            if (failVelocity) throw new IllegalStateException("velocity");
            assertEquals(new Vector(0.08, 0.25, 0.0), args[0]);
            launched++;
            yield null;
        }
        default -> throw new AssertionError(method.getName());
    });

    @SuppressWarnings("unchecked")
    private final World world = proxy(World.class, (self, method, args) -> {
        assertEquals("dropItem", method.getName());
        if (failBeforeSpawn) throw new IllegalStateException("spawn");
        ((Consumer<Item>) args[2]).accept(drop);
        observed = (ItemStack) args[1];
        if (change.equals("quantity")) observed.setAmount(1);
        if (change.equals("components")) observed = new Stack(2, true);
        if (change.equals("identity")) return proxy(Item.class, Proxy.getInvocationHandler(drop));
        if (failAfterSpawn) throw new IllegalStateException("spawn callback");
        return drop;
    });

    @Test
    void cancellationKeepsAnEntireStackAndProgressUntilTheNextAcceptedSpawn() {
        SkilletData skillet = ready(3);
        deliver(skillet);
        assertEquals(3, skillet.storedItem.getAmount());
        assertEquals(100, skillet.cookingProgress);
        assertEquals(owner, skillet.ownerId);
        assertEquals(1, restored);
        assertEquals(0, credited);
        assertEquals(0, produced);
        assertEquals(0, launched);

        valid = true;
        deliver(skillet);
        assertEquals(2, skillet.storedItem.getAmount());
        assertEquals(0, skillet.cookingProgress);
        assertEquals(1, restored);
        assertEquals(1, credited);
        assertEquals(2, produced);
        assertEquals(1, launched);
    }

    @Test
    void spawnFailureRestoresTheLastIngredientAndOwnerBeforeSaving() {
        SkilletData skillet = ready(1);
        failBeforeSpawn = true;
        assertThrows(IllegalStateException.class, () -> deliver(skillet));
        assertEquals(1, skillet.storedItem.getAmount());
        assertEquals(1, restored);
        assertEquals(0, credited);
        assertEquals(0, produced);
    }

    @Test
    void validEntityFromCallbackStillCommitsWhenWorldThrows() {
        SkilletData skillet = ready(1);
        valid = failAfterSpawn = true;
        deliver(skillet);
        assertNull(skillet.storedItem);
        assertEquals(0, restored);
        assertEquals(1, credited);
        assertEquals(2, produced);
    }

    @Test
    void velocityFailureAfterDeliveryCannotRefundOrSuppressCredit() {
        SkilletData skillet = ready(1);
        valid = failVelocity = true;
        assertThrows(IllegalStateException.class, () -> deliver(skillet));
        assertNull(skillet.storedItem);
        assertEquals(0, restored);
        assertEquals(1, credited);
        assertEquals(2, produced);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "quantity", "components", "identity", "unreadable", "invalid after exception"
    })
    void uncertainDropReservesExactlyOneIngredientWithoutRewardsOrVelocity(String mode) {
        SkilletData skillet = ready(3);
        change = mode;
        failAfterSpawn = mode.equals("invalid after exception");
        valid = !failAfterSpawn;
        deliver(skillet);
        assertEquals(2, skillet.storedItem.getAmount());
        assertEquals(0, skillet.cookingProgress);
        assertEquals(1, reviews);
        assertEquals(0, restored);
        assertEquals(0, credited);
        assertEquals(0, produced);
        assertEquals(0, launched);
    }

    private SkilletData ready(int amount) {
        SkilletData skillet = new SkilletData(new Location(world, 10, 64, 8), 100);
        skillet.storedItem = new Stack(amount);
        skillet.ownerId = owner;
        skillet.ownerName = "Cook";
        skillet.cookingProgress = 100;
        return skillet;
    }

    private void deliver(SkilletData skillet) {
        var settlement = SkilletManager.settleFinishedCooking(skillet, false);
        assertNotNull(settlement);
        SkilletManager.deliverPlacedOutput(skillet, settlement, () -> new Stack(2), () -> BlockFace.EAST,
                () -> {
                    assertFalse(Thread.holdsLock(skillet));
                    assertEquals(owner, skillet.ownerId);
                    assertEquals("Cook", skillet.ownerName);
                    assertEquals(100, skillet.cookingProgress);
                    assertEquals(settlement.previous().amount(), skillet.storedItem.getAmount());
                    restored++;
                },
                output -> {
                    assertFalse(Thread.holdsLock(skillet));
                    assertTrue(valid);
                    assertEquals(owner, settlement.ownerId());
                    credited++;
                    produced += output.getAmount();
                },
                pending -> {
                    assertFalse(Thread.holdsLock(skillet));
                    assertEquals(2, pending.getAmount());
                    assertTrue(pending.isSimilar(new Stack(2)));
                    reviews++;
                });
    }

    private static final class Stack extends ItemStack {
        private int amount;
        private final boolean changed;
        Stack(int amount) { this(amount, false); }
        Stack(int amount, boolean changed) { this.amount = amount; this.changed = changed; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof Stack s && s.changed == changed; }
        @Override public ItemStack clone() { return new Stack(amount, changed); }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
