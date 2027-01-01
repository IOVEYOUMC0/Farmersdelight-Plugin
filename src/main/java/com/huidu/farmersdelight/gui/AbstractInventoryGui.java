package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

import javax.annotation.Nonnull;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public abstract class AbstractInventoryGui implements InventoryHolder {

    // Closing another player's inventory is an entity write: on Folia it must happen on that player's
    // own region. Batch close loops (reload, block break) run on whatever thread triggered them, so
    // every such loop routes through here instead of calling closeInventory directly.
    protected static void closeViewerInventory(Player player) {
        closeViewerInventory(player, null);
    }

    protected static void closeViewerInventory(Player player, Inventory expected) {
        if (player == null) {
            return;
        }
        try {
            player.getScheduler().run(FarmersDelightPlugin.getInstance(), t -> {
                if (expected == null || player.getOpenInventory().getTopInventory() == expected) player.closeInventory();
            }, null);
        } catch (RuntimeException rejected) {
            // A rejected entity task cannot safely be retried on the calling region.
        }
    }

    protected final FarmersDelightPlugin plugin;
    protected UUID playerId;
    protected Player player;
    protected Inventory inventory;
    protected volatile boolean closed = false;
    protected final Consumer<Void> tickCallback;

    protected AbstractInventoryGui(FarmersDelightPlugin plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
        this.playerId = player != null ? player.getUniqueId() : null;
        this.tickCallback = v -> onTick();
    }

    @Override
    @Nonnull
    public Inventory getInventory() {
        return inventory;
    }

    protected final ItemStack displayItem(GuiConfig.GuiItem item, Map<String, String> placeholders) {
        if (item.displayVariant(true) == item) return item.createItem(placeholders);
        var food = plugin.foodInformation();
        return item.createDisplayItem(food != null && food.usesBedrockIcons(player), placeholders);
    }

    protected void onTick() {
    }

    /** Editors that only render on open override this to avoid a no-op callback every GUI tick. */
    protected boolean needsTick() {
        return true;
    }

    protected final void doOpen(Runnable afterRefresh) {
        ensureListenerRegistered();
        if (afterRefresh != null) afterRefresh.run();

        Inventory requested = inventory;
        InventoryView opened = player.openInventory(requested);
        if (inventory != requested) return;
        if (opened == null || opened.getTopInventory() != requested
                || player.getOpenInventory().getTopInventory() != requested) {
            close();
            return;
        }

        // The previous view's close event can run inline during openInventory.
        AbstractInventoryGui existingGui = findExistingGui(playerId);
        if (existingGui != null && existingGui != this) existingGui.close();
        closed = false;
        putActiveGui(playerId, this);
        if (needsTick()) {
            GuiTickManager.getInstance(plugin).registerCallback(player, tickCallback);
        }
    }

    // ---- Required subclass hooks ----

    protected abstract AbstractInventoryGui findExistingGui(UUID playerId);

    protected abstract void putActiveGui(UUID playerId, AbstractInventoryGui gui);

    protected abstract void removeFromActiveGuis(UUID playerId);

    protected abstract void ensureListenerRegistered();

    // ---- Shared lifecycle ----

    public void close() {
        if (closed) return;
        closed = true;
        if (playerId != null && findExistingGui(playerId) == this) removeFromActiveGuis(playerId);
        GuiTickManager.getInstance(plugin).unregisterCallback(tickCallback);
    }

    public void onClose(InventoryCloseEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) != this) return;
        if (closed) return;
        close();
    }

    public void onDrag(InventoryDragEvent event) {
        if (PerformanceProbe.holder(event.getView().getTopInventory()) != this) return;
        // Cancel all drags into the top inventory by default; subclasses may allow specific drag behavior.
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot >= 0 && rawSlot < event.getView().getTopInventory().getSize()) {
                event.setCancelled(true);
                return;
            }
        }
    }

}
