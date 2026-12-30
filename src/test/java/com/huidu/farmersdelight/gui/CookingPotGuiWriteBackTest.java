package com.huidu.farmersdelight.gui;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Inventory interaction uses the event distribution, permissions and slot mapping. */
class CookingPotGuiWriteBackTest {

    private static boolean places(InventoryAction action, ClickType click, boolean clickedTop, boolean cursorHasItem) {
        return CookingPotGui.isDoubleClickPlacement(action, click, clickedTop, cursorHasItem);
    }

    @Test
    void doubleClickPlacementWithAnItemOnTheCursorIsHandledSynchronously() {
        assertTrue(places(InventoryAction.NOTHING, ClickType.DOUBLE_CLICK, true, true),
                "double-click placement must use the synchronous top-slot transaction");
    }

    @Test
    void doubleClickPlacementWithAnEmptyCursorIsNotPlaced() {
        assertFalse(places(InventoryAction.NOTHING, ClickType.DOUBLE_CLICK, true, false),
                "an empty cursor leaves the slot to the cook tick; writing it back would restore a consumed ingredient");
    }

    @Test
    void otherActionsAreNotPlaced() {
        assertFalse(places(InventoryAction.PICKUP_ALL, ClickType.DOUBLE_CLICK, true, true));
        assertFalse(places(InventoryAction.NOTHING, ClickType.LEFT, true, true));
        assertFalse(places(InventoryAction.NOTHING, ClickType.RIGHT, true, true));
    }

    @Test
    void aClickOutsideTheTopInventoryIsNotPlaced() {
        assertFalse(places(InventoryAction.NOTHING, ClickType.DOUBLE_CLICK, false, true),
                "only a slot in this GUI's top inventory can be written back");
    }

    @Test
    void cancelledClickAndDragNeverDispatchToThePot() throws Exception {
        Inventory top = proxy(Inventory.class, (obj, method, args) -> {
            throw new AssertionError("cancelled event reached the inventory: " + method.getName());
        });
        InventoryView view = view(top, null, 27);
        var dispatcher = new CookingPotGui.EventDispatcher();
        var click = new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, 1,
                ClickType.LEFT, InventoryAction.PLACE_ALL);
        var drag = new InventoryDragEvent(view, null, stack(4), false, Map.of(1, stack(4)));
        click.setCancelled(true);
        drag.setCancelled(true);
        var clickHandler = dispatcher.getClass().getMethod("onClick", InventoryClickEvent.class)
                .getAnnotation(EventHandler.class);
        var dragHandler = dispatcher.getClass().getMethod("onDrag", InventoryDragEvent.class)
                .getAnnotation(EventHandler.class);
        new RegisteredListener(dispatcher, (listener, event) -> dispatcher.onClick((InventoryClickEvent) event),
                clickHandler.priority(), null, clickHandler.ignoreCancelled()).callEvent(click);
        new RegisteredListener(dispatcher, (listener, event) -> dispatcher.onDrag((InventoryDragEvent) event),
                dragHandler.priority(), null, dragHandler.ignoreCancelled()).callEvent(drag);
        assertTrue(click.isCancelled());
        assertTrue(drag.isCancelled());
    }

    @Test
    void rightDragKeepsItsOneItemShareAfterSlotChanges() {
        ItemStack cursor = stack(8);
        Inventory top = inventory(Map.of(1, stack(12), 2, stack(12)));
        var drag = new InventoryDragEvent(view(top, null, 27), stack(6), cursor, true,
                Map.of(1, stack(13), 2, stack(13), 25, stack(1)));
        var shares = CookingPotGui.dragShares(drag, drag.getOldCursor(), Set.of(1, 2));
        assertEquals(Map.of(1, 1, 2, 1), shares);
        assertEquals(1, CookingPotGui.dragPlacement(shares.get(1), 0, 64, 8));
        assertEquals(1, CookingPotGui.dragPlacement(shares.get(1), 11, 64, 8));
        assertEquals(0, CookingPotGui.dragPlacement(shares.get(2), 64, 64, 7));
    }

    @Test
    void evenlyDistributedDragKeepsEachDeltaAndRespectsLiveRoomAndCursorBudget() {
        ItemStack cursor = stack(8);
        Inventory top = inventory(Map.of(1, stack(12), 2, stack(61), 3, new Stack(Material.BOWL, 2)));
        var drag = new InventoryDragEvent(view(top, null, 27), stack(1), cursor, false,
                Map.of(1, stack(16), 2, stack(64), 3, stack(4), 27, stack(4)));
        var shares = CookingPotGui.dragShares(drag, drag.getOldCursor(), Set.of(1, 2, 3));
        assertEquals(Map.of(1, 4, 2, 3), shares);
        assertEquals(4, CookingPotGui.dragPlacement(shares.get(1), 0, 64, 8));
        assertEquals(1, CookingPotGui.dragPlacement(shares.get(2), 63, 64, 4));
        assertEquals(2, CookingPotGui.dragPlacement(shares.get(2), 0, 64, 2));
        assertEquals(0, CookingPotGui.dragPlacement(shares.get(2), 0, 64, 0));
    }

    @Test
    void doubleClickUsesTheBottomInventorySlotFromTheView() {
        var top = inventory(Map.of());
        var bottom = inventory(Map.of());
        for (int topSize : new int[]{27, 54}) {
            var view = view(top, bottom, topSize);
            assertEquals(9, CookingPotGui.clickedPlayerSlot(collect(view, topSize)));
            assertEquals(0, CookingPotGui.clickedPlayerSlot(collect(view, topSize + 27)));
            assertEquals(-1, CookingPotGui.clickedPlayerSlot(collect(view, 0)));
            assertEquals(-1, CookingPotGui.clickedPlayerSlot(collect(view, InventoryView.OUTSIDE)));
        }
    }

    private static InventoryClickEvent collect(InventoryView view, int rawSlot) {
        return new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, rawSlot,
                ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR);
    }

    private static Inventory inventory(Map<Integer, ItemStack> items) {
        return proxy(Inventory.class, (obj, method, args) -> switch (method.getName()) {
            case "getItem" -> items.get((Integer) args[0]);
            default -> throw new AssertionError(method.getName());
        });
    }

    private static InventoryView view(Inventory top, Inventory bottom, int topSize) {
        return proxy(InventoryView.class, (obj, method, args) -> switch (method.getName()) {
            case "getTopInventory" -> top;
            case "getBottomInventory" -> bottom;
            case "getInventory" -> {
                int raw = (Integer) args[0];
                yield raw < 0 ? null : raw < topSize ? top : bottom;
            }
            case "convertSlot" -> {
                int raw = (Integer) args[0];
                int index = raw - topSize;
                yield raw < topSize ? raw : index < 27 ? index + 9 : index - 27;
            }
            default -> throw new AssertionError(method.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Stack stack(int amount) {
        return new Stack(Material.CARROT, amount);
    }

    private static final class Stack extends ItemStack {
        private final Material material;
        private final int amount;

        Stack(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }

        @Override public Material getType() { return material; }
        @Override public int getAmount() { return amount; }
        @Override public boolean isEmpty() { return amount == 0; }
        @Override public boolean isSimilar(ItemStack other) { return other != null && material == other.getType(); }
        @Override public Stack clone() { return new Stack(material, amount); }
    }
}
