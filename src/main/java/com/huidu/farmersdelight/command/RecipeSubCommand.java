package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Source;
import com.huidu.farmersdelight.api.recipe.RecipeStationType;
import com.huidu.farmersdelight.api.recipe.RecipeType;
import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.gui.RecipeBookmarks;
import com.huidu.farmersdelight.gui.RecipeViewGui;
import com.huidu.farmersdelight.gui.editor.RecipeEditorView;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.recipe.RecipeIds;
import com.huidu.farmersdelight.util.scheduler.PluginTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import static com.huidu.farmersdelight.command.CommandSupport.ADMIN_PERMISSION;
import static com.huidu.farmersdelight.command.CommandSupport.DISCOVERY_PERMISSION;
import static com.huidu.farmersdelight.command.CommandSupport.button;
import static com.huidu.farmersdelight.command.CommandSupport.message;
import static com.huidu.farmersdelight.command.CommandSupport.normalize;
import static com.huidu.farmersdelight.command.CommandSupport.onlinePlayerNames;
import static com.huidu.farmersdelight.command.CommandSupport.parsePositiveInt;
import static com.huidu.farmersdelight.command.CommandSupport.prefixFilter;
import static com.huidu.farmersdelight.command.CommandSupport.send;
import static com.huidu.farmersdelight.command.CommandSupport.sendNoPermission;
import static com.huidu.farmersdelight.command.CommandSupport.sendPage;

final class RecipeSubCommand extends SubCommand {

    private static final List<String> SEARCH_ACTIONS = List.of("search", "hand");
    private static final List<String> FAVORITE_ACTIONS = List.of("favorites", "recent");

    // Primary subcommands plus the FD station keywords already handled before type resolution. A recipe
    // type whose short name collides with any of these is only reachable by its full prefixed id.
    private static final Set<String> RESERVED_SUBCOMMANDS = Set.of(
            "book", "addon", "addons", "recipebook", "special", "special_recipes",
            "edit", "discovery", "cooking_pot", "cutting_board", "search", "hand", "favorites", "recent",
            "view", "share", "plan", "effect", "save");

    private final FarmersDelightPlugin plugin;
    private final Map<UUID, CompletableFuture<Void>> discoveryCommands = new HashMap<>();
    private final LinkedHashMap<UUID, FavoriteClearConfirmation> favoriteClears = new LinkedHashMap<>();
    private final LongSupplier nanoTime;
    private static final int FAVORITE_CLEAR_SECONDS = 30;
    private static final long FAVORITE_CLEAR_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(FAVORITE_CLEAR_SECONDS);
    private static final int MAX_FAVORITE_CLEAR_CONFIRMATIONS = 1024;

    RecipeSubCommand(FarmersDelightPlugin plugin) {
        this(plugin, System::nanoTime);
    }

    RecipeSubCommand(FarmersDelightPlugin plugin, LongSupplier nanoTime) {
        super("recipe", List.of("recipes"), "farmersdelight.command.recipe", "command.help_recipe");
        this.plugin = plugin;
        this.nanoTime = nanoTime;
    }

    private static String disabledMessage(String action, RecipeModules modules) {
        if (!modules.search() && SEARCH_ACTIONS.contains(action)) return "command.recipe_search_disabled";
        if (!modules.favorites() && FAVORITE_ACTIONS.contains(action)) return "command.recipe_favorites_disabled";
        return null;
    }

    static Component helpUsage(CommandSender sender) {
        RecipeModules modules = RecipeModules.current();
        Component usage = modules.search() && modules.favorites() ? message(sender, "command.help_recipe_usage")
                : message(sender, "command.help_recipe_basic", optionalActions(modules));
        if (modules.favorites() && !modules.search()) {
            usage = usage.appendNewline().append(message(sender, "command.recipe_favorites_clear_usage"));
        }
        var plugin = com.huidu.farmersdelight.api.PluginAccess.pluginOrNull();
        if (plugin != null && sender instanceof Player player) {
            for (String action : RecipeLinks.ACTIONS) {
                if (plugin.recipeLinks().enabled(player, action)) {
                    usage = usage.appendNewline().append(message(player, "links.usage_" + action));
                }
            }
        }
        return usage;
    }

    private static Map<String, String> optionalActions(RecipeModules modules) {
        return Map.of("options", modules.search() ? "|" + String.join("|", SEARCH_ACTIONS)
                : modules.favorites() ? "|" + String.join("|", FAVORITE_ACTIONS) : "");
    }

