package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.item.FarmersDelightItems;
import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.gui.RecipeAccess;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.statistics.TasteHistory;
import com.huidu.farmersdelight.util.compat.CraftEnginePackets;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static com.huidu.farmersdelight.food.FoodMenu.text;

/** One shared index across enabled consumers. Menu and history transitions run on the viewer's owner. */
public final class FoodInformationService implements Listener, AutoCloseable {
    static final String INFO = "farmersdelight.command.info";
    static final String COLLECTION = "farmersdelight.command.collection";
    static final String EFFECTS = "farmersdelight.command.effects";
    final FarmersDelightPlugin plugin;
    private final FoodBrowser browser;
    private final Map<UUID, FoodMenu> menus = new ConcurrentHashMap<>();
    private final Map<UUID, CollectionView> last = new ConcurrentHashMap<>();
    private final Map<UUID, CollectionView.Summary> progress = new ConcurrentHashMap<>();
    private final TasteListener tastes = new TasteListener();
    private volatile FoodOptions options = FoodOptions.OFF;
    private volatile FoodIndex index;
    private boolean listening;
    private long generation;
    private PluginTask pending;
    private PluginTask viewerRefresh;
    private FoodIndex.Build building;
    private volatile FoodConsumptions.Cache consumptions = new FoodConsumptions.Cache();

    public FoodInformationService(FarmersDelightPlugin plugin) {
        this.plugin = plugin;
        this.browser = new FoodBrowser(this);
    }

    public boolean informationEnabled() { return options.info(); }
    public boolean collectionEnabled() { return options.collection(); }
    public boolean effectsEnabled() { return options.effects(); }
    FoodOptions options() { return options; }
    FoodIndex index() { return index; }

    public boolean usesPack(Player player) {
        return options.icons().usePack(player);
    }

    public boolean usesBedrockIcons(Player player) {
        return options.icons() != FoodOptions.Icons.VANILLA && CraftEnginePackets.hasBedrockExtension(player);
    }

    public Component localizedPreview(Component text, Player player) {
        return FoodLore.localize(text, I18n.getPlayerLocale(player));
    }

    /** Returns a detached display stack. The caller must already own the viewer's region. */
    public ItemStack preview(Player viewer, ItemStack item, Material fallback) {
        var icons = options.icons();
        if (item == null || item.isEmpty()) return new ItemStack(fallback);
        if (icons.usePack(viewer)) return item.clone();
        FoodIndex snapshot = index;
        if (snapshot != null) {
            String id = FarmersDelightItems.idOf(item);
            var food = id == null ? null : snapshot.data().foods().get(id);
            if (food != null) fallback = FoodLore.fallback(food.category(), item.getType());
        }
        return FoodLore.vanillaPreview(viewer, item, fallback);
    }

