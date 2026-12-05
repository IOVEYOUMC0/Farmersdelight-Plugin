package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Action;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Source;
import com.huidu.farmersdelight.api.recipe.RecipeType;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.ItemUtils;
import net.kyori.adventure.text.Component;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class RecipeDiscoveryManager {

    public static final String TYPE_COOKING_POT = "farmersdelight:cooking_pot";
    public static final String TYPE_CUTTING_BOARD = "farmersdelight:cutting_board";

    private static final String DATA_FILE = "recipe-discovery.yml";
    private static final String TRIGGERS_FILE = "recipes/discovery_triggers.json";

    private final FarmersDelightPlugin plugin;
    private final File dataFile;
    private final Supplier<ConfigurationSection> config;
    private final Predicate<Runnable> runAsync;
    private final Consumer<FarmersDelightRecipeDiscoveryEvent> eventSink;
    private final SnapshotWriter writer;

    @FunctionalInterface
    interface SnapshotWriter {
        void write(Path path, String yaml) throws IOException;
    }
    private volatile Map<UUID, Set<String>> diskSnapshot;
    private boolean diskLoadPending;
    private final Map<UUID, Set<String>> pendingLocks = new HashMap<>();
    // playerId -> set of "<typeId> <recipeId>" keys (space-separated; neither id contains a space).
    private final Map<UUID, Set<String>> unlocked = new ConcurrentHashMap<>();
    // Join/quit work is asynchronous; a generation lets stale tasks become no-ops after a fast reconnect.
    private final Map<UUID, Long> lifecycleVersions = new HashMap<>();
    private long lifecycleSequence;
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
    private volatile boolean notifyOnUnlock; // chat message when a recipe unlocks
    private volatile Material lockedIcon = Material.BARRIER;
    private volatile boolean dirty;
    // Players whose cache entry has to go, but only once a flush has actually written them. A failed write
    // leaves the file stale, and `unlocked` then holds the only copy of everything discovered since the last
    // successful one, so dropping the entry at quit time would throw those unlocks away for good.
    private final Set<UUID> pendingEvictions = new HashSet<>();
    // Serializes the disk-write half of save() only. The monitor that guards the unlock table must never be
    // held across file I/O: region threads call isUnlocked/unlock/ensureLoaded while a flush is running.
    private final Object writeLock = new Object();
    // Flush ordering. Snapshots are taken under the monitor, writes happen outside it, so two flushes can
    // overlap; a flush that captured an older view must not overwrite the file (or diskSnapshot) after a
    // newer flush already committed, even when it loses the writeLock race.
    private long saveSequence;      // guarded by this
    private long writtenSequence;   // guarded by this (read/updated while holding writeLock for ordering)

    public RecipeDiscoveryManager(FarmersDelightPlugin plugin) {
        this(plugin, new File(plugin.getDataFolder(), DATA_FILE),
                () -> plugin.getFirstConfigSection("recipes.discovery", "recipe-discovery"),
                task -> plugin.scheduler().tryRunAsync(task),
                event -> {
                    if (Bukkit.isPrimaryThread()) {
                        Bukkit.getPluginManager().callEvent(event);
                    } else {
                        plugin.scheduler().run(() -> Bukkit.getPluginManager().callEvent(event));
                    }
                },
                (path, yaml) -> ConfigFileUpdater.writeStringAtomically(path, yaml, true));
    }

    RecipeDiscoveryManager(FarmersDelightPlugin plugin, File dataFile, Supplier<ConfigurationSection> config,
                           Predicate<Runnable> runAsync, Consumer<FarmersDelightRecipeDiscoveryEvent> eventSink,
                           SnapshotWriter writer) {
        this.plugin = plugin;
        this.dataFile = dataFile;
        this.config = config;
        this.runAsync = runAsync;
        this.eventSink = eventSink;
        this.writer = writer;
    }

    public void load() {
        readConfig();
        // With the feature off nothing ever reads the unlock table, so parsing the whole player file at
        // boot buys nothing. It is loaded on the reload that turns the feature on instead.
        if (enabled) {
            loadData();
        }
    }

    public void reloadConfig() {
        boolean wasEnabled = enabled;
        runAsync.test(this::save);
        readConfig();
        if (enabled && !wasEnabled) {
            loadData();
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
        synchronized (this) {
            hideLocked = "hidden".equalsIgnoreCase(lockedDisplay);
            unlockOnObtain = section == null || ConfigSectionReader.optionalBoolean(section, "unlock-on-obtain", true);
            notifyOnUnlock = section == null || ConfigSectionReader.optionalBoolean(section, "notify", true);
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

    public synchronized long markJoin(UUID playerId) {
        boolean wasPending = pendingEvictions.remove(playerId);
        if (!enabled && !wasPending && !lifecycleVersions.containsKey(playerId)) {
            return 0;
        }
        return markLifecycle(playerId);
    }

    public synchronized long markQuit(UUID playerId) {
        if (!lifecycleVersions.containsKey(playerId)
                && !unlocked.containsKey(playerId) && !pendingLocks.containsKey(playerId)) {
            return 0;
        }
        long version = markLifecycle(playerId);
        retainUntilWritten(playerId, version);
        return lifecycleVersions.containsKey(playerId) ? version : 0;
    }

    private long markLifecycle(UUID playerId) {
        long version = ++lifecycleSequence;
        lifecycleVersions.put(playerId, version);
        return version;
    }

    private boolean isCurrent(UUID playerId, long version) {
        return version != 0 && lifecycleVersions.getOrDefault(playerId, 0L) == version;
    }

    public boolean isUnlocked(UUID playerId, String typeId, String recipeId) {
        if (!enabled) {
            return true;
        }
        if (playerId == null || typeId == null || recipeId == null) {
            return true;
        }
        ensureLoaded(playerId);
        Set<String> set = unlocked.get(playerId);
        return set != null && set.contains(key(typeId, recipeId));
    }

    public boolean unlock(UUID playerId, String typeId, String recipeId) {
        return unlock(playerId, typeId, recipeId, Source.API);
    }

    public synchronized boolean unlock(UUID playerId, String typeId, String recipeId, Source source) {
        if (playerId == null || typeId == null || recipeId == null) {
            return false;
        }
        // Before computeIfAbsent, or an unlock for an evicted player would start from an empty set and the
        // next flush would write that back over everything they had already discovered.
        ensureLoaded(playerId);
        Set<String> set = unlocked.computeIfAbsent(playerId, k -> ConcurrentHashMap.newKeySet());
        // add() runs after computeIfAbsent has returned, so no map bin lock is held while the event fires.
        Set<String> locks = pendingLocks.get(playerId);
        if (locks != null) locks.remove(key(typeId, recipeId));
        boolean added = set.add(key(typeId, recipeId));
        if (added) {
            dirty = true;
            fireChanged(playerId, typeId, recipeId, Action.UNLOCK, source);
        }
        return added;
    }

    public void lock(UUID playerId, String typeId, String recipeId) {
        lock(playerId, typeId, recipeId, Source.API);
    }

    public synchronized boolean lock(UUID playerId, String typeId, String recipeId, Source source) {
        if (playerId == null || typeId == null || recipeId == null) {
            return false;
        }
        ensureLoaded(playerId);
        Set<String> set = unlocked.get(playerId);
        boolean pending = diskSnapshot == null;
        if (pending) pendingLocks.computeIfAbsent(playerId, ignored -> new HashSet<>()).add(key(typeId, recipeId));
        boolean removed = set != null && set.remove(key(typeId, recipeId));
        removed |= pending;
        if (removed) {
            dirty = true;
            fireChanged(playerId, typeId, recipeId, Action.LOCK, source);
        }
        return removed;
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

    public Set<String> unlockedOf(UUID playerId, String typeId) {
        Set<String> result = new HashSet<>();
        ensureLoaded(playerId);
        Set<String> set = unlocked.get(playerId);
        if (set == null) {
            return result;
        }
        String prefix = typeId + " ";
        for (String entry : set) {
            if (entry.startsWith(prefix)) {
                result.add(entry.substring(prefix.length()));
            }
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
        if (!notifyOnUnlock || player == null || unlockedKeys.isEmpty()) {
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

    public synchronized void invalidateIndex() {
        obtainIndex = null;
        known = null;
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

    // Both views of the same snapshot: byType keeps display order for tab completion and the unlock-all
    // walks, ids answers membership without scanning a list.
    private record KnownRecipes(Map<String, List<String>> byType, Map<String, Set<String>> ids) {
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
                    typeIds.add(recipe.id());
                }
            }
            put(byType, ids, type.id(), typeIds);
        }
        return new KnownRecipes(Map.copyOf(byType), Map.copyOf(ids));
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

    private void loadData() {
        requestDiskSnapshot();
    }

    private synchronized void requestDiskSnapshot() {
        if (diskSnapshot != null || diskLoadPending) return;
        diskLoadPending = true;
        if (!runAsync.test(() -> {
            try {
                YamlConfiguration yaml = new YamlConfiguration();
                if (dataFile.exists()) yaml.load(dataFile);
                Map<UUID, Set<String>> loaded = new HashMap<>();
                for (String key : yaml.getKeys(false)) {
                    try {
                        loaded.put(UUID.fromString(key), Set.copyOf(yaml.getStringList(key)));
                    } catch (IllegalArgumentException invalidId) {
                        throw new InvalidConfigurationException("Invalid player id: " + key, invalidId);
                    }
                }
                synchronized (this) {
                    diskSnapshot = Map.copyOf(loaded);
                    for (var entry : unlocked.entrySet()) {
                        entry.getValue().addAll(mergeStoredUnlocks(loaded.getOrDefault(entry.getKey(), Set.of()),
                                pendingLocks.getOrDefault(entry.getKey(), Set.of())));
                    }
                    pendingLocks.clear();
                }
            } catch (IOException | InvalidConfigurationException failure) {
                I18n.logWarning("recipe-discovery.save_failed", "error", String.valueOf(failure.getMessage()));
            } finally {
                synchronized (this) { diskLoadPending = false; }
            }
        })) diskLoadPending = false;
    }

    static Set<String> mergeStoredUnlocks(Set<String> stored, Set<String> locks) {
        Set<String> merged = new HashSet<>(stored);
        merged.removeAll(locks);
        return merged;
    }

    /** Never reads files on the caller's thread; pending mutations are merged when the shared load completes. */
    public synchronized void ensureLoaded(UUID playerId) {
        if (playerId == null) return;
        requestDiskSnapshot();
        unlocked.computeIfAbsent(playerId, ignored -> {
            Set<String> keys = ConcurrentHashMap.newKeySet();
            Map<UUID, Set<String>> snapshot = diskSnapshot;
            if (snapshot != null) keys.addAll(snapshot.getOrDefault(playerId, Set.of()));
            return keys;
        });
    }

    public synchronized void ensureLoaded(UUID playerId, long version) {
        if (enabled && playerId != null && isCurrent(playerId, version)) ensureLoaded(playerId);
    }

    /**
     * Writes pending unlocks out and drops this player from memory, for when they leave. save merges into
     * the file rather than replacing it, so a dropped player is still there for an offline lookup to read
     * back.
     */
    public void evict(UUID playerId) {
        if (playerId == null) {
            return;
        }
        save();
        retainUntilWritten(playerId, null);
    }

    public void evict(UUID playerId, long version) {
        if (playerId == null) {
            return;
        }
        // Always flush first: a stale quit task must not discard pending unlocks when a rejoin
        // has already advanced the lifecycle version.
        save();
        retainUntilWritten(playerId, version);
    }

    /**
     * Drops a player's cached unlocks, unless the flush that should have persisted them failed.
     *
     * @param version the lifecycle version the caller evicted for, or null to skip that check
     */
    private void retainUntilWritten(UUID playerId, Long version) {
        synchronized (this) {
            if (version != null && !isCurrent(playerId, version)) {
                return;
            }
            if ((dirty || saveSequence != writtenSequence)
                    && (unlocked.containsKey(playerId) || pendingLocks.containsKey(playerId))) {
                pendingEvictions.add(playerId);
                return;
            }
            pendingEvictions.remove(playerId);
            unlocked.remove(playerId);
            lifecycleVersions.remove(playerId);
        }
    }

    /**
     * Captures the unlock table under its monitor, then serializes and writes it without that monitor.
     * Only a successfully written snapshot advances the persisted sequence.
     */
    public void save() {
        Map<UUID, Set<String>> saved;
        long sequence;
        synchronized (this) {
            if (!dirty) return;
            if (diskSnapshot == null) {
                requestDiskSnapshot();
                return;
            }
            saved = new HashMap<>(diskSnapshot);
            for (Map.Entry<UUID, Set<String>> entry : unlocked.entrySet()) {
                // An in-memory player with nothing unlocked is an explicit "everything locked" state, so the
                // stored key is cleared rather than leaving a stale list behind (null below).
                saved.put(entry.getKey(), Set.copyOf(entry.getValue()));
            }
            dirty = false;
            sequence = ++saveSequence;
        }

        synchronized (writeLock) {
            synchronized (this) {
                // A later flush already committed a newer view, and that view is a superset of this snapshot.
                if (!isNewerSnapshot(sequence, writtenSequence)) {
                    return;
                }
            }
            try {
                YamlConfiguration configuration = new YamlConfiguration();
                saved.forEach((id, keys) -> configuration.set(id.toString(),
                        keys.isEmpty() ? null : new ArrayList<>(keys)));
                writer.write(dataFile.toPath(), configuration.saveToString());
            } catch (IOException | RuntimeException e) {
                // Failed write: keep state dirty so the next flush retries. The file still holds the last
                // successful flush, which is exactly why `unlocked` must keep its entries (pendingEvictions).
                synchronized (this) { dirty = true; }
                I18n.logWarning("recipe-discovery.save_failed", "error", String.valueOf(e.getMessage()));
                return;
            }
            synchronized (this) {
                writtenSequence = sequence;
                diskSnapshot = Map.copyOf(saved);
                // The file carries everyone now, so the evictions that waited for a successful write can run. Only
                // when nothing was unlocked while the write ran: that newer state lives in `unlocked` alone, and
                // dropping it here would lose it exactly the way this bookkeeping exists to prevent.
                if (!dirty && sequence == saveSequence && !pendingEvictions.isEmpty()) {
                    for (UUID id : pendingEvictions) {
                        unlocked.remove(id);
                        lifecycleVersions.remove(id);
                    }
                    pendingEvictions.clear();
                }
            }
        }
    }

    /** Ordering rule between overlapping flushes: a snapshot may only be committed if no newer one did. */
    static boolean isNewerSnapshot(long sequence, long writtenSequence) {
        return sequence > writtenSequence;
    }
}