    @Override
    void execute(CommandSender sender, String label, String[] args) {
        // Checked ahead of the player-only gate: the discovery verb names its target explicitly, so it is
        // usable from the console, unlike the GUI-opening verbs below.
        String sub = args.length >= 2 ? normalize(args[1]) : "";
        if (sub.equals("discovery")) {
            executeRecipeDiscovery(sender, args);
            return;
        }

        if (!(sender instanceof Player player)) {
            send(sender, message(sender, "command.player_only"));
            return;
        }

        if (RecipeLinks.ACTIONS.contains(sub) && plugin != null) {
            plugin.recipeLinks().execute(player, sub, args);
            return;
        }
        if (sub.equals("edit")) {
            executeRecipeEdit(player, args);
            return;
        }

        RecipeModules modules = RecipeModules.current();
        String disabled = disabledMessage(sub, modules);
        if (disabled != null) {
            send(player, message(player, disabled));
            return;
        }
        if (FAVORITE_ACTIONS.contains(sub)) {
            if (sub.equals("favorites") && args.length >= 3 && normalize(args[2]).equals("clear")) {
                executeFavoriteClear(player, args, modules);
                return;
            }
            String station = args.length > 2 ? normalize(args[2]) : "pot";
            if (args.length > 3 || !Set.of("board", "pot").contains(station)) {
                send(player, message(player, "command.recipe_bookmarks_usage"));
                return;
            }
            new RecipeViewGui(plugin, player).openBookmarks(player, station.equals("pot"), sub.equals("recent"));
            return;
        }

        if (SEARCH_ACTIONS.contains(sub)) {
            boolean hand = sub.equals("hand");
            String station = args.length > 2 ? normalize(args[2]) : "";
            boolean board = RecipeStationType.isCuttingBoard(station) || RecipeDiscoveryManager.TYPE_CUTTING_BOARD.equals(station);
            boolean pot = RecipeStationType.isCookingPot(station) || RecipeDiscoveryManager.TYPE_COOKING_POT.equals(station);
            RecipeType addon = station.contains(":") ? FarmersDelightApi.get().recipeType(station) : null;
            int first = addon != null || board || pot ? 3 : 2;
            if (hand ? args.length != first : args.length <= first) {
                send(player, message(player, "command.recipe_search_usage"));
                return;
            }
            var item = hand ? player.getInventory().getItemInMainHand() : null;
            if (hand && item.isEmpty()) {
                send(player, message(player, "command.recipe_empty_hand"));
                return;
            }
            String query = hand ? "" : String.join(" ", Arrays.copyOfRange(args, first, args.length));
            if (addon != null) RecipeBookGui.openSearch(player, addon, query, item);
            else new RecipeViewGui(plugin, player).openSearch(player, !board, query, item);
            return;
        }

        if (args.length > 2) {
            send(sender, modules.search() && modules.favorites() ? message(sender, "command.recipe_usage")
                    : message(sender, "command.recipe_usage_basic", optionalActions(modules)));
            return;
        }

        if (sub.equals("book") || sub.equals("addon") || sub.equals("addons") || sub.equals("recipebook")) {
            RecipeBookGui.openMenu(player, null);
            return;
        }

        RecipeViewGui gui = new RecipeViewGui(plugin, player);
        if (args.length < 2) {
            gui.open(player);
            return;
        }

        if (sub.equals("special") || sub.equals("special_recipes")) {
            gui.openSpecialRecipes(player);
        } else if (RecipeStationType.isCookingPot(sub) || RecipeDiscoveryManager.TYPE_COOKING_POT.equals(sub)) {
            gui.openCookingPotRecipes(player);
        } else if (RecipeStationType.isCuttingBoard(sub) || RecipeDiscoveryManager.TYPE_CUTTING_BOARD.equals(sub)) {
            gui.openCuttingBoardRecipes(player);
        } else {
            RecipeType type = resolveRecipeType(sub);
            if (type != null) {
                // Hand-off to the addon recipe book so a named type (e.g.
                // barbequesdelight:grilling) opens straight into its own list, rendered with
                // FarmersDelight's recipe-list style rather than FD's cooking-pot list.
                RecipeBookGui.openType(player, type, null);
            } else {
                send(sender, message(sender, "command.recipe_unknown", Map.of("type", args[1],
                        "book", button(sender, "command.recipe_open", "/fd recipe", false))));
            }
        }
    }

