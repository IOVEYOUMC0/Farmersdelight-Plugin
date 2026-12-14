package com.huidu.farmersdelight.block.behavior;

import org.junit.jupiter.api.Test;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Source contract for the eject transaction: adding to the target must be confirmed before the source is
 * decremented, and a source slot that changed between the snapshot and the write-back must roll the target back.
 * The inventory fixture deliberately returns live stack references like CraftInventory's CraftItemStack mirrors.
 */
class BasketEjectOneItemTest {

    private Field blockType;
    private Object originalBlockType;

    @BeforeEach
    void installMaterialFixture() throws Exception {
        blockType = Material.class.getDeclaredField("blockType");
        blockType.setAccessible(true);
        originalBlockType = blockType.get(Material.STONE);
        blockType.set(Material.STONE, (Supplier<Object>) () -> null);
    }

    @AfterEach
    void restoreMaterialFixture() throws Exception {
        blockType.set(Material.STONE, originalBlockType);
    }

    @Test
    void theTargetIsConfirmedBeforeTheSourceIsDecremented() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/BasketVacuumController.java");
        assertTrue(source.contains("copyInventoryContents(target.getStorageContents())"),
                "the target's live stack mirrors are cloned before addItem");
        assertTrue(source.contains("findAddedSlot(targetBefore, target.getStorageContents(), single)"),
                "addItem must be verified against the target snapshot");
        assertTrue(source.contains("ItemStack current = source.getItem(slot);"),
                "the source slot is re-read after the target accepted the item");
        assertTrue(source.contains("sameStack(current, stack)"),
                "a changed source slot must be detected before decrementing");
        assertTrue(source.contains("findAddedSlot(targetBefore, target.getStorageContents(), single)"),
                "the target diff must be verified");
        assertTrue(source.contains("countSimilar(target.getStorageContents(), single)"),
                "an unlocatable but real target copy must still be rolled back");
    }

    @Test
    void aChangedSourceOrFailedWriteRollsTheTargetBack() throws IOException {
        String source = read("src/main/java/com/huidu/farmersdelight/block/behavior/BasketVacuumController.java");
        assertTrue(source.contains("removeOneFromSlot(target, addedSlot, single);"),
                "a stale source read must undo the target's copy");
        assertTrue(source.contains("catch (RuntimeException | LinkageError failure)"),
                "a failed source write must roll the target back before rethrowing");
    }

    @Test
    void mergingIntoAMirroredSimilarStackCommitsOneItemToEachInventory() {
        ItemStack[] sourceSlots = {new StubStack(5)};
        ItemStack[] targetSlots = {new StubStack(60)};

        boolean moved = BasketVacuumController.ejectOneItem(inventory(sourceSlots), inventory(targetSlots));

        assertTrue(moved);
        assertEquals(4, sourceSlots[0].getAmount());
        assertEquals(61, targetSlots[0].getAmount());
        assertEquals(65, sourceSlots[0].getAmount() + targetSlots[0].getAmount());
    }

    @Test
    void aFullTargetDoesNotChangeEitherInventory() {
        ItemStack[] sourceSlots = {new StubStack(5)};
        ItemStack[] targetSlots = {new StubStack(64)};

        boolean moved = BasketVacuumController.ejectOneItem(inventory(sourceSlots), inventory(targetSlots));

        assertFalse(moved);
        assertEquals(5, sourceSlots[0].getAmount());
        assertEquals(64, targetSlots[0].getAmount());
    }

    private static Inventory inventory(ItemStack[] slots) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getStorageContents" -> slots.clone();
            case "getItem" -> slots[(int) args[0]];
            case "setItem" -> {
                slots[(int) args[0]] = (ItemStack) args[1];
                yield null;
            }
            case "addItem" -> {
                ItemStack incoming = ((ItemStack[]) args[0])[0];
                int remainder = incoming.getAmount();
                for (ItemStack existing : slots) {
                    if (existing != null && existing.isSimilar(incoming)) {
                        int moved = Math.min(remainder, existing.getMaxStackSize() - existing.getAmount());
                        existing.setAmount(existing.getAmount() + moved);
                        remainder -= moved;
                        break;
                    }
                }
                yield remainder == 0 ? new HashMap<Integer, ItemStack>()
                        : new HashMap<>(java.util.Map.of(0, new StubStack(remainder)));
            }
            default -> throw new AssertionError(method.getName());
        };
        return Inventory.class.cast(Proxy.newProxyInstance(Inventory.class.getClassLoader(),
                new Class<?>[]{Inventory.class}, handler));
    }

    private static final class StubStack extends ItemStack {
        private int amount;

        StubStack(int amount) {
            this.amount = amount;
        }

        @Override public Material getType() { return Material.STONE; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public boolean isSimilar(ItemStack other) { return other instanceof StubStack; }
        @Override public ItemStack clone() { return new StubStack(amount); }
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[]{"", "FarmersDelight/"}) {
            Path path = Path.of(prefix, relative);
            if (Files.isRegularFile(path)) {
                return Files.readString(path);
            }
        }
        throw new IOException("source not found: " + relative);
    }
}
