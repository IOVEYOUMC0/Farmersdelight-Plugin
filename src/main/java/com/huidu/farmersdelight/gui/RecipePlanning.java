package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.food.FoodInformationService;
import com.huidu.farmersdelight.i18n.I18n;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Entry points shared by the recipe book, commands and PlaceholderAPI. */
public final class RecipePlanning implements Listener {
    private final FarmersDelightPlugin plugin;
    private final RecipeTracking tracking;
    private final Map<UUID, PlanMenu> screens = new ConcurrentHashMap<>();
    private final Set<UUID> pendingLocks = ConcurrentHashMap.newKeySet();
    private volatile PlanningSettings settings = PlanningSettings.OFF;
    private boolean listening;

    public RecipePlanning(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
        tracking = new RecipeTracking(plugin, this);
    }

    public void reload() {
        PlanningSettings previous = settings;
        settings = PlanningSettings.read(plugin.getConfig());
        if ((previous.planning() || previous.tracking()) != (settings.planning() || settings.tracking())) {
            plugin.getRecipeDiscoveryManager().invalidateIndex();
        }
        tracking.reload(previous, settings);
        for (var entry : screens.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            PlanMenu old = entry.getValue();
            if (player == null) screens.remove(entry.getKey(), old);
            else plugin.scheduler().runForEntity(player, () -> {
                if (old.current(player) && old.settings != settings) player.closeInventory();
            }, old::retire);
        }
        updateGuard();
    }

    // A disabled module still protects any outstanding inventory until the owning region closes it.
    private synchronized void updateGuard() {
        boolean protect = settings.tracking() || settings.planning() || !screens.isEmpty();
        if (protect == listening) return;
        if (protect) Bukkit.getPluginManager().registerEvents(this, plugin);
        else HandlerList.unregisterAll(this);
        listening = protect;
    }

    /** Called on this player's owner before runtime disable closes entity dispatch. */
    public void closeForDisable(Player player) {
        tracking.closeForDisable(player);
        PlanMenu menu = screens.get(player.getUniqueId());
        if (menu != null && menu.current(player)) player.closeInventory();
    }

