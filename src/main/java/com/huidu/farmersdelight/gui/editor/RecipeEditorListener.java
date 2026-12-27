package com.huidu.farmersdelight.gui.editor;

import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.gui.GuiListenerRegistrar;
import com.huidu.farmersdelight.gui.GuiTickManager;
import com.huidu.farmersdelight.i18n.I18n;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class RecipeEditorListener implements Listener {

    private static volatile FarmersDelightPlugin registeredPlugin;
    private static final Map<UUID, ChatPrompt> CHAT_PROMPTS = new ConcurrentHashMap<>();

    record ChatPrompt(RecipeModules searchOwner, Consumer<String> input) {
        boolean active() {
            return searchOwner == null || (searchOwner.search() && searchOwner == RecipeModules.current());
        }
    }

    private RecipeEditorListener() {
    }

    public static void ensureRegistered(FarmersDelightPlugin plugin) {
        GuiListenerRegistrar.ensureRegistered(RecipeEditorListener.class, RecipeEditorListener::new, plugin);
        if (plugin != null) {
            registeredPlugin = plugin;
        }
    }

    public static void reset() {
        GuiListenerRegistrar.reset(RecipeEditorListener.class);
        registeredPlugin = null;
        CHAT_PROMPTS.clear();
        EditorDrafts.clear();
    }

    /** Queue a one-shot chat input for the player; the next chat message cancels itself and runs on main. */
    public static void promptChat(Player player, Consumer<String> onInput) {
        promptChat(player, "gui.editor.tag.manual_prompt", onInput);
    }

    /** Same one-shot flow as promptChat(Player, Consumer), with the prompt line chosen by the caller. */
    public static void promptChat(Player player, String messageKey, Consumer<String> onInput) {
        prompt(player, messageKey, new ChatPrompt(null, onInput));
    }

    public static void promptSearch(Player player, Consumer<String> onInput) {
        prompt(player, "gui.recipe.search_prompt", new ChatPrompt(RecipeModules.current(), onInput));
    }

    private static void prompt(Player player, String messageKey, ChatPrompt prompt) {
        if (!prompt.active()) return;
        CHAT_PROMPTS.put(player.getUniqueId(), prompt);
        player.closeInventory();
        player.sendMessage(I18n.getComponent(messageKey, player));
    }

    public static void cancelPrompt(UUID playerId) {
        CHAT_PROMPTS.remove(playerId);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (PerformanceProbe.holder(event.getView().getTopInventory()) instanceof EditorGui gui) {
            gui.handleClick(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (PerformanceProbe.holder(event.getView().getTopInventory()) instanceof EditorGui gui) {
            gui.handleDrag(event);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (PerformanceProbe.holder(event.getView().getTopInventory()) instanceof EditorGui gui) {
            gui.handleClose(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onChat(AsyncChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        // Read, do not remove: the prompt is consumed on the player's owning thread, and removing it here
        // would let a chat message that never reaches the entity task (player retired mid-flight) silently
        // eat the prompt while the queued task still has no idea it was taken.
        ChatPrompt prompt = CHAT_PROMPTS.get(id);
        if (prompt == null) {
            return;
        }
        if (!prompt.active()) {
            CHAT_PROMPTS.remove(id, prompt);
            return;
        }
        event.setCancelled(true);
        String message = PlainTextComponentSerializer.plainText().serialize(event.message());
        FarmersDelightPlugin plugin = registeredPlugin;
        if (plugin != null) {
            // Folia has no global main thread; run on the player's region (the prompt reopens their GUI).
            plugin.scheduler().runForEntity(event.getPlayer(), () -> {
                // remove(key, value) so a prompt queued after this one is not thrown away by the older input.
                if (CHAT_PROMPTS.remove(id, prompt) && prompt.active() && event.getPlayer().isOnline()) {
                    prompt.input().accept(message);
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        // Opening anything means the player moved on; a queued chat prompt must not fire into that screen.
        cancelPrompt(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        CHAT_PROMPTS.remove(event.getPlayer().getUniqueId());
        EditorDrafts.clear(event.getPlayer().getUniqueId());
        // If the server delivers no close event before the quit save, the editor callback would keep this
        // GUI/inventory reachable and retry every GUI tick. Removal is idempotent with the normal close path.
        FarmersDelightPlugin plugin = registeredPlugin;
        if (plugin != null) {
            GuiTickManager.getInstance(plugin).unregisterPlayer(event.getPlayer());
        }
        // The editors carry their fabricated template on the real cursor, so quitting (or being kicked) with one
        // open would leave that copy where vanilla hands a carried stack back: a second, real item. The close
        // event covers the normal path; this covers leaving the server while the screen is still open.
        discardTemplateCursor(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        // A death drops the inventory, carried stack included: a template must not become loot.
        discardTemplateCursor(event.getEntity());
    }

    /** True while one of the recipe editor screens owns the player's open inventory. */
    private static boolean isEditing(Player player) {
        if (player == null) {
            return false;
        }
        InventoryHolder holder = PerformanceProbe.holder(player.getOpenInventory().getTopInventory());
        return holder instanceof RecipeEditorView || holder instanceof CookingPotEditorGui
                || holder instanceof CuttingBoardEditorGui || holder instanceof ChoiceBuilderGui
                || holder instanceof TagPickerGui;
    }

    /** Drops a leftover template copy from the cursor; while editing, a cursor item is a fabricated copy. */
    private static void discardTemplateCursor(Player player) {
        if (isEditing(player)) {
            player.setItemOnCursor(null);
        }
    }

    // The addon recipe editor view used to be handled by the core's recipe-book listener; it moved here with
    // the view itself, so that listener no longer knows about either type.

    @EventHandler(priority = EventPriority.HIGH)
    public void onEditorViewClick(InventoryClickEvent event) {
        if (!(PerformanceProbe.holder(event.getInventory()) instanceof RecipeEditorView editor)
                || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        event.setCancelled(true);
        if (editor.isSaving()) return;
        int raw = event.getRawSlot();
        if (event.getClickedInventory() != event.getInventory()) {
            // Clicking the player's own inventory: copy item to cursor, or discard a held template.
            ItemStack cursor = event.getCursor();
            if (cursor != null && !cursor.getType().isAir()) {
                player.setItemOnCursor(null);
            } else {
                ItemStack current = event.getCurrentItem();
                if (current != null && !current.getType().isAir()) {
                    ItemStack copy = current.clone();
                    copy.setAmount(1);
                    player.setItemOnCursor(copy);
                }
            }
            return;
        }
        if (editor.isEditableSlot(raw)) {
            editor.markDirty();
            ItemStack cursor = event.getCursor();
            if (cursor == null || cursor.getType().isAir()) {
                event.getInventory().setItem(raw, null);
            } else {
                ItemStack template = cursor.clone();
                template.setAmount(1);
                event.getInventory().setItem(raw, template);
            }
        } else {
            editor.handleButton(player, raw, event.isRightClick());
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEditorViewDrag(InventoryDragEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) instanceof RecipeEditorView) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEditorViewDrop(PlayerDropItemEvent event) {
        // Every editor screen keeps a fabricated template copy on the cursor: pressing Q drops that copy
        // without going through InventoryClickEvent, so without this guard the template becomes a real item.
        if (isEditing(event.getPlayer())) {
            event.setCancelled(true);
            event.getPlayer().setItemOnCursor(null);
        }
    }

    @EventHandler
    public void onEditorViewClose(InventoryCloseEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) instanceof RecipeEditorView editor
                && event.getPlayer() instanceof Player player) {
            editor.handleClose(player);
            // Discard any template copy left on the cursor (it was never a real item).
            player.setItemOnCursor(null);
        }
    }
}
