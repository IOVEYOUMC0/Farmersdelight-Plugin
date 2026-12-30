package com.huidu.farmersdelight.api.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Overflow delivery must report a refused spawn instead of assuming the drop worked. */
class ItemDeliveryTest {

    private Field serverField;
    private Object previousServer;

    @BeforeEach
    void installServerStub() throws ReflectiveOperationException {
        serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        previousServer = serverField.get(null);
        Server server = proxy(Server.class, (instance, method, args) -> {
            if (method.getName().equals("getLogger")) {
                return Logger.getLogger("ItemDeliveryTest");
            }
            throw new AssertionError(method.getName());
        });
        serverField.set(null, server);
    }

    @AfterEach
    void restoreServer() throws ReflectiveOperationException {
        serverField.set(null, previousServer);
    }

    @Test
    void thirdPartyChangesAndUnreadableEntitiesCannotAuthorizeRefund() {
        for (boolean unreadable : new boolean[]{true, false}) {
            Item entity = proxy(Item.class, (self, method, args) -> switch (method.getName()) {
                case "getItemStack" -> {
                    if (unreadable) throw new IllegalStateException("retired");
                    yield stack(2);
                }
                case "isValid" -> true;
                default -> throw new AssertionError(method.getName());
            });
            World world = proxy(World.class, (self, method, args) -> entity);
            assertEquals(ItemDelivery.Outcome.UNKNOWN, ItemDelivery.spawn(world, location(world), stack(), null));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void differentReturnedEntityRequiresReviewEvenIfTheFirstEntityWasRemoved() {
        Item original = proxy(Item.class, (self, method, args) -> false);
        Item replacement = proxy(Item.class, (self, method, args) -> switch (method.getName()) {
            case "getItemStack" -> stack();
            case "isValid" -> true;
            default -> throw new AssertionError(method.getName());
        });
        World world = proxy(World.class, (self, method, args) -> {
            ((java.util.function.Consumer<Item>) args[2]).accept(original);
            return replacement;
        });
        assertEquals(ItemDelivery.Outcome.UNKNOWN, ItemDelivery.spawn(world, location(world), stack(), null));
    }

    @Test
    void anInvalidSpawnIsReportedAsFailure() {
        assertFalse(ItemDelivery.dropVerified(world(false, false), location(null), stack()));
    }

    @Test
    void aValidSpawnIsReportedAsSuccess() {
        assertTrue(ItemDelivery.dropVerified(world(true, false), location(null), stack()));
    }

    @Test
    void publicWorldDropReceiptReportsCancelledSpawn() {
        assertFalse(ItemDelivery.tryDrop(world(false, false), location(null), stack()));
    }

    @Test
    void publicWorldDropReceiptReportsAcceptedSpawn() {
        assertTrue(ItemDelivery.tryDrop(world(true, false), location(null), stack()));
    }

    @Test
    void aThrowAfterInsertionWithAValidEntityStillCountsAsDelivered() {
        assertTrue(ItemDelivery.dropVerified(world(true, true), location(null), stack()));
    }

    @Test
    void aThrowBeforeAnyEntityIsPropagated() {
        assertThrows(IllegalStateException.class,
                () -> ItemDelivery.dropVerified(world(false, true), location(null), stack()));
    }

    @Test
    void aRefusedOverflowDropDoesNotThrow() {
        AtomicInteger drops = new AtomicInteger();
        World world = countingWorld(false, drops);
        Player player = player(world);

        assertDoesNotThrow(() -> ItemDelivery.giveOrDrop(player, location(world), stack()));
        assertTrue(drops.get() == 1);
    }

    @Test
    void aValidOverflowDropRunsOnce() {
        AtomicInteger drops = new AtomicInteger();
        World world = countingWorld(true, drops);
        Player player = player(world);

        ItemDelivery.giveOrDrop(player, location(world), stack());
        assertTrue(drops.get() == 1);
    }

    @Test
    void rejectedOverflowRestoresInventoryForTransactionalCallers() {
        AtomicInteger drops = new AtomicInteger();
        AtomicInteger restores = new AtomicInteger();
        AtomicInteger adds = new AtomicInteger();
        World world = countingWorld(false, drops);
        ItemStack[] slots = {stack(63)};
        PlayerInventory inventory = proxy(PlayerInventory.class, (proxy, method, args) -> switch (method.getName()) {
            case "getStorageContents" -> slots.clone();
            case "addItem" -> {
                adds.incrementAndGet();
                slots[0].setAmount(64);
                yield new HashMap<>(Map.of(0, new StubStack()));
            }
            case "setItem" -> {
                assertEquals(0, args[0]);
                slots[0] = (ItemStack) args[1];
                restores.incrementAndGet();
                yield null;
            }
            default -> throw new AssertionError(method.getName());
        });
        Player player = proxy(Player.class, (proxy, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getWorld" -> world;
            case "getLocation" -> location(world);
            case "getName" -> "Probe";
            case "getUniqueId" -> UUID.randomUUID();
            default -> throw new AssertionError(method.getName());
        });

        assertFalse(ItemDelivery.tryGiveOrDrop(player, location(world), stack(2)));
        assertEquals(63, slots[0].getAmount());
        assertEquals(1, adds.get());
        assertEquals(1, restores.get(), "partial inventory insertion is rolled back before the source is restored");
        assertEquals(1, drops.get());
    }

    @Test
    void rejectedOverflowRestoresAliasedMirrorStacks() {
        ItemStack[] slots = {new StubStack(60)};
        AtomicInteger droppedAmount = new AtomicInteger();
        World world = mirrorDropWorld(false, droppedAmount);
        PlayerInventory inventory = mirrorInventory(slots);
        Player player = player(inventory, world);

        assertFalse(ItemDelivery.tryGiveOrDrop(player, location(world), stack(10)));

        assertEquals(60, slots[0].getAmount(), "rollback restores the original stack amount");
        assertEquals(0, droppedAmount.get(), "a cancelled spawn creates no world delivery");
    }

    @Test
    void successfulPartialMergeAndOverflowDropDeliverTheRequestedTotalOnce() {
        ItemStack[] slots = {new StubStack(60)};
        AtomicInteger droppedAmount = new AtomicInteger();
        World world = mirrorDropWorld(true, droppedAmount);
        PlayerInventory inventory = mirrorInventory(slots);
        Player player = player(inventory, world);

        assertTrue(ItemDelivery.tryGiveOrDrop(player, location(world), stack(10)));

        assertEquals(64, slots[0].getAmount());
        assertEquals(6, droppedAmount.get());
        assertEquals(70, slots[0].getAmount() + droppedAmount.get());
    }

    @Test
    void refusedAndThrowingDropsPreserveChangesOutsideTheInsertion() {
        for (int initial : new int[]{60, 64}) {
            for (int changed : new int[]{8, 10}) {
                for (boolean fail : new boolean[]{false, true}) {
                    ItemStack[] slots = {stack(initial), stack(9)};
                    var world = changingWorld(() -> slots[1].setAmount(changed), fail, false);
                    assertFalse(ItemDelivery.tryGiveOrDrop(player(mirrorInventory(slots), world), location(world), stack(10)));
                    assertEquals(initial, slots[0].getAmount());
                    assertEquals(changed, slots[1].getAmount());
                }
            }
        }
    }

    @Test
    void callbackMutationOfTheCallersMirrorCannotChangeTheReceipt() {
        ItemStack request = stack(10);
        ItemStack[] slots = {stack(60)};
        var world = changingWorld(() -> request.setAmount(1), false, false);
        assertFalse(ItemDelivery.tryGiveOrDrop(player(mirrorInventory(slots), world), location(world), request));
        assertEquals(60, slots[0].getAmount());
        assertEquals(1, request.getAmount());
    }

    @Test
    void detailedPlayerReceiptDistinguishesSuccessRefusalAndPendingReview() {
        for (var expected : ItemDelivery.Outcome.values()) {
            ItemStack[] slots = {stack(60)};
            var world = changingWorld(() -> {
                if (expected == ItemDelivery.Outcome.UNKNOWN) slots[0] = stack(17);
            }, false, expected == ItemDelivery.Outcome.ACCEPTED);
            assertEquals(expected, ItemDelivery.giveOrDropWithReceipt(
                    player(mirrorInventory(slots), world), location(world), stack(10)));
            assertEquals(switch (expected) {
                case ACCEPTED -> 64;
                case REFUSED -> 60;
                case UNKNOWN -> 17;
            }, slots[0].getAmount());
        }
    }

    @Test
    void conflictingPartialInsertionDoesNotAuthorizeAFullRefund() {
        ItemStack[] slots = {stack(60)};
        var world = changingWorld(() -> slots[0] = stack(17), false, false);
        assertTrue(ItemDelivery.tryGiveOrDrop(player(mirrorInventory(slots), world), location(world), stack(10)));
        assertEquals(17, slots[0].getAmount());
    }

    @Test
    void validEntityAfterThrowCommitsPartialMerge() {
        ItemStack[] slots = {stack(60), stack(9)};
        var world = changingWorld(() -> slots[1].setAmount(8), true, true);
        assertTrue(ItemDelivery.tryGiveOrDrop(player(mirrorInventory(slots), world), location(world), stack(10)));
        assertEquals(64, slots[0].getAmount());
        assertEquals(8, slots[1].getAmount());
    }

    static World changingWorld(Runnable action, boolean fail, boolean valid) {
        World delegate = world(valid, fail);
        return proxy(World.class, (object, method, args) -> {
            if (method.getName().equals("dropItemNaturally")) action.run();
            return Proxy.getInvocationHandler(delegate).invoke(delegate, method, args);
        });
    }

    private static ItemStack stack() {
        return stack(1);
    }

    private static ItemStack stack(int amount) {
        return new StubStack(amount);
    }

    private static Location location(World world) {
        return new Location(world, 0, 64, 0);
    }

    @SuppressWarnings("unchecked")
    private static Player player(World world) {
        UUID id = UUID.randomUUID();
        Inventory inventory = proxy(PlayerInventory.class, (proxy, method, args) -> {
            if (method.getName().equals("addItem")) {
                Map<Integer, ItemStack> leftover = new HashMap<>();
                leftover.put(0, new StubStack());
                return leftover;
            }
            throw new AssertionError(method.getName());
        });
        return proxy(Player.class, (proxy, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getWorld" -> world;
            case "getLocation" -> location(world);
            case "getName" -> "Probe";
            case "getUniqueId" -> id;
            default -> throw new AssertionError(method.getName());
        });
    }

    private static Player player(PlayerInventory inventory, World world) {
        UUID id = UUID.randomUUID();
        return proxy(Player.class, (proxy, method, args) -> switch (method.getName()) {
            case "getInventory" -> inventory;
            case "getWorld" -> world;
            case "getLocation" -> location(world);
            case "getName" -> "MirrorProbe";
            case "getUniqueId" -> id;
            default -> throw new AssertionError(method.getName());
        });
    }

    private static PlayerInventory mirrorInventory(ItemStack[] slots) {
        return proxy(PlayerInventory.class, (proxy, method, args) -> switch (method.getName()) {
            case "getStorageContents" -> slots.clone();
            case "setItem" -> { slots[(int) args[0]] = (ItemStack) args[1]; yield null; }
            case "addItem" -> {
                ItemStack input = ((ItemStack[]) args[0])[0];
                int amount = input.getAmount();
                for (ItemStack existing : slots) {
                    if (existing != null && existing.isSimilar(input)) {
                        int moved = Math.min(amount, 64 - existing.getAmount());
                        existing.setAmount(existing.getAmount() + moved);
                        amount -= moved;
                        break;
                    }
                }
                yield amount == 0 ? new HashMap<Integer, ItemStack>()
                        : new HashMap<>(Map.of(0, new StubStack(amount)));
            }
            default -> throw new AssertionError(method.getName());
        });
    }

    private static World mirrorDropWorld(boolean valid, AtomicInteger droppedAmount) {
        ItemStack[] spawned = new ItemStack[1];
        Item entity = proxy(Item.class, (object, method, args) -> {
            if (method.getName().equals("getItemStack")) return spawned[0];
            if (method.getName().equals("isValid")) {
                return valid;
            }
            throw new AssertionError(method.getName());
        });
        return proxy(World.class, (proxy, method, args) -> {
            if (method.getName().equals("dropItemNaturally")) {
                if (valid) {
                    droppedAmount.addAndGet(((ItemStack) args[1]).getAmount());
                }
                if (args.length == 3) {
                    spawned[0] = (ItemStack) args[1];
                    ((Consumer<Item>) args[2]).accept(entity);
                }
                return entity;
            }
            if (method.getName().equals("getName") || method.getName().equals("toString")) {
                return "mirror-world";
            }
            throw new AssertionError(method.getName());
        });
    }

    @SuppressWarnings("unchecked")
    private static World world(boolean valid, boolean throwAfterCallback) {
        AtomicInteger ignored = new AtomicInteger();
        return countingWorld(valid, ignored, throwAfterCallback);
    }

    @SuppressWarnings("unchecked")
    private static World countingWorld(boolean valid, AtomicInteger drops) {
        return countingWorld(valid, drops, false);
    }

    @SuppressWarnings("unchecked")
    private static World countingWorld(boolean valid, AtomicInteger drops, boolean throwAfterCallback) {
        ItemStack[] spawned = new ItemStack[1];
        Item entity = proxy(Item.class, (object, method, args) -> {
            if (method.getName().equals("getItemStack")) return spawned[0];
            if (method.getName().equals("isValid")) {
                return valid;
            }
            throw new AssertionError(method.getName());
        });
        return proxy(World.class, (object, method, args) -> {
            if (method.getName().equals("getName") || method.getName().equals("toString")) {
                return "world";
            }
            if (!method.getName().equals("dropItemNaturally")) {
                throw new AssertionError(method.getName());
            }
            drops.incrementAndGet();
            spawned[0] = (ItemStack) args[1];
            ((Consumer<Item>) args[2]).accept(entity);
            if (throwAfterCallback) {
                throw new IllegalStateException("spawn failed after insertion");
            }
            return entity;
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    /** Skips the Bukkit item registry, which a unit test does not have. */
    static final class StubStack extends ItemStack {
        private int amount;

        StubStack() {
            this(1);
        }

        StubStack(int amount) {
            this.amount = amount;
        }

        @Override public boolean isEmpty() { return false; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public Material getType() { return Material.STONE; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack; }
        @Override public ItemStack clone() { return new StubStack(amount); }
    }
}