    public synchronized void reload() {
        FoodOptions next = FoodOptions.read(plugin.getConfig());
        consumptions = new FoodConsumptions.Cache();
        options = next;
        last.clear();
        progress.clear();
        var tracking = new HashMap<String, FoodProfile>();
        if (next.tasting()) next.overrides().forEach((id, row) -> tracking.put(id, row.profile()));
        FoodRegistry.bind(next.active() ? this::invalidate : null, tracking);
        HandlerList.unregisterAll(tastes);
        if (next.tasting()) Bukkit.getPluginManager().registerEvents(tastes, plugin);
        if (!next.active()) {
            stopBuilding();
            dismiss();
            unlistenIfIdle();
            return;
        }
        if (!listening) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
            listening = true;
        }
        invalidate();
    }

    public synchronized void refreshConsumptions() {
        if (!options.active()) return;
        consumptions = new FoodConsumptions.Cache();
        FoodRegistry.refresh();
    }

    private synchronized void invalidate() {
        if (!options.active()) return;
        cancelViewerRefresh();
        generation++;
        index = null;
        progress.clear();
        building = null;
        if (pending == null) pending = plugin.scheduler().runLater(this::advance, 1L);
    }

    private void advance() {
        long epoch;
        FoodIndex.Build step;
        synchronized (this) {
            pending = null;
            if (!options.active()) return;
            epoch = generation;
            step = building;
        }
        FoodIndex next;
        try (var ignored = PerformanceProbe.begin(PerformanceProbe.Operation.FOOD_INDEX_BUILD)) {
            if (step == null) step = new FoodIndex.Build(options, plugin.getFoodEatListener(), consumptions, plugin.scheduler());
            next = step.advance() ? step.finish() : null;
        } catch (RuntimeException | LinkageError failure) {
            I18n.logWarning("food.invalid", "path", failure.getClass().getSimpleName());
            return;
        }
        synchronized (this) {
            if (epoch != generation) return;
            if (next == null) {
                building = step;
                pending = plugin.scheduler().runLater(this::advance, 1L);
                return;
            }
            building = null;
            if (!FoodRegistry.publish(step.revision(), next.data())) return;
            index = next;
        }
        // Paper's entity dispatch can run inline. Spread warm history summaries and open GUI
        // redraws across ticks too, giving active viewers priority over background progress.
        var viewers = new LinkedHashSet<>(menus.keySet());
        if (options.tasting()) for (Player player : Bukkit.getOnlinePlayers()) viewers.add(player.getUniqueId());
        refreshViewers(next, new ArrayDeque<>(viewers));
    }

    private void refreshViewers(FoodIndex snapshot, ArrayDeque<UUID> viewers) {
        if (snapshot != index) return;
        boolean more = visitBatch(viewers, id -> {
            if (snapshot != index) return;
            var menu = menus.get(id);
            if (menu != null && menu.index != snapshot) refresh(id, menu);
            if (!options.tasting()) return;
            Player player = Bukkit.getPlayer(id);
            if (player != null) plugin.scheduler().runForEntity(player, () -> prepare(player, snapshot));
        });
        synchronized (this) {
            if (snapshot != index) return;
            viewerRefresh = more ? plugin.scheduler().runLater(() -> refreshViewers(snapshot, viewers), 1L) : null;
        }
    }

    static boolean visitBatch(ArrayDeque<UUID> viewers, Consumer<UUID> visit) {
        for (int i = 0; i < 8 && !viewers.isEmpty(); i++) visit.accept(viewers.removeFirst());
        return !viewers.isEmpty();
    }

    private void cancelViewerRefresh() {
        if (viewerRefresh != null) viewerRefresh.cancel();
        viewerRefresh = null;
    }

    private void stopBuilding() {
        generation++;
        cancelViewerRefresh();
        consumptions = new FoodConsumptions.Cache();
        if (pending != null) pending.cancel();
        pending = null;
        building = null;
        index = null;
    }

    /** Called on this player's owner before runtime disable closes entity dispatch. */
    public void closeForDisable(Player player) {
        FoodMenu menu = menus.get(player.getUniqueId());
        if (menu != null && current(player, menu)) player.closeInventory();
    }

    @Override public synchronized void close() {
        options = FoodOptions.OFF;
        stopBuilding();
        FoodRegistry.clear();
        last.clear();
        progress.clear();
        menus.forEach((id, menu) -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null && plugin.schedulerOrNull() != null) {
                plugin.scheduler().cleanupForEntity(player, () -> {
                    if (PerformanceProbe.holder(player.getOpenInventory().getTopInventory()) == menu) player.closeInventory();
                });
            }
        });
        menus.clear();
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(tastes);
        listening = false;
    }

    private void dismiss() {
        menus.forEach((id, menu) -> {
            Player player = Bukkit.getPlayer(id);
            if (player == null) menus.remove(id, menu);
            else plugin.scheduler().runForEntity(player, () -> {
                if (current(player, menu)) player.closeInventory();
                else menus.remove(id, menu);
                unlistenIfIdle();
            }, () -> {
                menus.remove(id, menu);
                unlistenIfIdle();
            });
        });
    }

    private synchronized void unlistenIfIdle() {
        if (listening && !options.active() && menus.isEmpty()) {
            HandlerList.unregisterAll(this);
            listening = false;
        }
    }

    public boolean tracks(String id, ItemStack item) {
        if (!options.tasting()) return false;
        Boolean tracked = FoodRegistry.tracked(id);
        return tracked == null ? item.hasData(DataComponentTypes.FOOD) : tracked;
    }

    public void onTaste(Player player, String foodId) {
        FoodIndex snapshot = index;
        if (snapshot == null || !options.tasting()) return;
        UUID id = player.getUniqueId();
        var previous = progress.get(id);
        var history = TasteHistory.peek(id);
        if (history.state() == TasteHistory.State.READY && (previous == null || previous.history() != history)) {
            if (previous != null && previous.index() == snapshot && previous.recipeAccess() == recipeAccess(player)
                    && previous.history().count(foodId) > 0
                    && previous.history().counts().size() == history.counts().size()) {
                progress.replace(id, previous, new CollectionView.Summary(snapshot, history, previous.namespaces(), previous.recipeAccess()));
                return;
            }
            summarize(player, snapshot, history);
        }
    }

    private void prepare(Player player, FoodIndex snapshot) {
        if (snapshot != index || !options.tasting() || !player.isOnline()) return;
        UUID id = player.getUniqueId();
        if (!player.hasPermission("farmersdelight.command") || !player.hasPermission(COLLECTION)) return;
        var discovery = plugin.getRecipeDiscoveryManager();
        if (options.locked() == FoodOptions.Locked.HIDDEN && discovery != null) {
            var waiting = discovery.pendingView(id);
            if (waiting != null) {
                waiting.thenAccept(success -> {
                    if (Boolean.TRUE.equals(success) && snapshot == index) {
                        plugin.scheduler().runForEntity(player, () -> {
                            if (snapshot != index || !player.isOnline() || Bukkit.getPlayer(id) != player) return;
                            // An early menu may have summarized a still-loading discovery list.
                            progress.remove(id);
                            prepare(player, snapshot);
                            var menu = menus.get(id);
                            if (menu != null && menu.index == snapshot) refresh(id, menu);
                        });
                    }
                });
                return;
            }
        }
        TasteHistory.load(id).thenAccept(history -> {
            if (snapshot == index && history.state() == TasteHistory.State.READY) {
                plugin.scheduler().runForEntity(player, () -> {
                    if (snapshot == index && player.isOnline() && Bukkit.getPlayer(id) == player) {
                        summarize(player, snapshot, TasteHistory.peek(id));
                    }
                });
            }
        });
    }

    private boolean recipeAccess(Player player) {
        return options.locked() != FoodOptions.Locked.HIDDEN || RecipeAccess.permitted(player);
    }

    CollectionView.Summary summarize(Player player, FoodIndex snapshot, TasteHistory.Snapshot history) {
        if (history.state() != TasteHistory.State.READY) return null;
        UUID id = player.getUniqueId();
        var current = progress.get(id);
        boolean allowed = recipeAccess(player);
        if (current != null && current.current(snapshot, history, allowed)) return current;
        boolean hidden = options.locked() == FoodOptions.Locked.HIDDEN;
        var result = CollectionView.summarize(snapshot, history, food -> !hidden || visible(player, food), allowed);
        if (snapshot == index && player.isOnline()) progress.put(id, result);
        return result;
    }

    boolean visible(Player player, FoodProfile food) {
        return food.recipes().isEmpty() || food.recipes().stream().anyMatch(recipe -> RecipeAccess.canView(player, recipe));
    }

    public String placeholder(UUID id, String key) {
        if (id == null || key == null || !key.startsWith("collection_") || !options.collection()) return null;
        var state = TasteHistory.peek(id);
        if (key.equals("collection_state")) return state.state().name().toLowerCase(Locale.ROOT);
        String[] fields = key.substring("collection_".length()).split("\\|", 2);
        if (!List.of("eaten", "total", "progress").contains(fields[0])) return null;
        var summary = progress.get(id);
        if (summary == null || summary.index() != index || summary.history() != state) return "-";
        var values = summary.namespaces().get(fields.length == 2 ? fields[1] : "");
        if (values == null) return "-";
        return Integer.toString(switch (fields[0]) {
            case "eaten" -> values.eaten();
            case "total" -> values.total();
            default -> values.percent();
        });
    }

    public void collection(Player player, String... args) {
        if (!access(player, COLLECTION)) return;
        CollectionView query = args.length == 0 ? last.getOrDefault(player.getUniqueId(), CollectionView.ALL)
                : CollectionView.parse(args);
        if (query == null || !options.tasting() && List.of("eaten", "uneaten").contains(query.filter())) {
            player.sendMessage(text(player, options.tasting() ? "usage" : "usage_no_history"));
            return;
        }
        browser.list(player, query, false);
    }

    void remember(Player player, CollectionView query) { last.put(player.getUniqueId(), query); }

    public void effects(Player player, String... args) {
        if (!access(player, EFFECTS)) return;
        var snapshot = index;
        if (snapshot == null) return;
        if (args.length == 0) browser.effects(player, null, 0);
        else if (args.length == 1 && snapshot.data().effects().containsKey(args[0])) {
            browser.list(player, new CollectionView("effect", args[0], CollectionView.Sort.ID, 0), true);
        } else player.sendMessage(text(player, "empty"));
    }

    public void info(Player player, ItemStack item) {
        if (access(player, INFO)) browser.held(player, item);
    }

    public List<String> collectionTab(Player player, String... args) {
        FoodIndex snapshot = index;
        if (snapshot == null || !collectionEnabled() || !player.hasPermission("farmersdelight.command")
                || !player.hasPermission(COLLECTION)) return List.of();
        if (args.length <= 1) return suggestions(options.tasting() ? CollectionView.FILTERS
                : List.of("all", "category", "addon", "effect", "search"), args);
        if (args.length != 2) return List.of();
        return suggestions(switch (args[0]) {
            case "category" -> snapshot.categories();
            case "addon" -> snapshot.namespaces();
            case "effect" -> List.copyOf(snapshot.data().byEffect().keySet());
            default -> List.of();
        }, args);
    }

    public List<String> effectsTab(Player player, String... args) {
        FoodIndex snapshot = index;
        return snapshot == null || !effectsEnabled() || args.length > 1 || !player.hasPermission("farmersdelight.command")
                || !player.hasPermission(EFFECTS)
                ? List.of() : suggestions(snapshot.data().effects().keySet(), args);
    }

    private static List<String> suggestions(java.util.Collection<String> values, String[] args) {
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.startsWith(prefix)
                || value.startsWith(prefix, value.indexOf(':') + 1)).limit(100).toList();
    }

    boolean access(Player player, String permission) {
        boolean enabled = switch (permission) {
            case INFO -> informationEnabled();
            case COLLECTION -> collectionEnabled();
            case EFFECTS -> effectsEnabled();
            default -> false;
        };
        if (!enabled || !player.hasPermission("farmersdelight.command") || !player.hasPermission(permission)) {
            player.sendMessage(I18n.getComponent("general.no_permission", player));
            return false;
        }
        if (index == null) {
            player.sendMessage(text(player, "loading"));
            return false;
        }
        return true;
    }

    void show(Player player, FoodMenu menu) {
        show(player, menu, null);
    }

    void show(Player player, FoodMenu menu, TasteHistory.Snapshot history) {
        if (menu.index != index || !access(player, menu.permission)) return;
        var opened = player.openInventory(menu.getInventory());
        if (opened == null || PerformanceProbe.holder(opened.getTopInventory()) != menu) return;
        UUID id = player.getUniqueId();
        menus.put(id, menu);
        if (history != null && history.state() == TasteHistory.State.LOADING) {
            // Capture this opening, never the next screen that happens to be open after an async reply.
            plugin.scheduler().runLaterForEntity(player, () -> {
                if (!current(player, menu) || menu.index != index) return;
                if (TasteHistory.peek(id).state() != TasteHistory.State.LOADING) refresh(id, menu);
                else TasteHistory.load(id).thenAccept(result -> {
                    if (menus.get(id) == menu && menu.index == index) {
                        plugin.scheduler().run(() -> refresh(id, menu));
                    }
                });
            }, 1L);
        }
    }

    TasteHistory.Snapshot history(Player player) {
        if (!options.tasting() || !player.hasPermission(COLLECTION)) {
            return new TasteHistory.Snapshot(TasteHistory.State.DISABLED, Map.of());
        }
        var id = player.getUniqueId();
        var state = TasteHistory.peek(id);
        if (state.state() == TasteHistory.State.NOT_LOADED) {
            var load = TasteHistory.load(id);
            state = TasteHistory.peek(id);
            if (state.state() == TasteHistory.State.NOT_LOADED) return load.getNow(state);
        }
        return state;
    }

    private boolean current(Player player, FoodMenu menu) {
        return player.isOnline() && menus.get(player.getUniqueId()) == menu
                && PerformanceProbe.holder(player.getOpenInventory().getTopInventory()) == menu;
    }

    private void refresh(UUID id, FoodMenu menu) {
        if (menus.get(id) != menu) return;
        Player player = Bukkit.getPlayer(id);
        if (player != null) plugin.scheduler().runForEntity(player, () -> {
            if (!current(player, menu)) return;
            if (!access(player, menu.permission)) player.closeInventory();
            else menu.redraw.accept(player);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (!(PerformanceProbe.holder(event.getInventory()) instanceof FoodMenu menu)) return;
        boolean blocked = event.isCancelled();
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || menus.get(player.getUniqueId()) != menu) return;
        if (blocked || event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        var action = menu.buttons.get(event.getRawSlot());
        boolean right = event.getClick() == ClickType.RIGHT;
        if (action != null) plugin.scheduler().runLaterForEntity(player, () -> {
            if (!current(player, menu)) return;
            if (menu.index != index || !access(player, menu.permission)) {
                player.closeInventory();
                return;
            }
            action.accept(player, right);
        }, 1L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (PerformanceProbe.holder(event.getInventory()) instanceof FoodMenu) event.setCancelled(true);
    }

    @EventHandler public void closed(InventoryCloseEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        FoodMenu menu = menus.get(id);
        if (menu != null && PerformanceProbe.holder(event.getInventory()) == menu) {
            menus.remove(id, menu);
            unlistenIfIdle();
        }
    }

    @EventHandler public void locale(PlayerLocaleChangeEvent event) {
        redrawFor(event.getPlayer());
    }

    @EventHandler public void pack(PlayerResourcePackStatusEvent event) {
        if (options.icons() == FoodOptions.Icons.AUTO) redrawFor(event.getPlayer());
    }

    private void redrawFor(Player player) {
        UUID id = player.getUniqueId();
        FoodMenu menu = menus.get(id);
        if (menu != null) plugin.scheduler().runLaterForEntity(player, () -> {
            if (menu.index == index && current(player, menu)) refresh(id, menu);
        }, 1L);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        menus.remove(id);
        last.remove(id);
        progress.remove(id);
        TasteHistory.forget(id);
        unlistenIfIdle();
    }

    private final class TasteListener implements Listener {
        @EventHandler public void join(PlayerJoinEvent event) {
            FoodIndex snapshot = index;
            if (snapshot != null) prepare(event.getPlayer(), snapshot);
        }

        @EventHandler public void discovery(FarmersDelightRecipeDiscoveryEvent event) {
            UUID id = event.getPlayerId();
            if (id == null || options.locked() != FoodOptions.Locked.HIDDEN) return;
            if (progress.remove(id) == null) return;
            Player player = Bukkit.getPlayer(id);
            FoodIndex snapshot = index;
            if (player != null && snapshot != null) plugin.scheduler().runLaterForEntity(player, () -> prepare(player, snapshot), 1L);
        }
    }
}