    public void shutdown() {
        boolean enabled = settings.tracking() || settings.planning();
        settings = PlanningSettings.OFF;
        if (enabled && plugin.getRecipeDiscoveryManager() != null) plugin.getRecipeDiscoveryManager().invalidateIndex();
        tracking.shutdown();
        screens.forEach((id, menu) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && plugin.schedulerOrNull() != null) {
                plugin.scheduler().cleanupForEntity(player, () -> {
                    if (menu.current(player)) player.closeInventory();
                });
            }
        });
        screens.clear();
        pendingLocks.clear();
        updateGuard();
    }

    public boolean trackingEnabled() { return settings.tracking(); }
    public boolean plannerEnabled() { return settings.planning(); }
    public int maxAmount() { return settings.maxAmount(); }
    PlanningSettings settings() { return settings; }
    FoodInformationService foodInformation() { return plugin.foodInformation(); }

    boolean canTrack(Player player) {
        return trackingEnabled() && player.hasPermission("farmersdelight.command.track") && RecipeAccess.permitted(player);
    }

    boolean viewingTrack(Player player, PlanningGoal goal) {
        return canTrack(player) && goal == tracking.goal(player.getUniqueId());
    }

    boolean canPlan(Player player) {
        return plannerEnabled() && player.hasPermission("farmersdelight.command.recipe.plan") && RecipeAccess.permitted(player);
    }

    public void command(Player player, String[] args) {
        if (!canTrack(player)) {
            player.sendMessage(I18n.getComponent("general.no_permission", player));
            return;
        }
        if (args.length == 1 && "clear".equalsIgnoreCase(args[0])) {
            tracking.clear(player);
        } else if (args.length == 0 || args.length == 1 && "show".equalsIgnoreCase(args[0])) {
            PlanningGoal goal = tracking.goal(player.getUniqueId());
            if (goal == null) player.sendMessage(I18n.getComponent("planning.no_goal", player));
            else openMenu(player, goal, false, true, 0);
        } else if (args.length == 2 && "amount".equalsIgnoreCase(args[0])) {
            int amount;
            try { amount = Integer.parseInt(args[1]); }
            catch (NumberFormatException badAmount) { amount = -1; }
            PlanningGoal goal = tracking.goal(player.getUniqueId());
            if (goal == null) player.sendMessage(I18n.getComponent("planning.no_goal", player));
            else if (validAmount(player, amount)) tracking.start(player, goal.amount(amount), true);
        } else if (args.length == 2) {
            track(player, RecipeAccess.target(args[0], args[1]));
        } else player.sendMessage(I18n.getComponent("planning.usage", player));
    }

    private boolean validAmount(Player player, int amount) {
        if (amount > 0 && amount <= settings.maxAmount()) return true;
        player.sendMessage(I18n.getComponent("planning.amount_limit", player,
                Map.of("max", Integer.toString(settings.maxAmount()))));
        return false;
    }

    public void track(Player player, JumpTarget target) {
        if (!canTrack(player) || !RecipeAccess.canView(player, target) || !RecipeAccess.supportsType("track", target.typeId())) {
            player.sendMessage(I18n.getComponent("links.unavailable", player));
            return;
        }
        tracking.start(player, new PlanningGoal(target, 1), true);
        if (settings.display() == PlanningSettings.Display.GUI_ONLY) {
            PlanningGoal selected = tracking.goal(player.getUniqueId());
            if (selected != null && selected.target().equals(target)) openMenu(player, selected, false, true, 0);
        }
    }

    public void plan(Player player, JumpTarget target, int amount) {
        if (validAmount(player, amount)) openMenu(player, new PlanningGoal(target, amount), true, true, 0);
    }

    public String placeholder(UUID player, String key) {
        return trackingEnabled() && player != null ? tracking.placeholder(player, key) : "";
    }

    long revision() {
        var discovery = plugin.getRecipeDiscoveryManager();
        return discovery == null ? -1 : discovery.revision();
    }

    static boolean online(Player player) {
        return player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    void openMenu(Player player, PlanningGoal goal, boolean planner, boolean subtract, int page) {
        if (!(planner ? canPlan(player) : canTrack(player)) || (goal.custom() && !canPlan(player))
                || !RecipeAccess.canView(player, goal.target()) || !RecipeAccess.supportsType("plan", goal.target().typeId())) {
            player.sendMessage(I18n.getComponent("links.unavailable", player));
            return;
        }
        var menu = new PlanMenu(this, player, goal, planner, subtract, settings, revision());
        menu.open(player);
        if (!menu.current(player)) return;
        screens.put(player.getUniqueId(), menu);
        PlanCapture.Snapshot captured;
        try (var ignored = PerformanceProbe.begin(PerformanceProbe.Operation.RECIPE_PLAN)) {
            captured = new PlanCapture(plugin, player, settings, goal, true, planner || goal.custom(), subtract).build();
        } catch (ArithmeticException budget) {
            menu.failed(player, true);
            return;
        } catch (RuntimeException | LinkageError unavailable) {
            menu.failed(player, false);
            return;
        }
        if (captured == null) {
            menu.failed(player, false);
            return;
        }
        UUID viewer = player.getUniqueId();
        calculate(player, captured.input(), true, result -> {
            if (screens.get(viewer) != menu || !menu.current(player)) return;
            if (!menu.valid(player) || !captured.permitted(player)) {
                player.closeInventory();
                player.sendMessage(I18n.getComponent("links.unavailable", player));
            } else if (result == null) menu.failed(player, true);
            else menu.draw(player, captured, result, page);
        }, menu::retire);
    }

    /** The worker receives just the immutable arithmetic input. The completion is owner-dispatched. */
    void calculate(Player player, PlanCalculator.Input input, boolean async, Consumer<PlanCalculator.Result> callback,
                   Runnable retired) {
        var scheduler = plugin.scheduler();
        if (!async) {
            callback.accept(solve(input));
            return;
        }
        if (!scheduler.tryRunAsync(() -> {
            PlanCalculator.Result result = solve(input);
            if (settings == PlanningSettings.OFF) {
                retired.run();
                return;
            }
            scheduler.runForEntity(player, () -> {
                if (online(player)) callback.accept(result);
                else retired.run();
            }, retired);
        })) callback.accept(null);
    }

    private static PlanCalculator.Result solve(PlanCalculator.Input input) {
        try {
            return PlanCalculator.calculate(input);
        } catch (ArithmeticException | IllegalArgumentException tooLarge) {
            return null;
        }
    }

    void changeTracking(Player player, PlanningGoal goal, boolean cancel) {
        if (cancel) {
            if (viewingTrack(player, goal)) tracking.clear(player);
        } else if (canTrack(player)) tracking.start(player, goal, true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLocale(PlayerLocaleChangeEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        if (!screens.containsKey(id) && tracking.goal(id) == null) return;
        plugin.scheduler().runLaterForEntity(player, () -> refreshViewer(player, true), 1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDiscovery(FarmersDelightRecipeDiscoveryEvent event) {
        if (event.getAction() != FarmersDelightRecipeDiscoveryEvent.Action.LOCK) return;
        UUID id = event.getPlayerId();
        // A lock-all command may revoke thousands of routes for a single viewer.
        if (id == null || (!screens.containsKey(id) && tracking.goal(id) == null) || !pendingLocks.add(id)) return;
        plugin.scheduler().runLater(() -> {
            if (!pendingLocks.remove(id)) return;
            Player player = Bukkit.getPlayer(id);
            if (player != null) plugin.scheduler().runForEntity(player, () -> refreshViewer(player, false));
        }, 1);
    }

    private void refreshViewer(Player player, boolean redraw) {
        if (!online(player)) return;
        tracking.refreshSoon(player);
        PlanMenu menu = screens.get(player.getUniqueId());
        if (menu == null || !menu.current(player)) return;
        if (!menu.valid(player)) player.closeInventory();
        else if (redraw) menu.refresh(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(PerformanceProbe.holder(event.getInventory()) instanceof PlanMenu menu)) return;
        boolean denied = event.isCancelled();
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (denied || !(event.getWhoClicked() instanceof Player player)
                || slot < 0 || slot >= menu.getInventory().getSize()) return;
        var click = event.getClick();
        plugin.scheduler().runLaterForEntity(player, () -> {
            if (!online(player) || !menu.current(player)) return;
            if (!menu.valid(player)) {
                player.closeInventory();
                player.sendMessage(I18n.getComponent("links.unavailable", player));
            } else menu.click(player, slot, click);
        }, 1);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) instanceof PlanMenu) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        screens.remove(id);
        pendingLocks.remove(id);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) instanceof PlanMenu menu) {
            screens.remove(event.getPlayer().getUniqueId(), menu);
            if (!trackingEnabled() && !plannerEnabled()) updateGuard();
        }
    }
}
