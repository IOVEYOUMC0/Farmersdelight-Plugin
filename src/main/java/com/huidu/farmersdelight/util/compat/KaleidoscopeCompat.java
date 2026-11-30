package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.block.HeatSources;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Optional Kaleidoscope Cookery integration: the recipe item's recorded ingredients are read from the stack, and
 * the other plugin's public registries provide item tags plus a two-way knife registry. Nothing is written into
 * that plugin's config; its runtime API is reached reflectively so the integration never becomes a build
 * dependency.
 */
public final class KaleidoscopeCompat {

    private static final String PLUGIN_NAME = "KaleidoscopeCookeryPlugin";
    private static final String API_CLASS = "net.kaleidoscope.cookery.api.KaleidoscopeCookeryAPI";
    private static final String KEY_CLASS = "net.momirealms.craftengine.core.util.Key";
    private static final String TAG_SOURCE = "farmersdelight:compat/kaleidoscope";
    private static final String CRAFTENGINE_PREFIX = "craftengine:";
    private static final String RECIPE_ITEM_ID = "kaleidoscopecookery:recipe_item_has_recipe";
    private static final String KC_STOVE_HEAT_SOURCE = "kaleidoscopecookery:stove[lit:true]";
    private static final NamespacedKey INGREDIENTS_KEY =
            new NamespacedKey("kaleidoscopecookeryplugin", "recipe_ingredients");
    private static final int MAX_INGREDIENTS = 9;
    private static final int MAX_ENCODED_LENGTH = 1024;
    // Recorded ids are CraftEngine keys written by the other plugin; a forged segment is filtered out here
    // instead of being handed to the item resolver.
    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.\\-]+:[a-z0-9_./\\-]+");

    private static volatile boolean enabled;
    private static volatile boolean autoFill;
    private static volatile boolean importItemTags;
    private static volatile boolean syncKnives;
    private static volatile boolean stockpotRecipes;
    private static volatile boolean stoveHeatSource;
    private static volatile List<String> knifeTags = List.of();
    private static volatile Set<String> importedKnives = Set.of();
    private static final AtomicBoolean warnedFailure = new AtomicBoolean();

    private static Object kaleidoscopePlugin;
    private static FarmersDelightPlugin owningPlugin;
    private static Object knifeRegistry;
    private static Method registerKnife;
    private static Method unregisterKnife;
    private static Method registeredKnifeIds;
    private static final Set<String> contributedKnives = new LinkedHashSet<>();

    private KaleidoscopeCompat() {
    }

    /** Re-reads the switches from the config and refreshes the registries the switches gate. */
    public static synchronized void refresh(FarmersDelightPlugin plugin) {
        if (plugin == null) {
            removeStoveHeatSource();
            owningPlugin = null;
            enabled = false;
            autoFill = false;
            importItemTags = false;
            syncKnives = false;
            stockpotRecipes = false;
            stoveHeatSource = false;
            knifeTags = List.of();
            clearRegistrations();
            return;
        }
        owningPlugin = plugin;
        enabled = plugin.getConfigBoolean(true, "compatibility.kaleidoscope.enabled");
        autoFill = enabled && plugin.getConfigBoolean(true, "compatibility.kaleidoscope.recipe-auto-fill");
        importItemTags = enabled && plugin.getConfigBoolean(true, "compatibility.kaleidoscope.item-tags");
        syncKnives = enabled && plugin.getConfigBoolean(true, "compatibility.kaleidoscope.knives");
        stockpotRecipes = enabled && plugin.getConfigBoolean(true, "compatibility.kaleidoscope.stockpot-recipes");
        stoveHeatSource = enabled && plugin.getConfigBoolean(true, "compatibility.kaleidoscope.stove-heat-source");
        List<String> tags = new ArrayList<>();
        for (String raw : plugin.getConfigStringList("compatibility.kaleidoscope.knife-tags")) {
            String tag = normalizeTagKey(raw);
            if (tag != null) {
                tags.add(tag);
            }
        }
        knifeTags = List.copyOf(tags);
        sync(plugin);
    }

    /**
     * Re-reads the other plugin's registries. Safe to call repeatedly and before that plugin has loaded its
     * content: it does nothing until the plugin is enabled, and each pass replaces the previous snapshot.
     */
    public static synchronized void sync(FarmersDelightPlugin plugin) {
        if (!enabled || plugin == null) {
            clearRegistrations();
            return;
        }
        Plugin other = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
        if (other == null || !other.isEnabled()) {
            clearRegistrations();
            return;
        }
        if (!importItemTags && !syncKnives && !stockpotRecipes && !stoveHeatSource) {
            clearRegistrations();
            return;
        }
        try {
            if (other != kaleidoscopePlugin) {
                contributedKnives.clear();
                knifeRegistry = null;
                registerKnife = null;
                unregisterKnife = null;
                registeredKnifeIds = null;
                kaleidoscopePlugin = other;
            }
            if (stoveHeatSource) {
                HeatSources.of(plugin).addCustomBlock(KC_STOVE_HEAT_SOURCE);
            } else {
                HeatSources.of(plugin).remove(KC_STOVE_HEAT_SOURCE);
            }
            ClassLoader loader = other.getClass().getClassLoader();
            if (importItemTags || syncKnives) {
                Class<?> api = Class.forName(API_CLASS, true, loader);
                Map<String, Set<String>> tags = readItemTags(api, loader);
                if (importItemTags) {
                    Map<String, List<String>> source = new LinkedHashMap<>();
                    tags.forEach((tag, members) -> source.put(tag, List.copyOf(members)));
                    CommonTagResolver.registerSource(TAG_SOURCE, source);
                } else {
                    CommonTagResolver.unregisterSource(TAG_SOURCE);
                }
                if (syncKnives) {
                    syncKnives(plugin, api, tags);
                } else {
                    clearKnifeRegistrations();
                    importedKnives = Set.of();
                }
            } else {
                CommonTagResolver.unregisterSource(TAG_SOURCE);
                clearKnifeRegistrations();
                importedKnives = Set.of();
            }
            KaleidoscopeStockpotBridge.sync(plugin, other, stockpotRecipes);
            warnedFailure.set(false);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            clearRegistrations();
            if (warnedFailure.compareAndSet(false, true)) {
                I18n.logWarning("plugin.kaleidoscope_sync_failed", "error", String.valueOf(failure));
            }
        }
    }

    /**
     * Refreshes the KC stockpot input whitelist from the published FarmersDelight recipes. Called after the
     * recipe managers load and again after addons finish their warmup registrations.
     */
    public static synchronized void refreshStockpotFoods(FarmersDelightPlugin plugin) {
        if (!enabled || !stockpotRecipes || plugin == null) {
            KaleidoscopeStockpotBridge.clearAllowedFoods();
            return;
        }
        KaleidoscopeStockpotBridge.refreshAllowedFoods(plugin);
    }

    /** Drops every registration this class owns; called when the config disables the integration or FD stops. */
    public static synchronized void shutdown() {
        removeStoveHeatSource();
        owningPlugin = null;
        enabled = false;
        autoFill = false;
        importItemTags = false;
        syncKnives = false;
        stockpotRecipes = false;
        stoveHeatSource = false;
        knifeTags = List.of();
        kaleidoscopePlugin = null;
        clearRegistrations();
    }

    public static boolean isAutoFillEnabled() {
        return autoFill;
    }

    /** Whether the other plugin is loaded; informational only, the item id itself is the real gate. */
    public static boolean isInstalled() {
        return Bukkit.getPluginManager().getPlugin(PLUGIN_NAME) != null;
    }

    /** True for a Kaleidoscope recipe item the integration should fill from. */
    public static boolean isRecipeItem(ItemStack stack) {
        return autoFill && stack != null && !stack.getType().isAir()
                && RECIPE_ITEM_ID.equals(ItemUtils.getCustomItemId(stack));
    }

    /** The recorded ingredient ids, or an empty list when the item carries none or the data is unusable. */
    public static List<String> ingredients(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return List.of();
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? List.of()
                : parseIngredients(meta.getPersistentDataContainer().get(INGREDIENTS_KEY, PersistentDataType.STRING));
    }

    /** True when the other plugin registered the item (or one of the configured knife tags holds it) as a knife. */
    public static boolean isImportedKnife(String itemId) {
        if (!syncKnives || itemId == null) {
            return false;
        }
        String normalized = normalizeKnifeId(itemId);
        return normalized != null && importedKnives.contains(normalized);
    }

    // Kept separate from the Bukkit read so the junk-tolerant rules stay unit-testable: the persistent data can
    // be forged by a player, so a bad segment is skipped instead of failing the whole interaction.
    static List<String> parseIngredients(String encoded) {
        if (encoded == null || encoded.isBlank() || encoded.length() > MAX_ENCODED_LENGTH) {
            return List.of();
        }
        String[] segments = encoded.split(",", MAX_INGREDIENTS + 1);
        if (segments.length > MAX_INGREDIENTS) {
            return List.of();
        }
        List<String> ids = new ArrayList<>(segments.length);
        for (String segment : segments) {
            if (ids.size() >= MAX_INGREDIENTS) {
                break;
            }
            String trimmed = segment.trim().toLowerCase(Locale.ROOT);
            if (trimmed.isEmpty() || !ITEM_ID.matcher(trimmed).matches()) {
                continue;
            }
            ids.add(trimmed);
        }
        return List.copyOf(ids);
    }

    /** The id this plugin passes to the other plugin's knife registry; null for a format it cannot accept. */
    static String toKnifeRegisterId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || id.indexOf(':') < 0) {
            return null;
        }
        if (id.startsWith(CRAFTENGINE_PREFIX) || id.startsWith("minecraft:")) {
            return id;
        }
        // Only a CraftEngine item id (one colon) is prefixed; multi-part ids such as mmoitems:type:id are skipped.
        return id.indexOf(':', id.indexOf(':') + 1) < 0 ? CRAFTENGINE_PREFIX + id : null;
    }

    /** The id used for comparisons with this plugin's own item ids: the other plugin's prefix is not part of it. */
    static String normalizeKnifeId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) {
            return null;
        }
        return id.startsWith(CRAFTENGINE_PREFIX) ? id.substring(CRAFTENGINE_PREFIX.length()) : id;
    }

    /** A common-tag member: nested tags keep their leading #, CraftEngine item prefixes are stripped. */
    static String normalizeTagMember(String raw) {
        if (raw == null) {
            return null;
        }
        String member = raw.trim().toLowerCase(Locale.ROOT);
        if (member.isEmpty()) {
            return null;
        }
        if (member.startsWith("#")) {
            String nested = normalizeTagKey(member.substring(1));
            return nested == null ? null : "#" + nested;
        }
        String id = normalizeKnifeId(member);
        return id == null || id.indexOf(':') < 0 ? null : id;
    }

    /** A tag key without a leading # and in lower case; null when nothing usable remains. */
    static String normalizeTagKey(String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        while (key.startsWith("#")) {
            key = key.substring(1);
        }
        return key.isEmpty() || key.indexOf(':') < 0 ? null : key;
    }

    private static Map<String, Set<String>> readItemTags(Class<?> api, ClassLoader loader)
            throws ReflectiveOperationException {
        Object itemTags = api.getMethod("itemTags").invoke(null);
        if (itemTags == null) {
            return Map.of();
        }
        Class<?> keyClass = Class.forName(KEY_CLASS, false, loader);
        Method keys = itemTags.getClass().getMethod("keys");
        Method members = itemTags.getClass().getMethod("members", keyClass);
        Map<String, Set<String>> tags = new LinkedHashMap<>();
        for (Object key : (Collection<?>) keys.invoke(itemTags)) {
            String tag = normalizeTagKey(key == null ? null : key.toString());
            if (tag == null) {
                continue;
            }
            Set<String> normalized = new LinkedHashSet<>();
            for (Object member : (Collection<?>) members.invoke(itemTags, key)) {
                String id = normalizeTagMember(member == null ? null : member.toString());
                if (id != null) {
                    normalized.add(id);
                }
            }
            if (!normalized.isEmpty()) {
                tags.put(tag, Set.copyOf(normalized));
            }
        }
        return tags;
    }

    private static void syncKnives(FarmersDelightPlugin plugin, Class<?> api, Map<String, Set<String>> tags)
            throws ReflectiveOperationException {
        Object registry = api.getMethod("choppingBoardKnives").invoke(null);
        if (registry == null) {
            return;
        }
        if (registry != knifeRegistry) {
            unregisterContributedKnives();
            knifeRegistry = registry;
            registerKnife = registry.getClass().getMethod("register", String.class);
            unregisterKnife = registry.getClass().getMethod("unregister", String.class);
            registeredKnifeIds = registry.getClass().getMethod("registeredIds");
        }
        Set<String> imported = new LinkedHashSet<>();
        for (Object raw : (Collection<?>) registeredKnifeIds.invoke(registry)) {
            String id = normalizeKnifeId(raw == null ? null : raw.toString());
            if (id != null) {
                imported.add(id);
            }
        }
        for (String tag : knifeTags) {
            for (String member : expandTag(tag, tags, new LinkedHashSet<>(), 0)) {
                String id = normalizeKnifeId(member);
                if (id != null) {
                    imported.add(id);
                }
            }
        }
        importedKnives = Set.copyOf(imported);
        unregisterContributedKnives();
        Set<String> ids = new LinkedHashSet<>();
        for (String id : plugin.getKnifeItemIds()) {
            addRegisterId(ids, id);
        }
        for (String tag : plugin.getKnifeTagIds()) {
            for (String member : CommonTagResolver.getMembers(tag)) {
                addRegisterId(ids, member);
            }
        }
        for (String id : ids) {
            if (Boolean.TRUE.equals(registerKnife.invoke(registry, id))) {
                contributedKnives.add(id);
            }
        }
    }

    private static Set<String> expandTag(String tag, Map<String, Set<String>> tags, Set<String> path, int depth) {
        if (depth >= 8 || tag == null || !path.add(tag)) {
            return Set.of();
        }
        Set<String> items = new LinkedHashSet<>();
        for (String member : tags.getOrDefault(tag, Set.of())) {
            if (member.startsWith("#")) {
                items.addAll(expandTag(member.substring(1), tags, path, depth + 1));
            } else {
                items.add(member);
            }
        }
        path.remove(tag);
        return items;
    }

    private static void addRegisterId(Set<String> ids, String raw) {
        String id = toKnifeRegisterId(raw);
        if (id != null) {
            ids.add(id);
        }
    }

    private static void clearRegistrations() {
        removeStoveHeatSource();
        CommonTagResolver.unregisterSource(TAG_SOURCE);
        clearKnifeRegistrations();
        importedKnives = Set.of();
        KaleidoscopeStockpotBridge.shutdown();
    }

    private static void removeStoveHeatSource() {
        if (owningPlugin != null) {
            HeatSources.of(owningPlugin).remove(KC_STOVE_HEAT_SOURCE);
        }
    }

    private static void clearKnifeRegistrations() {
        unregisterContributedKnives();
        knifeRegistry = null;
        registerKnife = null;
        unregisterKnife = null;
        registeredKnifeIds = null;
    }

    private static void unregisterContributedKnives() {
        if (contributedKnives.isEmpty()) {
            return;
        }
        Object registry = knifeRegistry;
        Method unregister = unregisterKnife;
        if (registry != null && unregister != null) {
            for (String id : new ArrayList<>(contributedKnives)) {
                try {
                    unregister.invoke(registry, id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // The other plugin may already be disabled; its registry goes away with it.
                }
            }
        }
        contributedKnives.clear();
    }
}