    private void executeFavoriteClear(Player player, String[] args, RecipeModules modules) {
        if (args.length < 4 || args.length > 5) {
            send(player, message(player, "command.recipe_favorites_clear_usage"));
            return;
        }
        String station = normalize(args[3]);
        if (!Set.of("pot", "board").contains(station)) {
            send(player, message(player, "command.recipe_favorites_clear_usage"));
            return;
        }

        boolean confirm = args.length == 5 && normalize(args[4]).equals("confirm");
        if (args.length == 5 && !confirm) {
            send(player, message(player, "command.recipe_favorites_clear_usage"));
            return;
        }
        boolean pot = station.equals("pot");
        RecipeBookmarks bookmarks = new RecipeBookmarks(pot);
        UUID playerId = player.getUniqueId();
        // Player data and chat stay on the owning thread, outside the shared confirmation lock.
        List<String> snapshot = confirm ? List.of() : bookmarks.favoriteSnapshot(player);
        FavoriteClearConfirmation pending;
        synchronized (favoriteClears) {
            long now = nanoTime.getAsLong();
            // Equal lifetimes keep expiration order identical to insertion order, including renewals.
            while (!favoriteClears.isEmpty() && favoriteClears.firstEntry().getValue().expired(now)) {
                favoriteClears.pollFirstEntry();
            }
            pending = favoriteClears.remove(playerId);
            if (!snapshot.isEmpty()) {
                favoriteClears.put(playerId, new FavoriteClearConfirmation(pot, snapshot, now, modules));
                if (favoriteClears.size() > MAX_FAVORITE_CLEAR_CONFIRMATIONS) favoriteClears.pollFirstEntry();
            }
        }
        if (confirm) {
            if (pending == null || pending.pot() != pot || pending.modules() != RecipeModules.current()) {
                send(player, message(player, "command.recipe_favorites_clear_expired"));
                return;
            }
            boolean cleared = bookmarks.clearFavorites(player, pending.snapshot());
            send(player, message(player, cleared ? "command.recipe_favorites_clear_done"
                    : "command.recipe_favorites_clear_changed"));
        } else if (snapshot.isEmpty()) {
            send(player, message(player, "command.recipe_favorites_empty"));
        } else {
            Component prompt = message(player, "command.recipe_favorites_clear_prompt",
                    Map.of("count", snapshot.size(), "seconds", FAVORITE_CLEAR_SECONDS,
                            "station", message(player, pot ? "command.recipe_pot" : "command.recipe_board")));
            send(player, prompt.appendSpace().append(button(player, "command.recipe_favorites_confirm",
                    "/fd recipe favorites clear " + station + " confirm", false)));
        }
    }

    private record FavoriteClearConfirmation(boolean pot, List<String> snapshot, long requestedAt, RecipeModules modules) {
        boolean expired(long now) {
            return now - requestedAt >= FAVORITE_CLEAR_TIMEOUT_NANOS;
        }
    }

    // Matches a recipe type by its short name (the segment after the namespace colon, e.g. "grilling")
    // or, when that short name is ambiguous, by the full prefixed id (e.g. "barbequesdelight:grilling").
    // The exact id always wins; a repeated short name resolves to null, forcing the caller to disambiguate.
    private RecipeType resolveRecipeType(String token) {
        if (token.isEmpty()) {
            return null;
        }
        List<RecipeType> types = FarmersDelightApi.get().recipeTypes();
        for (RecipeType type : types) {
            if (type.id().equalsIgnoreCase(token)) {
                return type;
            }
        }
        RecipeType unique = null;
        for (RecipeType type : types) {
            if (shortId(type.id()).equalsIgnoreCase(token)) {
                if (unique != null) {
                    return null;
                }
                unique = type;
            }
        }
        return unique;
    }

