package com.huidu.farmersdelight.listener;

import com.huidu.farmersdelight.storage.PackedCookingPotItem;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;

public final class PackedPotServingListener implements Listener {

    @EventHandler(priority = EventPriority.HIGHEST)
    public void prepare(PrepareItemCraftEvent event) {
        CraftingInventory inventory = event.getInventory();
        if (event.getRecipe() != null || !empty(inventory.getResult())) return;
        Match match = match(inventory.getMatrix());
        if (match != null) inventory.setResult(match.serving().result());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void take(InventoryClickEvent event) {
        if (event.getRawSlot() != 0 || !(event.getClickedInventory() instanceof CraftingInventory inventory)
                || !(event.getWhoClicked() instanceof Player player) || inventory.getRecipe() != null) return;

        ItemStack[] matrix = inventory.getMatrix();
        Match match = match(matrix);
        if (match == null || !match.serving().result().equals(event.getCurrentItem())) return;

        // The result is a preview. Vanilla has no recipe remainder for this dynamic craft.
        event.setCancelled(true);
        ClickType click = event.getClick();
        boolean shift = click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT;
        if (!shift && click != ClickType.LEFT && click != ClickType.RIGHT) return;

        var playerInventory = player.getInventory();
        ItemStack container = matrix[match.containerSlot()];
        ItemStack result = match.serving().result();
        ItemStack remainder = ItemUtils.craftingRemainderOf(container);
        ItemStack cursor = event.getCursor();
        if (!shift && !empty(cursor) && (!cursor.isSimilar(result) || cursor.getAmount() >= result.getMaxStackSize())) {
            return;
        }

        ItemStack[] storage = shift || (!empty(remainder) && container.getAmount() > 1)
                ? playerInventory.getStorageContents() : null;
        int count = shift ? Math.min(match.serving().count(), container.getAmount()) : 1;
        int storageLimit = playerInventory.getMaxStackSize();
        if (!empty(remainder)) {
            // A remaining ingredient needs a destination of its own when containers remain in the grid.
            count = 1;
            if (container.getAmount() > 1 && insert(storage, remainder, remainder.getAmount(), storageLimit) != remainder.getAmount()) {
                return;
            }
        }
        if (shift) count = insert(storage, result, count, storageLimit);
        if (count == 0) return;

        ItemStack pot = match.serving().remainingPot(count);
        if (empty(pot)) return;
        matrix[match.potSlot()] = pot;
        matrix[match.containerSlot()] = container.getAmount() > count
                ? container.asQuantity(container.getAmount() - count) : remainder;

        inventory.setResult(null);
        inventory.setMatrix(matrix);
        if (storage != null) playerInventory.setStorageContents(storage);
        if (!shift) event.getView().setCursor(result.asQuantity(empty(cursor) ? 1 : cursor.getAmount() + 1));
        if (inventory.getRecipe() == null && empty(inventory.getResult())) {
            Match next = match(matrix);
            if (next != null) inventory.setResult(next.serving().result());
        }
    }

    private static Match match(ItemStack[] matrix) {
        int[] pair = ingredientSlots(matrix);
        if (pair == null) return null;
        var serving = PackedCookingPotItem.serving(matrix[pair[0]], matrix[pair[1]]);
        if (serving != null) return new Match(pair[0], pair[1], serving);
        serving = PackedCookingPotItem.serving(matrix[pair[1]], matrix[pair[0]]);
        return serving == null ? null : new Match(pair[1], pair[0], serving);
    }

    static int[] ingredientSlots(ItemStack[] matrix) {
        if (matrix.length != 4 && matrix.length != 9) return null;
        int first = -1;
        int second = -1;
        for (int slot = 0; slot < matrix.length; slot++) {
            if (empty(matrix[slot])) continue;
            if (first < 0) first = slot;
            else if (second < 0) second = slot;
            else return null;
        }
        return second < 0 ? null : new int[]{first, second};
    }

    /** Plans insertion in a storage snapshot without changing any of its original stacks. */
    static int insert(ItemStack[] storage, ItemStack item, int count, int inventoryLimit) {
        int limit = Math.min(item.getMaxStackSize(), inventoryLimit);
        int left = count;
        for (int slot = 0; slot < storage.length && left > 0; slot++) {
            ItemStack existing = storage[slot];
            if (empty(existing) || !existing.isSimilar(item)) continue;
            int amount = Math.min(left, limit - existing.getAmount());
            if (amount <= 0) continue;
            storage[slot] = existing.asQuantity(existing.getAmount() + amount);
            left -= amount;
        }
        for (int slot = 0; slot < storage.length && left > 0; slot++) {
            if (!empty(storage[slot])) continue;
            int amount = Math.min(left, limit);
            storage[slot] = item.asQuantity(amount);
            left -= amount;
        }
        return count - left;
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.isEmpty();
    }

    private record Match(int potSlot, int containerSlot, PackedCookingPotItem.Serving serving) {
    }
}
