package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.config.InvalidConfigKeyException;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Action;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Source;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.RecipeType;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class RecipeDiscoveryManager {

    public static final String TYPE_COOKING_POT = "farmersdelight:cooking_pot";
    public static final String TYPE_CUTTING_BOARD = "farmersdelight:cutting_board";

    private static final long RETRY_DELAY = TimeUnit.SECONDS.toNanos(5);
    private static final int LOADS_PER_TASK = 64;
    private static final String TRIGGERS_FILE = "recipes/discovery_triggers.json";

    private final FarmersDelightPlugin plugin;
    private final RecipeDiscoveryStore store;
    private final Supplier<ConfigurationSection> config;
    private final Predicate<Runnable> runAsync;
    private final Consumer<FarmersDelightRecipeDiscoveryEvent> eventSink;

    private static final class PlayerData {
        final Set<String> unlocked = new HashSet<>();
        final Map<String, Boolean> changes = new HashMap<>();
        final Map<String, Source> deferred = new java.util.LinkedHashMap<>();
        CompletableFuture<Boolean> loading;
        long retryAfter;
        boolean loaded;
        boolean online;
        boolean evict;
        int commandUsers;
    }

    private record PlayerLoad(UUID playerId, PlayerData data, CompletableFuture<Boolean> ready) {}

    // Player state is guarded by this monitor. Storage never runs while it is held.
    private final Map<UUID, PlayerData> players = new HashMap<>();
    private final Set<UUID> dirtyPlayers = new HashSet<>();
    private final ArrayDeque<PlayerLoad> pendingLoads = new ArrayDeque<>();
    private final Object storageLock = new Object();
    private boolean saveQueued;
    private boolean loadQueued;
    private long nextStorageWarning;
    private volatile boolean storageFailed;
    private volatile boolean storageReady;
    private volatile boolean writeFailed;

    public record StorageStatus(boolean enabled, boolean ready, boolean failed, int pending, int dirty) {}

    public synchronized StorageStatus storageStatus() {
        return new StorageStatus(enabled, storageReady, storageFailed || writeFailed, pendingLoads.size(), dirtyPlayers.size());
    }

    private void storageSucceeded() {
        storageReady = true;
        storageFailed = false;
    }
    // itemId -> keys of recipes whose result or an exact-item ingredient is that item (obtain trigger). Lazy.
    private volatile ObtainIndex obtainIndex;
    private volatile RecipeUnlockRules rules = RecipeUnlockRules.EMPTY;
    private boolean syncVanillaBook; // captured in the obtain index under this monitor
    // Every known recipe id by type. Lazy, and dropped by the same invalidation as obtainIndex.
    private volatile KnownRecipes known;

    // Written by readConfig on the reload thread and read from region threads (books, obtain trigger,
    // command), so every one of them needs the happens-before edge a volatile read gives.
    private volatile boolean enabled;
    private volatile boolean hideLocked;     // true = omit locked recipes; false = show a placeholder
    private volatile boolean unlockOnObtain; // unlock when a recipe's result / exact ingredient is obtained
    private volatile UnlockNotification unlockNotification = UnlockNotification.TOAST;
    private volatile Material lockedIcon = Material.BARRIER;
    public RecipeDiscoveryManager(FarmersDelightPlugin plugin) {
        this(plugin, new RecipeDiscoveryStore(plugin.getDataFolder().toPath().resolve("recipe-discovery.db"),
                        plugin.getDataFolder().toPath().resolve("recipe-discovery.yml")),
                () -> plugin.getFirstConfigSection("recipes.discovery", "recipe-discovery"),
                task -> plugin.scheduler().tryRunAsync(task),
                event -> {
                    if (Bukkit.isPrimaryThread()) {
                        Bukkit.getPluginManager().callEvent(event);
                    } else {
                        plugin.scheduler().run(() -> Bukkit.getPluginManager().callEvent(event));
                    }
                });
    }

    RecipeDiscoveryManager(FarmersDelightPlugin plugin, RecipeDiscoveryStore store,
                           Supplier<ConfigurationSection> config, Predicate<Runnable> runAsync,
                           Consumer<FarmersDelightRecipeDiscoveryEvent> eventSink) {
        this.plugin = plugin;
        this.store = store;
        this.config = config;
        this.runAsync = runAsync;
        this.eventSink = eventSink;
    }

    public void load() {
        readConfig();
        if (enabled) {
            runAsync.test(this::initializeStore);
        }
    }

    public void reloadConfig() {
        boolean wasEnabled = enabled;
        queueSave();
        readConfig();
        if (enabled && !wasEnabled) {
            runAsync.test(this::initializeStore);
        }
    }

    private void readConfig() {
        ConfigurationSection section = config.get();
        boolean discoveryEnabled = section != null && ConfigSectionReader.optionalBoolean(section, "enabled", false);
        boolean useUpstream = section == null || ConfigSectionReader.optionalBoolean(section, "use-upstream-triggers", true);
        RecipeUnlockRules nextRules = rules;
        if (!discoveryEnabled || !useUpstream) {
            nextRules = RecipeUnlockRules.EMPTY;
        } else if (nextRules == RecipeUnlockRules.EMPTY && plugin != null) {
            nextRules = loadRules();
        }
        String lockedDisplay = section == null ? "placeholder" : ConfigSectionReader.optionalString(section, "locked-display", "placeholder");
        Material icon = section == null ? null : Material.matchMaterial(ConfigSectionReader.optionalString(section, "locked-icon", "BARRIER"));
        UnlockNotification notification = UnlockNotification.fromConfig(section);
        synchronized (this) {
            hideLocked = "hidden".equalsIgnoreCase(lockedDisplay);
            unlockOnObtain = section == null || ConfigSectionReader.optionalBoolean(section, "unlock-on-obtain", true);
            unlockNotification = notification;
            lockedIcon = icon != null ? icon : Material.BARRIER;
            syncVanillaBook = section != null && ConfigSectionReader.optionalBoolean(section, "sync-vanilla-book", false);
            rules = nextRules;
            invalidateIndex();
            enabled = discoveryEnabled;
        }
    }

    private RecipeUnlockRules loadRules() {
        try (var stream = plugin.getResource(TRIGGERS_FILE)) {
            if (stream == null) {
                throw new IOException("Missing bundled trigger rules");
            }
            try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return RecipeUnlockRules.read(reader);
            }
        } catch (IOException | RuntimeException e) {
            I18n.logWarning("plugin.recipe_load_failed", "file", TRIGGERS_FILE, "error", e.getMessage());
            return RecipeUnlockRules.EMPTY;
        }
    }

    public ItemStack lockedPlaceholder(Player viewer) {
        ItemStack item = new ItemStack(lockedIcon);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(I18n.getComponent("recipe-discovery.locked-name", viewer));
            meta.lore(List.of(I18n.getComponent("recipe-discovery.locked-lore", viewer)));
            item.setItemMeta(meta);
        }
        return item;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean hidesLocked() {
        return hideLocked;
    }

    public boolean isUnlockOnObtain() {
        return unlockOnObtain;
    }

    public synchronized void join(UUID playerId) {
        PlayerData existing = players.get(playerId);
        if (!enabled && existing == null) return;
        PlayerData data = existing != null ? existing : playerData(playerId);
        data.online = true;
        data.evict = false;
        if (enabled) requestLoad(playerId, data);
    }

    public synchronized void quit(UUID playerId) {
        PlayerData data = players.get(playerId);
        if (data == null) return;
        data.online = false;
        data.evict = true;
        discardIfIdle(playerId, data);
    }

    public synchronized CompletableFuture<Boolean> prepareCommand(UUID playerId) {
        PlayerData data = playerData(playerId);
        data.commandUsers++;
        return requestLoad(playerId, data);
    }

    public synchronized void releaseCommand(UUID playerId) {
        PlayerData data = players.get(playerId);
        data.commandUsers--;
        if (!data.online) data.evict = true;
        discardIfIdle(playerId, data);
    }

    /** Null means the current view already has its baseline. Do not block a region for storage. */
    public synchronized CompletableFuture<Boolean> pendingView(UUID playerId) {
        if (!enabled) return null;
        PlayerData data = playerData(playerId);
        return data.loaded ? null : requestLoad(playerId, data);
    }

    public synchronized boolean isUnlocked(UUID playerId, String typeId, String recipeId) {
        if (!enabled || playerId == null || typeId == null || recipeId == null) return true;
        PlayerData data = playerData(playerId);
        if (!data.loaded) requestLoad(playerId, data);
        return data.unlocked.contains(key(typeId, recipeId));
    }

    public boolean unlock(UUID playerId, String typeId, String recipeId) {
        return unlock(playerId, typeId, recipeId, Source.API);
    }

    public boolean unlock(UUID playerId, String typeId, String recipeId, Source source) {
        if (playerId == null || typeId == null || recipeId == null) return false;
        synchronized (this) {
            PlayerData data = playerData(playerId);
            if (!data.loaded) requestLoad(playerId, data);
            String key = key(typeId, recipeId);
            if (!data.unlocked.add(key)) return false;
            rememberChange(playerId, data, key, true);
            if (!data.loaded) {
                data.deferred.put(key, source);
                return false;
            }
        }
        fireChanged(playerId, typeId, recipeId, Action.UNLOCK, source);
        return true;
    }

    public void lock(UUID playerId, String typeId, String recipeId) {
        lock(playerId, typeId, recipeId, Source.API);
    }

    public boolean lock(UUID playerId, String typeId, String recipeId, Source source) {
        if (playerId == null || typeId == null || recipeId == null) return false;
        synchronized (this) {
            PlayerData data = playerData(playerId);
            if (!data.loaded) requestLoad(playerId, data);
            String key = key(typeId, recipeId);
            if (!data.unlocked.remove(key) && data.loaded) return false;
            rememberChange(playerId, data, key, false);
            if (!data.loaded) {
                data.deferred.put(key, source);
                return false;
            }
        }
        fireChanged(playerId, typeId, recipeId, Action.LOCK, source);
        return true;
    }

    private void rememberChange(UUID playerId, PlayerData data, String key, boolean unlocked) {
        data.changes.put(key, unlocked);
        dirtyPlayers.add(playerId);
    }

    public int unlockAll(UUID playerId) {
        return unlockAll(playerId, Source.API);
    }

    public int unlockAll(UUID playerId, Source source) {
        if (playerId == null) {
            return 0;
        }
        int count = 0;
        for (Map.Entry<String, List<String>> entry : allRecipeKeysByType().entrySet()) {
            for (String recipeId : entry.getValue()) {
                if (unlock(playerId, entry.getKey(), recipeId, source)) {
                    count++;
                }
            }
        }
        return count;
    }

    public int unlockAllOfType(UUID playerId, String typeId, Source source) {
        if (playerId == null || typeId == null) {
            return 0;
        }
        int count = 0;
        for (String recipeId : allRecipeKeysByType().getOrDefault(typeId, List.of())) {
            if (unlock(playerId, typeId, recipeId, source)) {
                count++;
            }
        }
        return count;
    }

    public int lockAll(UUID playerId, Source source) {
        if (playerId == null) {
            return 0;
        }
        int count = 0;
        for (Map.Entry<String, List<String>> entry : allRecipeKeysByType().entrySet()) {
            for (String recipeId : entry.getValue()) {
                if (lock(playerId, entry.getKey(), recipeId, source)) {
                    count++;
                }
            }
        }
        return count;
    }

    public int lockAllOfType(UUID playerId, String typeId, Source source) {
        if (playerId == null || typeId == null) {
            return 0;
        }
        int count = 0;
        for (String recipeId : allRecipeKeysByType().getOrDefault(typeId, List.of())) {
            if (lock(playerId, typeId, recipeId, source)) {
                count++;
            }
        }
        return count;
    }

    public String canonicalRecipe(String typeId, String token) {
        return RecipeIds.canonical(typeId, token, known().ids().get(typeId));
    }

    public boolean isKnownRecipe(String typeId, String recipeId) {
        if (typeId == null || recipeId == null) {
            return false;
        }
        Set<String> ids = known().ids().get(typeId);
        return ids != null && ids.contains(recipeId);
    }

    private void fireChanged(UUID playerId, String typeId, String recipeId, Action action, Source source) {
        eventSink.accept(new FarmersDelightRecipeDiscoveryEvent(playerId, typeId, recipeId, action, source));
    }

    public synchronized Set<String> unlockedOf(UUID playerId, String typeId) {
        if (playerId == null) return Set.of();
        PlayerData data = playerData(playerId);
        if (!data.loaded) requestLoad(playerId, data);
        Set<String> result = new HashSet<>();
        String prefix = typeId + " ";
        for (String entry : data.unlocked) {
            if (entry.startsWith(prefix)) result.add(entry.substring(prefix.length()));
        }
        return result;
    }

    // ------------------------------------------------------------------ obtain trigger

    public void onObtain(Player player, String itemId) {
        if (!enabled || !unlockOnObtain || player == null || itemId == null) return;
        ObtainIndex index = obtainIndex();
        ItemStack item = index.tags().isEmpty() && index.rules() == RecipeUnlockRules.EMPTY ? null : ItemUtils.createItem(itemId);
        processInventoryItem(player, item, itemId, index, false);
    }

    public void onObtain(Player player, ItemStack item) {
        if (!enabled || !unlockOnObtain || player == null || item == null) return;
        unlockObtained(player, obtainIndex().keysFor(idOf(item),
                tag -> ItemUtils.matchesCustomOrVanillaTag(item, tag)));
    }

    public void onInventoryChange(Player player, ItemStack item) {
        if (!enabled || !unlockOnObtain || item == null || item.isEmpty()) return;
        processInventoryItem(player, item, idOf(item), obtainIndex(), true);
    }

    private void processInventoryItem(Player player, ItemStack item, String itemId, ObtainIndex index,
                                      boolean includeVanillaBook) {
        Predicate<String> hasTag = tag -> ItemUtils.matchesCustomOrVanillaTag(item, tag);
        Set<String> legacy = index.keysFor(itemId, hasTag);
        RecipeUnlockRules.Matches matches = index.rules().match(itemId, hasTag,
                () -> inventoryMatcher(player.getInventory().getContents()), includeVanillaBook && index.syncVanillaBook());
        if (matches.stations().isEmpty()) {
            unlockObtained(player, legacy);
        } else {
            Set<String> stationKeys = new LinkedHashSet<>(legacy);
            stationKeys.addAll(matches.stations());
            unlockObtained(player, stationKeys);
        }
        if (!matches.vanilla().isEmpty()) {
            player.discoverRecipes(matches.vanilla());
        }
    }

    private static Predicate<String> inventoryMatcher(ItemStack[] contents) {
        Set<String> ids = new HashSet<>();
        for (ItemStack item : contents) {
            if (item != null && !item.isEmpty()) {
                ids.add(idOf(item));
            }
        }
        return selector -> selector.startsWith("#")
                ? Arrays.stream(contents).anyMatch(item -> ItemUtils.matchesCustomOrVanillaTag(item, selector))
                : ids.contains(selector);
    }

    private void unlockObtained(Player player, Set<String> keys) {
        // Collect newly-unlocked recipes and notify once per pickup (one item may unlock several). The
        // whole key is kept rather than the recipe id alone, because naming the recipe in the message
        // needs its type to find the recipe again.
        List<String> newlyUnlocked = new ArrayList<>();
        for (String key : keys) {
            int sep = key.indexOf(' ');
            if (sep <= 0) {
                continue;
            }
            String typeId = key.substring(0, sep);
            String recipeId = key.substring(sep + 1);
            if (isKnownRecipe(typeId, recipeId) && unlock(player.getUniqueId(), typeId, recipeId, Source.OBTAIN)) {
                newlyUnlocked.add(key);
            }
        }
        notifyUnlock(player, newlyUnlocked);
    }

    private void notifyUnlock(Player player, List<String> unlockedKeys) {
        UnlockNotification notification = unlockNotification;
        if (notification == UnlockNotification.OFF || player == null || unlockedKeys.isEmpty()) {
            return;
        }
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            player.getScheduler().run(plugin, ignored -> notifyUnlock(player, unlockedKeys), null);
            return;
        }
        if (notification == UnlockNotification.TOAST && RecipeDiscoveryToast.send(player, toastIcons(unlockedKeys))) {
            return;
        }
        if (unlockedKeys.size() > 1) {
            player.sendMessage(I18n.getComponent("recipe-discovery.unlocked-multi", player,
                    Map.of("count", String.valueOf(unlockedKeys.size()))));
            return;
        }
        String key = unlockedKeys.getFirst();
        int sep = key.indexOf(' ');
        String typeId = sep <= 0 ? "" : key.substring(0, sep);
        String recipeId = sep <= 0 ? key : key.substring(sep + 1);
        // Pass the item-name component so the client resolves its translation key in the player's language.
        // Use the recipe ID when the result item cannot be resolved.
        ItemStack result = resultOf(typeId, recipeId);
        Component name = result == null
                ? Component.text(recipeId)
                : ItemUtils.getDisplayComponent(result, player);
        player.sendMessage(I18n.getComponent("recipe-discovery.unlocked", player)
                .replaceText(builder -> builder.matchLiteral("{recipe}").replacement(name)));
    }

    private List<RecipeDiscoveryToast.Icons> toastIcons(List<String> keys) {
        List<RecipeDiscoveryToast.Icons> icons = new ArrayList<>(keys.size());
        Map<String, ItemStack> stations = new HashMap<>();
        for (String key : keys) {
            int sep = key.indexOf(' ');
            String typeId = key.substring(0, sep);
            ItemStack station = stations.computeIfAbsent(typeId, this::stationIcon);
            ItemStack result = resultOf(typeId, key.substring(sep + 1));
            if (station == null || station.isEmpty() || result == null || result.isEmpty()) {
                return List.of();
            }
            icons.add(new RecipeDiscoveryToast.Icons(station, result));
        }
        return icons;
    }

    private ItemStack stationIcon(String typeId) {
        if (TYPE_COOKING_POT.equals(typeId) || TYPE_CUTTING_BOARD.equals(typeId)) {
            return ItemUtils.createItem(typeId);
        }
        RecipeType type = FarmersDelightApi.get().recipeType(typeId);
        return type == null ? null : type.icon();
    }

    enum UnlockNotification {
        OFF, CHAT, TOAST;

        static UnlockNotification fromConfig(ConfigurationSection section) {
            if (section == null) {
                return TOAST;
            }
            String mode = ConfigSectionReader.optionalString(section, "notification", "toast");
            UnlockNotification configured = switch (mode.trim().toLowerCase(Locale.ROOT)) {
                case "chat" -> CHAT;
                case "toast" -> TOAST;
                default -> throw new InvalidConfigKeyException(section, "notification", mode, "chat or toast", null);
            };
            return ConfigSectionReader.optionalBoolean(section, "notify", true) ? configured : OFF;
        }
    }

    // The item a recipe produces, used to name it in the unlock message. Null when the recipe is gone or
    // the type is not one this server knows.
    private ItemStack resultOf(String typeId, String recipeId) {
        if (TYPE_COOKING_POT.equals(typeId)) {
            CookingPotRecipe recipe = plugin.getCookingPotRecipes().getRecipe(recipeId);
            if (recipe == null) {
                // getRecipe only sees the default recipes; the obtain index is built from the custom
                // groups as well, so a group-only recipe is found by walking them.
                for (CookingPotRecipe candidate : plugin.getCookingPotRecipes().getAllRecipes()) {
                    if (candidate.getId().equals(recipeId)) {
                        recipe = candidate;
                        break;
                    }
                }
            }
            return recipe == null ? null : recipe.getResult();
        }
        if (TYPE_CUTTING_BOARD.equals(typeId)) {
            CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipes().get(recipeId);
            if (recipe == null || recipe.getResults().isEmpty()) {
                return null;
            }
            return recipe.getResults().getFirst().getItem();
        }
        for (RecipeType type : FarmersDelightApi.get().recipeTypes()) {
            if (!typeId.equals(type.id())) {
                continue;
            }
            for (ViewableRecipe recipe : type.recipes()) {
                if (recipeId.equals(recipe.id())) {
                    return recipe.result();
                }
            }
            return null;
        }
        return null;
    }

    private volatile long revision;

    /** Generation of the published recipe lookup tables, including addon changes. */
    public long revision() {
        return revision;
    }

    public synchronized void invalidateIndex() {
        obtainIndex = null;
        known = null;
        revision++;
    }

    record ObtainIndex(Map<String, Set<String>> items, Map<String, Set<String>> tags,
                       RecipeUnlockRules rules, boolean syncVanillaBook) {
        Set<String> keysFor(String itemId, Predicate<String> matchesTag) {
            Set<String> exact = itemId == null ? Set.of() : items.getOrDefault(itemId, Set.of());
            if (tags.isEmpty()) return exact;
            Set<String> matching = new LinkedHashSet<>(exact);
            tags.forEach((tag, keys) -> {
                if (matchesTag.test(tag)) matching.addAll(keys);
            });
            return matching;
        }
    }

    static List<String> discoveryTags(ConfigurationSection recipe) {
        return ConfigSectionReader.optionalStringList(recipe, "discover-on-tags").stream()
                .map(String::strip)
                .map(tag -> tag.startsWith("#") ? tag.substring(1) : tag)
                .map(tag -> {
                    if (!tag.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                        throw new IllegalArgumentException("Invalid item tag in discover-on-tags: " + tag);
                    }
                    return Key.of(tag).toString();
                }).distinct().toList();
    }

    private ObtainIndex obtainIndex() {
        ObtainIndex index = obtainIndex;
        if (index != null) return index;
        synchronized (this) {
            if (obtainIndex == null) obtainIndex = buildObtainIndex();
            return obtainIndex;
        }
    }

    private ObtainIndex buildObtainIndex() {
        Map<String, Set<String>> index = new HashMap<>();
        Map<String, Set<String>> tags = new HashMap<>();
        // FarmersDelight cooking pot: result + exact-item ingredients. Walks the custom groups' recipes as
        // well as the default ones, because the books display the group-merged list — indexing only the
        // defaults would leave every group-only recipe permanently locked with no way to trigger it.
        for (CookingPotRecipe recipe : plugin.getCookingPotRecipes().getAllRecipes()) {
            String key = key(TYPE_COOKING_POT, recipe.getId());
            recipe.discoveryTags().forEach(tag -> indexItem(tags, tag, key));
            if (rules.hasStationRule(key)) continue;
            indexItem(index, idOf(recipe.getResult()), key);
            for (RecipeIngredient ingredient : recipe.getIngredients()) {
                for (String id : exactItemIds(ingredient)) {
                    indexItem(index, id, key);
                }
            }
        }
        // FarmersDelight cutting board: results + exact-item input.
        for (CuttingBoardRecipe recipe : plugin.getCuttingBoardRecipes().getRecipes().values()) {
            String key = key(TYPE_CUTTING_BOARD, recipe.getId());
            recipe.discoveryTags().forEach(tag -> indexItem(tags, tag, key));
            if (rules.hasStationRule(key)) continue;
            for (CuttingBoardRecipe.ResultEntry entry : recipe.getResults()) {
                indexItem(index, idOf(entry.getItem()), key);
            }
            for (String id : exactItemIds(recipe.getInput())) {
                indexItem(index, id, key);
            }
        }
        // Addon recipe types: result + resolved inputs.
        for (RecipeType type : FarmersDelightApi.get().recipeTypes()) {
            for (ViewableRecipe recipe : type.recipes()) {
                String key = key(type.id(), recipe.id());
                if (rules.hasStationRule(key)) continue;
                indexItem(index, idOf(recipe.result()), key);
                for (ItemStack input : recipe.inputs()) {
                    indexItem(index, idOf(input), key);
                }
            }
        }
        return new ObtainIndex(Map.copyOf(index), Map.copyOf(tags), rules, syncVanillaBook);
    }

    private static void indexItem(Map<String, Set<String>> index, String itemId, String key) {
        if (itemId != null) {
            index.computeIfAbsent(itemId, k -> new LinkedHashSet<>()).add(key);
        }
    }

    private static List<String> exactItemIds(RecipeIngredient ingredient) {
        List<String> ids = new ArrayList<>();
        collectExactItemIds(ingredient, ids);
        return ids;
    }

    private static void collectExactItemIds(RecipeIngredient ingredient, List<String> out) {
        if (ingredient instanceof RecipeIngredient.Item item) {
            out.add(String.valueOf(item.key()));
        } else if (ingredient instanceof RecipeIngredient.Choice choice) {
            for (RecipeIngredient option : choice.options()) {
                collectExactItemIds(option, out);
            }
        }
        // Tag ingredients are intentionally skipped.
    }

    private static String idOf(ItemStack item) {
        return ItemUtils.resolveItemId(item);
    }

    /**
     * Every known recipe id, grouped by type, in display order. The map and its lists are immutable and
     * shared between callers.
     */
    public Map<String, List<String>> allRecipeKeysByType() {
        return known().byType();
    }

    // Retain only registered view references when planning is active. Changing the registry drops
    // them in the same publication as the IDs, including on owner unregister.
    public ViewableRecipe planningRecipe(JumpTarget target) {
        return known().planning().get(target);
    }

    private record KnownRecipes(Map<String, List<String>> byType, Map<String, Set<String>> ids,
                                Map<JumpTarget, ViewableRecipe> planning) {
    }

    // Building this walks every default cooking pot recipe, every custom group, every cutting board recipe
    // and every addon type. Tab completion asks for it once per keystroke, so it is held until the recipe
    // set changes. Invalidation rides the hook that already drops the obtain index, which covers a
    // FarmersDelight recipe reload and every api register or unregister -- the same contract the obtain
    // index runs on, so an addon that mutates its own recipe list without telling the api is stale in both.
    private KnownRecipes known() {
        KnownRecipes cached = known;
        if (cached != null) return cached;
        synchronized (this) {
            if (known == null) known = buildKnownRecipes();
            return known;
        }
    }

    private KnownRecipes buildKnownRecipes() {
        Map<String, List<String>> byType = new HashMap<>();
        Map<String, Set<String>> ids = new HashMap<>();
        var planner = plugin.recipePlanning();
        boolean includeViews = planner != null && (planner.trackingEnabled() || planner.plannerEnabled());
        Map<JumpTarget, ViewableRecipe> planning = new HashMap<>();
        Set<String> cookingIds = new LinkedHashSet<>();
        for (CookingPotRecipe recipe : plugin.getCookingPotRecipes().getAllRecipes()) {
            cookingIds.add(recipe.getId());
        }
        put(byType, ids, TYPE_COOKING_POT, cookingIds);
        put(byType, ids, TYPE_CUTTING_BOARD, plugin.getCuttingBoardRecipes().getRecipes().keySet());
        for (RecipeType type : FarmersDelightApi.get().recipeTypes()) {
            // Ids here come from an addon. The snapshot is immutable, and the immutable collection
            // factories reject nulls, so a single null id from one addon would otherwise throw out of
            // every command and book that asks for the known recipes.
            if (type.id() == null) {
                continue;
            }
            Set<String> typeIds = new LinkedHashSet<>();
            for (ViewableRecipe recipe : type.recipes()) {
                if (recipe != null && recipe.id() != null) {
                    if (typeIds.add(recipe.id()) && includeViews) {
                        planning.put(new JumpTarget(type.id(), recipe.id()), recipe);
                    }
                }
            }
            put(byType, ids, type.id(), typeIds);
        }
        return new KnownRecipes(Map.copyOf(byType), Map.copyOf(ids), Map.copyOf(planning));
    }

    private static void put(Map<String, List<String>> byType, Map<String, Set<String>> ids,
                            String typeId, Collection<String> recipeIds) {
        byType.put(typeId, List.copyOf(recipeIds));
        ids.put(typeId, Set.copyOf(recipeIds));
    }

    // ------------------------------------------------------------------ persistence

    private static String key(String typeId, String recipeId) {
        return typeId + " " + recipeId;
    }

    private PlayerData playerData(UUID playerId) {
        return players.computeIfAbsent(playerId, ignored -> new PlayerData());
    }

    private void initializeStore() {
        synchronized (storageLock) {
            try {
                store.initialize();
                storageSucceeded();
            } catch (IOException | SQLException | RuntimeException | LinkageError failure) {
                storageFailed = true;
                reportStorageFailure(failure);
            }
        }
    }

    private CompletableFuture<Boolean> requestLoad(UUID playerId, PlayerData data) {
        if (data.loaded) return CompletableFuture.completedFuture(true);
        if (data.loading != null) return data.loading;
        if (data.retryAfter != 0 && System.nanoTime() - data.retryAfter < 0) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> ready = new CompletableFuture<>();
        data.loading = ready;
        pendingLoads.addLast(new PlayerLoad(playerId, data, ready));
        // A newly created future has no observers until it is returned. Only this load can
        // be refused here, since the existing queue is always owned by a scheduled worker.
        if (!queueLoads()) {
            pendingLoads.removeLast();
            rejectLoad(data);
            ready.complete(false);
        }
        return ready;
    }

    private void rejectLoad(PlayerData data) {
        data.loading = null;
        data.retryAfter = System.nanoTime() + RETRY_DELAY;
    }

    private boolean queueLoads() {
        if (loadQueued || pendingLoads.isEmpty()) return true;
        loadQueued = true;
        if (runAsync.test(this::drainLoads)) return true;
        loadQueued = false;
        return false;
    }

    private void drainLoads() {
        try {
            List<PlayerLoad> batch = new ArrayList<>(LOADS_PER_TASK);
            synchronized (this) {
                while (!pendingLoads.isEmpty() && batch.size() < LOADS_PER_TASK) {
                    batch.add(pendingLoads.removeFirst());
                }
            }
            loadPlayers(batch);
        } finally {
            List<CompletableFuture<Boolean>> rejected = null;
            synchronized (this) {
                loadQueued = false;
                if (!queueLoads()) {
                    rejected = new ArrayList<>(pendingLoads.size());
                    while (!pendingLoads.isEmpty()) {
                        PlayerLoad load = pendingLoads.removeFirst();
                        if (load.data().loading != load.ready()) continue;
                        rejectLoad(load.data());
                        rejected.add(load.ready());
                    }
                }
            }
            // A command or view waiting for the next batch may run arbitrary code on completion.
            if (rejected != null) rejected.forEach(future -> future.complete(false));
        }
    }

    private record Change(String key, Action action, Source source) {}
    private record Loaded(PlayerLoad request, boolean success, List<Change> changes) {}

    private void loadPlayers(List<PlayerLoad> requests) {
        List<Loaded> completed = new ArrayList<>(requests.size());
        synchronized (storageLock) {
            List<PlayerLoad> batch = new ArrayList<>(requests.size());
            synchronized (this) {
                for (PlayerLoad load : requests) {
                    if (load.data().loading != load.ready()) continue;
                    if (players.get(load.playerId()) == load.data()) {
                        batch.add(load);
                    } else {
                        load.data().loading = null;
                        completed.add(new Loaded(load, false, List.of()));
                    }
                }
            }
            if (!batch.isEmpty()) {
                Map<UUID, Set<String>> stored = null;
                try {
                    stored = store.loadBatch(batch.stream().map(PlayerLoad::playerId).toList());
                    storageSucceeded();
                } catch (IOException | SQLException | RuntimeException | LinkageError failure) {
                    storageFailed = true;
                    reportStorageFailure(failure);
                }
                synchronized (this) {
                    for (PlayerLoad load : batch) {
                        PlayerData data = load.data();
                        data.loading = null;
                        if (stored == null || players.get(load.playerId()) != data) {
                            data.retryAfter = System.nanoTime() + RETRY_DELAY;
                            completed.add(new Loaded(load, false, List.of()));
                        } else {
                            completed.add(new Loaded(load, true, mergeBaseline(load.playerId(), data,
                                    stored.getOrDefault(load.playerId(), Set.of()))));
                        }
                    }
                }
            }
        }
        // Futures and event handlers may run arbitrary callbacks. Neither lock is held here.
        for (Loaded result : completed) {
            PlayerLoad load = result.request();
            try {
                publishDeferred(load.playerId(), load.data(), result.changes());
            } catch (RuntimeException | LinkageError failure) {
                if (plugin == null) throw failure;
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not publish recipe discoveries", failure);
            } finally {
                load.ready().complete(result.success());
            }
        }
    }

    private List<Change> mergeBaseline(UUID playerId, PlayerData data, Set<String> stored) {
        List<Change> confirmed = new ArrayList<>();
        data.unlocked.clear();
        data.unlocked.addAll(stored);
        for (var entry : data.deferred.entrySet()) {
            String key = entry.getKey();
            boolean after = data.changes.get(key);
            if (stored.contains(key) == after) {
                data.changes.remove(key);
                continue;
            }
            if (after) data.unlocked.add(key);
            else data.unlocked.remove(key);
            confirmed.add(new Change(key, after ? Action.UNLOCK : Action.LOCK, entry.getValue()));
        }
        data.deferred.clear();
        if (data.changes.isEmpty()) dirtyPlayers.remove(playerId);
        data.loaded = true;
        discardIfIdle(playerId, data);
        return confirmed;
    }

    private void publishDeferred(UUID playerId, PlayerData data, List<Change> confirmed) {
        if (confirmed.isEmpty() || plugin != null && !plugin.isEnabled()) return;
        List<String> obtained = new ArrayList<>();
        for (Change change : confirmed) {
            int split = change.key().indexOf(' ');
            fireChanged(playerId, change.key().substring(0, split), change.key().substring(split + 1),
                    change.action(), change.source());
            if (change.source() == Source.OBTAIN && change.action() == Action.UNLOCK) obtained.add(change.key());
        }
        if (plugin == null || obtained.isEmpty() || !plugin.isEnabled()) return;
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) plugin.scheduler().runForEntity(player, () -> {
            synchronized (this) {
                if (!enabled || players.get(playerId) != data || !data.online) return;
                obtained.removeIf(key -> !data.unlocked.contains(key));
            }
            if (!obtained.isEmpty()) notifyUnlock(player, obtained);
        });
    }

    private void discardIfIdle(UUID playerId, PlayerData data) {
        if (data.evict && data.commandUsers == 0 && data.changes.isEmpty()) {
            players.remove(playerId, data);
        }
    }

    public synchronized void queueSave() {
        if (dirtyPlayers.isEmpty() || saveQueued) return;
        saveQueued = true;
        if (!runAsync.test(() -> {
            try {
                save();
            } finally {
                synchronized (this) {
                    saveQueued = false;
                }
            }
        })) {
            saveQueued = false;
        }
    }

    public void save() {
        // A flush may overtake queued logins. Resolve their baseline before writing any pending edits.
        List<PlayerLoad> unresolved = new ArrayList<>();
        synchronized (this) {
            for (UUID id : dirtyPlayers) {
                PlayerData data = players.get(id);
                if (!data.loaded && !data.deferred.isEmpty()) {
                    if (data.loading == null) data.loading = new CompletableFuture<>();
                    unresolved.add(new PlayerLoad(id, data, data.loading));
                }
            }
        }
        for (int i = 0; i < unresolved.size(); i += LOADS_PER_TASK) {
            loadPlayers(unresolved.subList(i, Math.min(unresolved.size(), i + LOADS_PER_TASK)));
        }
        synchronized (storageLock) {
            Map<UUID, Map<String, Boolean>> batch = new HashMap<>();
            synchronized (this) {
                for (UUID playerId : dirtyPlayers) {
                    PlayerData data = players.get(playerId);
                    if (data.loaded) batch.put(playerId, Map.copyOf(data.changes));
                }
            }
            if (batch.isEmpty()) return;
            try {
                store.write(batch);
                writeFailed = false;
                storageReady = true;
            } catch (IOException | SQLException | RuntimeException | LinkageError failure) {
                writeFailed = true;
                reportStorageFailure(failure);
                return;
            }
            synchronized (this) {
                batch.forEach((playerId, stored) -> {
                    PlayerData data = players.get(playerId);
                    stored.forEach(data.changes::remove);
                    if (data.changes.isEmpty()) {
                        dirtyPlayers.remove(playerId);
                        discardIfIdle(playerId, data);
                    }
                });
            }
        }
    }

    private void reportStorageFailure(Throwable failure) {
        long now = System.nanoTime();
        if (nextStorageWarning != 0 && now - nextStorageWarning < 0) return;
        nextStorageWarning = now + RETRY_DELAY;
        I18n.logWarning("recipe-discovery.save_failed", "error", String.valueOf(failure.getMessage()));
    }
}