    private static String shortId(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private void executeRecipeEdit(Player player, String[] args) {
        if (!player.hasPermission("farmersdelight.admin")) {
            sendNoPermission(player);
            return;
        }
        if (args.length < 3 || args.length > 5) {
            send(player, message(player, "gui.editor.usage"));
            return;
        }
        String type = normalize(args[2]);
        String id = args.length >= 4 ? normalize(args[3]) : null;
        if (id != null && !RecipeEditorView.isValidRecipeId(id)) {
            send(player, message(player, "gui.editor.feedback.invalid_id"));
            return;
        }
        String group = args.length >= 5 ? normalize(args[4]) : null;
        RecipeEditorView.open(plugin, player, type, id, group);
    }

    // /fd recipe discovery unlock|lock <type> <recipeId|all> [player]   — one recipe or a whole type
    // /fd recipe discovery unlock|lock all [player]                     — every type at once
    // /fd recipe discovery list [type] [player]                         — the unlocked ids of one type
    // /fd recipe discovery status [player]                              — unlocked/total per type
    private void executeRecipeDiscovery(CommandSender sender, String[] args) {
        if (!canUseDiscovery(sender)) {
            sendNoPermission(sender);
            return;
        }
        if (args.length < 3) {
            sendRecipeDiscoveryUsage(sender);
            return;
        }
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager == null) {
            send(sender, message(sender, "command.recipe_discovery_unavailable"));
            return;
        }
        switch (normalize(args[2])) {
            case "unlock" -> executeRecipeDiscoverySet(sender, manager, args, true);
            case "lock" -> executeRecipeDiscoverySet(sender, manager, args, false);
            case "list", "status" -> {
                boolean list = normalize(args[2]).equals("list");
                String tail = args[args.length - 1];
                int page = sender instanceof Player ? 1 : 0;
                if (tail.startsWith("--page=")) {
                    page = parsePositiveInt(tail.substring("--page=".length()), -1);
                    args = Arrays.copyOf(args, args.length - 1);
                }
                if (page < 0 || args.length > (list ? 5 : 4)) {
                    sendRecipeDiscoveryUsage(sender);
                } else if (list) {
                    executeRecipeDiscoveryList(sender, manager, args, page);
                } else {
                    executeRecipeDiscoveryStatus(sender, manager, args, page);
                }
            }
            default -> sendRecipeDiscoveryUsage(sender);
        }
    }

    private void executeRecipeDiscoverySet(CommandSender sender, RecipeDiscoveryManager manager,
                                           String[] args, boolean unlock) {
        if (args.length < 4 || args.length > (normalize(args[3]).equals("all") ? 5 : 6)) {
            sendRecipeDiscoveryUsage(sender);
            return;
        }
        String typeToken = normalize(args[3]);
        if (typeToken.equals("all")) {
            DiscoveryTarget target = resolveDiscoveryTarget(sender, args, 4);
            if (target == null) {
                return;
            }
            warnIfDiscoveryDisabled(sender, manager);
            withDiscoveryData(sender, manager, target, () -> {
                int total = manager.allRecipeKeysByType().values().stream().mapToInt(List::size).sum();
                int changed = unlock
                        ? manager.unlockAll(target.id(), Source.COMMAND)
                        : manager.lockAll(target.id(), Source.COMMAND);
                sendDiscoveryChange(sender, unlock, changed, total, "all", target.name());
            });
            return;
        }

        Map<String, List<String>> known = manager.allRecipeKeysByType();
        String typeId = resolveDiscoveryType(known.keySet(), typeToken);
        if (typeId == null) {
            send(sender, message(sender, "command.recipe_discovery_unknown_type", Map.of(
                    "type", args[3],
                    "types", String.join(", ", known.keySet()))));
            return;
        }
        if (args.length < 5) {
            sendRecipeDiscoveryUsage(sender);
            return;
        }
        String recipeToken = args[4];
        DiscoveryTarget target = resolveDiscoveryTarget(sender, args, 5);
        if (target == null) {
            return;
        }
        boolean everyRecipe = normalize(recipeToken).equals("all");
        // A recipe answers to its stored id and to the namespaced spelling of it, so a line that writes out
        // farmersdelight:beef_stew unlocks the recipe the file calls beef_stew.
        String resolvedRecipe = everyRecipe ? null
                : RecipeIds.canonical(typeId, recipeToken, Set.copyOf(known.getOrDefault(typeId, List.of())));
        if (!everyRecipe && resolvedRecipe == null) {
            send(sender, message(sender, "command.recipe_discovery_unknown_recipe", Map.of(
                    "recipe", recipeToken,
                    "type", typeName(sender, typeId))));
            return;
        }
        warnIfDiscoveryDisabled(sender, manager);
        withDiscoveryData(sender, manager, target, () -> {
            int total = everyRecipe ? manager.allRecipeKeysByType().getOrDefault(typeId, List.of()).size() : 1;
            int changed;
            if (everyRecipe) {
                changed = unlock
                        ? manager.unlockAllOfType(target.id(), typeId, Source.COMMAND)
                        : manager.lockAllOfType(target.id(), typeId, Source.COMMAND);
            } else {
                if (!manager.isKnownRecipe(typeId, resolvedRecipe)) {
                    send(sender, message(sender, "command.recipe_discovery_unknown_recipe",
                            Map.of("recipe", recipeToken, "type", typeName(sender, typeId))));
                    return;
                }
                boolean moved = unlock
                        ? manager.unlock(target.id(), typeId, resolvedRecipe, Source.COMMAND)
                        : manager.lock(target.id(), typeId, resolvedRecipe, Source.COMMAND);
                changed = moved ? 1 : 0;
            }
            sendDiscoveryChange(sender, unlock, changed, total, typeId, target.name());
        });
    }

    private void withDiscoveryData(CommandSender sender, RecipeDiscoveryManager manager,
                                   DiscoveryTarget target, Runnable action) {
        UUID playerId = target.id();
        var completed = new CompletableFuture<Void>();
        CompletableFuture<Void> previous;
        synchronized (discoveryCommands) {
            previous = discoveryCommands.put(playerId, completed);
        }
        Runnable start = () -> manager.prepareCommand(playerId).whenComplete((loaded, failure) -> {
            var released = new AtomicBoolean();
            Runnable release = () -> {
                if (!released.compareAndSet(false, true)) return;
                manager.releaseCommand(playerId);
                completed.complete(null);
                synchronized (discoveryCommands) {
                    discoveryCommands.remove(playerId, completed);
                }
            };
            Runnable onSender = () -> {
                try {
                    if (!sender.hasPermission(CommandSupport.BASE_PERMISSION) || !canUse(sender) || !canUseDiscovery(sender)) {
                        sendNoPermission(sender);
                    } else if (failure == null && Boolean.TRUE.equals(loaded)) {
                        action.run();
                    } else {
                        send(sender, message(sender, "command.recipe_discovery_storage_unavailable"));
                    }
                } finally {
                    release.run();
                }
            };
            try {
                if (sender instanceof Entity entity) {
                    plugin.scheduler().runForEntity(entity, onSender, release);
                } else if (plugin.scheduler().isFolia()) {
                    if (plugin.scheduler().runLater(onSender, 0L) == PluginTask.NOOP) release.run();
                } else {
                    plugin.scheduler().run(onSender);
                }
            } catch (RuntimeException | LinkageError error) {
                release.run();
                throw error;
            }
        });
        if (previous == null) start.run();
        else previous.thenRun(start);
    }

    private void warnIfDiscoveryDisabled(CommandSender sender, RecipeDiscoveryManager manager) {
        if (!manager.isEnabled()) {
            // The stored state is still edited and persisted; it just has no visible effect until the
            // feature is switched on, so say so rather than letting the operator think nothing happened.
            send(sender, message(sender, "command.recipe_discovery_feature_off"));
        }
    }

    private void executeRecipeDiscoveryList(CommandSender sender, RecipeDiscoveryManager manager, String[] args, int page) {
        Map<String, List<String>> known = manager.allRecipeKeysByType();
        // The type is optional, so the token after "list" may be either a type or a player name. When it is
        // the last token and names an online player, the player wins: type tokens like "pot" or "board" are
        // legal player names, and resolving the type first would make such a player unreachable and silently
        // report the sender's own data instead. A type can still be selected explicitly by its full id, which
        // is not a legal name. A further token after this one means the first must be the type.
        int playerIndex = 3;
        String typeId = null;
        if (args.length > playerIndex) {
            String token = args[playerIndex];
            boolean namesOnlinePlayer = args.length == playerIndex + 1 && Bukkit.getPlayerExact(token) != null;
            if (!namesOnlinePlayer) {
                typeId = resolveDiscoveryType(known.keySet(), normalize(token));
                if (typeId != null) {
                    playerIndex++;
                } else if (args.length > playerIndex + 1) {
                    send(sender, message(sender, "command.recipe_discovery_unknown_type", Map.of(
                            "type", token, "types", String.join(", ", known.keySet()))));
                    return;
                }
            }
        }
        if (typeId == null) {
            typeId = RecipeDiscoveryManager.TYPE_COOKING_POT;
        }
        DiscoveryTarget target = resolveDiscoveryTarget(sender, args, playerIndex);
        if (target == null) {
            return;
        }
        String selectedType = typeId;
        withDiscoveryData(sender, manager, target,
                () -> sendDiscoveryList(sender, manager, target, selectedType, page));
    }

    private void sendDiscoveryList(CommandSender sender, RecipeDiscoveryManager manager, DiscoveryTarget target,
                                   String typeId, int page) {
        List<String> all = manager.allRecipeKeysByType().getOrDefault(typeId, List.of());
        Set<String> unlockedIds = manager.unlockedOf(target.id(), typeId);
        List<String> shown = new ArrayList<>();
        for (String recipeId : all) {
            if (unlockedIds.contains(recipeId)) {
                // Shown namespaced so the plugin's own ids read like every other id in the same list; the
                // stored form is what the state and the unlock calls keep using.
                shown.add(RecipeIds.displayId(typeId, recipeId));
            }
        }
        if (shown.isEmpty()) {
            send(sender, message(sender, "command.recipe_discovery_list_empty", Map.of(
                    "type", typeName(sender, typeId),
                    "player", target.name())));
            return;
        }
        send(sender, message(sender, "command.recipe_discovery_list", Map.of(
                "type", typeName(sender, typeId), "player", target.name(),
                "count", shown.size(), "total", all.size(), "recipes", "")));
        String navigation = RecipeEditorView.isValidRecipeId(typeId) ? listCommand(typeId, target) + " --page=" : null;
        sendPage(sender, shown, page, navigation,
                id -> message(sender, "command.recipe_discovery_entry", Map.of("recipe", id)));
    }

    private void executeRecipeDiscoveryStatus(CommandSender sender, RecipeDiscoveryManager manager, String[] args, int page) {
        DiscoveryTarget target = resolveDiscoveryTarget(sender, args, 3);
        if (target == null) {
            return;
        }
        withDiscoveryData(sender, manager, target, () -> sendDiscoveryStatus(sender, manager, target, page));
    }

    private void sendDiscoveryStatus(CommandSender sender, RecipeDiscoveryManager manager, DiscoveryTarget target, int page) {
        Map<String, List<String>> known = manager.allRecipeKeysByType();
        int unlockedTotal = 0;
        int total = 0;
        List<Component> lines = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : new TreeMap<>(known).entrySet()) {
            List<String> ids = entry.getValue();
            Set<String> unlockedIds = manager.unlockedOf(target.id(), entry.getKey());
            int count = 0;
            for (String recipeId : ids) {
                if (unlockedIds.contains(recipeId)) {
                    count++;
                }
            }
            unlockedTotal += count;
            total += ids.size();
            String typeId = entry.getKey();
            Component row = message(sender, "command.recipe_discovery_status_line", Map.of(
                    "type", typeName(sender, typeId), "unlocked", count, "total", ids.size()));
            if (sender instanceof Player && RecipeEditorView.isValidRecipeId(typeId)) {
                row = row.clickEvent(ClickEvent.runCommand(listCommand(typeId, target)))
                        .hoverEvent(message(sender, "command.recipe_discovery_view"));
            }
            lines.add(row);
        }
        send(sender, message(sender, "command.recipe_discovery_status", Map.of(
                "player", target.name(),
                "unlocked", String.valueOf(unlockedTotal),
                "total", String.valueOf(total))));
        sendPage(sender, lines, page, "/fd recipe discovery status " + target.argument() + " --page=");
    }

    private static String listCommand(String typeId, DiscoveryTarget target) {
        return "/fd recipe discovery list " + typeId + " " + target.argument();
    }

    static Component typeName(CommandSender sender, String typeId) {
        Component name = switch (typeId) {
            case RecipeDiscoveryManager.TYPE_COOKING_POT -> message(sender, "command.recipe_pot");
            case RecipeDiscoveryManager.TYPE_CUTTING_BOARD -> message(sender, "command.recipe_board");
            case "all" -> message(sender, "command.recipe_all");
            default -> null;
        };
        if (name == null && typeId.matches("[a-z0-9_-]+:[a-z0-9_-]+")) {
            String key = "command.recipe_types." + typeId.replace(':', '.');
            Component translated = message(sender, key);
            if (!CommandSupport.plain(translated).equals(key)) name = translated;
        }
        if (name == null) return Component.text(typeId);
        if ("all".equals(typeId)) return name;
        return sender instanceof Player ? name.hoverEvent(Component.text(typeId))
                : name.append(Component.text(" (" + typeId + ")"));
    }

    private boolean canUseDiscovery(CommandSender sender) {
        return sender.hasPermission(ADMIN_PERMISSION) || sender.hasPermission(DISCOVERY_PERMISSION);
    }

    private String resolveDiscoveryType(Set<String> knownTypes, String token) {
        return RecipeStationType.resolveTypeId(token, knownTypes);
    }

    private DiscoveryTarget resolveDiscoveryTarget(CommandSender sender, String[] args, int index) {
        if (args.length <= index) {
            if (sender instanceof Player self) {
                return new DiscoveryTarget(self.getUniqueId(), self.getName());
            }
            send(sender, message(sender, "command.recipe_discovery_need_player"));
            return null;
        }
        String token = args[index];
        Player online = Bukkit.getPlayerExact(token);
        if (online != null) {
            return new DiscoveryTarget(online.getUniqueId(), token);
        }
        try {
            return new DiscoveryTarget(UUID.fromString(token), token);
        } catch (IllegalArgumentException notAUuid) {
            // Fall through to the name cache below.
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(token);
        if (cached != null) {
            String name = cached.getName();
            return new DiscoveryTarget(cached.getUniqueId(), name == null ? token : name);
        }
        send(sender, message(sender, "command.recipe_discovery_player_not_found",
                Map.of("player", token)));
        return null;
    }

    private void sendDiscoveryChange(CommandSender sender, boolean unlock, int changed, int total,
                                     String typeId, String playerName) {
        send(sender, message(sender,
                unlock ? "command.recipe_discovery_unlocked" : "command.recipe_discovery_locked",
                Map.of("count", changed, "skipped", Math.max(0, total - changed),
                        "type", typeName(sender, typeId), "player", playerName)));
    }

    private void sendRecipeDiscoveryUsage(CommandSender sender) {
        send(sender, message(sender, "command.recipe_discovery_usage"));
        if (sender instanceof Player) {
            send(sender, button(sender, "command.recipe_status", "/fd recipe discovery status", false).appendSpace()
                    .append(button(sender, "command.recipe_unlock", "/fd recipe discovery unlock ", true)).appendSpace()
                    .append(button(sender, "command.recipe_lock", "/fd recipe discovery lock ", true)));
        }
    }

    private record DiscoveryTarget(UUID id, String name) {
        String argument() {
            return name.matches("[A-Za-z0-9_]{1,16}") ? name : id.toString();
        }
    }

    @Override
    List<String> tabComplete(CommandSender sender, String[] args) {
        boolean admin = sender.hasPermission(ADMIN_PERMISSION);
        boolean discovery = canUseDiscovery(sender);
        RecipeModules modules = RecipeModules.current();
        if (args.length == 2) {
            String partial = normalize(args[1]);
            List<String> base = new ArrayList<>(List.of(
                    "farmersdelight:cooking_pot", "cooking_pot",
                    "farmersdelight:cutting_board", "cutting_board", "book", "special"));
            if (plugin != null && sender instanceof Player player) {
                for (String action : RecipeLinks.ACTIONS) {
                    if (plugin.recipeLinks().enabled(player, action)) base.add(action);
                }
            }
            if (modules.search()) base.addAll(SEARCH_ACTIONS);
            if (modules.favorites()) base.addAll(FAVORITE_ACTIONS);
            List<RecipeType> types = FarmersDelightApi.get().recipeTypes();
            Map<String, Integer> shortCount = new HashMap<>();
            for (RecipeType type : types) {
                shortCount.merge(shortId(type.id()), 1, Integer::sum);
            }
            for (RecipeType type : types) {
                String id = type.id();
                String shortName = shortId(id);
                // A short name is only offered when it is unambiguous and does not collide with a reserved
                // primary command; otherwise the type is reachable by its full prefixed id alone.
                if (shortCount.getOrDefault(shortName, 0) == 1
                        && !RESERVED_SUBCOMMANDS.contains(normalize(shortName))) {
                    base.add(shortName);
                }
                if (!RESERVED_SUBCOMMANDS.contains(normalize(id))) base.add(id);
            }
            if (admin) {
                base.add("edit");
            }
            if (discovery) {
                base.add("discovery");
            }
            List<String> completions = new ArrayList<>();
            for (String option : base) {
                if (option.startsWith(partial)) {
                    completions.add(option);
                }
            }
            return completions;
        }

        if (discovery && args.length >= 3 && normalize(args[1]).equals("discovery")) {
            return completeRecipeDiscovery(args);
        }

        String sub = args.length >= 3 ? normalize(args[1]) : "";
        if (plugin != null && sender instanceof Player player && RecipeLinks.ACTIONS.contains(sub)) {
            return plugin.recipeLinks().complete(player, sub, args);
        }
        if (disabledMessage(sub, modules) != null) return List.of();
        if (args.length == 3 && (SEARCH_ACTIONS.contains(sub) || FAVORITE_ACTIONS.contains(sub))) {
            List<String> choices = new ArrayList<>(List.of("pot", "board"));
            if (sub.equals("favorites")) choices.add("clear");
            if (SEARCH_ACTIONS.contains(sub)) {
                for (RecipeType type : FarmersDelightApi.get().recipeTypes()) choices.add(type.id());
            }
            return prefixFilter(normalize(args[2]), choices);
        }
        if (args.length == 4 && sub.equals("favorites")
                && normalize(args[2]).equals("clear")) {
            return prefixFilter(normalize(args[3]), List.of("pot", "board"));
        }
        if (args.length == 5 && sub.equals("favorites")
                && normalize(args[2]).equals("clear")
                && Set.of("pot", "board").contains(normalize(args[3]))) {
            return prefixFilter(normalize(args[4]), List.of("confirm"));
        }
        if (admin && sub.equals("edit")) {
            if (args.length == 3) {
                return prefixFilter(normalize(args[2]), List.of("pot", "board"));
            }
            if (args.length == 4) {
                String type = normalize(args[2]);
                if (RecipeStationType.isCookingPot(type)) {
                    return prefixFilter(normalize(args[3]), new ArrayList<>(plugin.getCookingPotRecipes().getRecipes().keySet()));
                }
                if (RecipeStationType.isCuttingBoard(type)) {
                    return prefixFilter(normalize(args[3]), new ArrayList<>(plugin.getCuttingBoardRecipes().getRecipes().keySet()));
                }
            }
        }
        return List.of();
    }

    private List<String> completeRecipeDiscovery(String[] args) {
        RecipeDiscoveryManager manager = plugin.getRecipeDiscoveryManager();
        if (manager == null) {
            return List.of();
        }
        if (args.length == 3) {
            return prefixFilter(normalize(args[2]), List.of("unlock", "lock", "list", "status"));
        }
        switch (normalize(args[2])) {
            case "unlock", "lock" -> {
                if (args.length == 4) {
                    List<String> options = new ArrayList<>(discoveryTypeTokens(manager.allRecipeKeysByType()));
                    options.add("all");
                    return prefixFilter(normalize(args[3]), options);
                }
                boolean everyType = normalize(args[3]).equals("all");
                if (args.length == 5) {
                    if (everyType) {
                        return prefixFilter(normalize(args[4]), onlinePlayerNames());
                    }
                    List<String> options = new ArrayList<>();
                    options.add("all");
                    Map<String, List<String>> known = manager.allRecipeKeysByType();
                    String typeId = resolveDiscoveryType(known.keySet(), normalize(args[3]));
                    if (typeId != null) {
                        // The namespaced spelling leads; the stored one stays offered so an operator who
                        // learned the bare key keeps finding it.
                        for (String recipeId : known.getOrDefault(typeId, List.of())) {
                            String namespaced = RecipeIds.displayId(typeId, recipeId);
                            options.add(namespaced);
                            if (!namespaced.equals(recipeId)) {
                                options.add(recipeId);
                            }
                        }
                    }
                    return prefixFilter(normalize(args[4]), options);
                }
                if (args.length == 6 && !everyType) {
                    return prefixFilter(normalize(args[5]), onlinePlayerNames());
                }
            }
            case "list" -> {
                if (args.length == 6 || args.length >= 4 && args[args.length - 1].startsWith("--")) {
                    return prefixFilter(normalize(args[args.length - 1]), List.of("--page="));
                }
                if (args.length == 4) {
                    // The type is optional here, so both a type and a player name are valid next tokens.
                    List<String> options = new ArrayList<>(discoveryTypeTokens(manager.allRecipeKeysByType()));
                    options.addAll(onlinePlayerNames());
                    return prefixFilter(normalize(args[3]), options);
                }
                if (args.length == 5) {
                    return prefixFilter(normalize(args[4]), onlinePlayerNames());
                }
            }
            case "status" -> {
                if (args.length == 5 || args.length == 4 && args[3].startsWith("--")) {
                    return prefixFilter(normalize(args[args.length - 1]), List.of("--page="));
                }
                if (args.length == 4) {
                    return prefixFilter(normalize(args[3]), onlinePlayerNames());
                }
            }
            default -> {
                return List.of();
            }
        }
        return List.of();
    }

    private List<String> discoveryTypeTokens(Map<String, List<String>> known) {
        // The namespaced spelling of the two built-in types leads their bare keywords, matching how every id
        // in the command is displayed; the bare keyword stays offered because it is what operators have used.
        List<String> tokens = new ArrayList<>(List.of(
                RecipeDiscoveryManager.TYPE_COOKING_POT, "cooking_pot",
                RecipeDiscoveryManager.TYPE_CUTTING_BOARD, "cutting_board"));
        for (String typeId : known.keySet()) {
            if (!typeId.equals(RecipeDiscoveryManager.TYPE_COOKING_POT)
                    && !typeId.equals(RecipeDiscoveryManager.TYPE_CUTTING_BOARD)) {
                tokens.add(typeId);
            }
        }
        return tokens;
    }
}
