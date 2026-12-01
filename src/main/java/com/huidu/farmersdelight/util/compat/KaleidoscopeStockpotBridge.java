package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CookingPotRecipeManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.CommonTagResolver;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.EventExecutor;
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

/**
 * Lets the Kaleidoscope Cookery stockpot cook FarmersDelight cooking-pot recipes when its own registry matched
 * nothing. The KC event and recipe classes are reached reflectively because the other plugin is not a build
 * dependency; the listener is registered by class name and only exists while the KC plugin and the switch are
 * both present.
 */
final class KaleidoscopeStockpotBridge {

    private static final String EVENT_CLASS =
            "net.kaleidoscope.cookery.api.event.StockpotMatchRecipeEvent$Post";
    private static final String API_CLASS = "net.kaleidoscope.cookery.api.KaleidoscopeCookeryAPI";
    private static final String FLEX_RECIPE_CLASS = "net.kaleidoscope.cookery.recipe.FlexFoodRecipe";
    private static final String APPLIANCE_CLASS = "net.kaleidoscope.cookery.recipe.ApplianceType";
    private static final String KEY_CLASS = "net.momirealms.craftengine.core.util.Key";

    private static final AtomicBoolean warnedFailure = new AtomicBoolean();

    // The executor runs on whichever region thread owns the stockpot; sync() writes these from the main
    // thread during enable/reload, so readers need the volatile hand-off instead of relying on x86 ordering.
    private static volatile FarmersDelightPlugin plugin;
    private static volatile Plugin kaleidoscopePlugin;
    private static volatile Listener listener;
    private static volatile Class<?> eventClass;
    private static Class<?> keyClass;
    private static Class<?> flexClass;
    private static Class<?> applianceClass;
    private static volatile Method rawOutput;
    private static volatile Method ingredients;
    private static volatile Method soupBase;
    private static volatile Method setOutput;
    private static volatile Method flexOf;
    private static volatile Method keyOf;
    private static volatile Object stockpotAppliance;
    private static volatile Object applianceFoods;
    private static volatile Method registerFoodsBatch;
    private static volatile Method unregisterFoodsBatch;
    private static volatile Method registerFood;
    private static volatile Method unregisterFood;
    private static volatile boolean unregisterFoodUsesKey;
    private static volatile Method isFoodAllowed;
    private static final Set<String> contributedFoods = new LinkedHashSet<>();
    // The whitelist is rebuilt from the published recipe set, so only a new generation needs another pass.
    private static long refreshedGeneration = Long.MIN_VALUE;

    private KaleidoscopeStockpotBridge() {
    }

    /** Registers or drops the event listener for the current KC plugin instance and switch state. */
    static synchronized void sync(FarmersDelightPlugin plugin, Plugin kaleidoscopePlugin, boolean enabled) {
        if (!enabled || plugin == null || kaleidoscopePlugin == null || !kaleidoscopePlugin.isEnabled()) {
            shutdown();
            return;
        }
        if (listener != null && kaleidoscopePlugin == KaleidoscopeStockpotBridge.kaleidoscopePlugin) {
            return;
        }
        shutdown();
        try {
            ClassLoader loader = kaleidoscopePlugin.getClass().getClassLoader();
            Class<?> event = Class.forName(EVENT_CLASS, false, loader);
            Class<?> key = Class.forName(KEY_CLASS, false, loader);
            Class<?> flex = Class.forName(FLEX_RECIPE_CLASS, false, loader);
            Class<?> appliance = Class.forName(APPLIANCE_CLASS, false, loader);
            Method raw = event.getMethod("rawOutput");
            Method ingredientMethod = event.getMethod("ingredients");
            Method soup = event.getMethod("soupBase");
            Method output = event.getMethod("setOutput", flex, int.class);
            Method flexFactory = flex.getMethod("of", key, key, appliance, Map.class, List.class, key,
                    boolean.class, boolean.class, int.class, int.class);
            Method keyFactory = key.getMethod("of", String.class);
            Class<?> api = Class.forName(API_CLASS, false, loader);
            Object foods = api.getMethod("applianceFoods").invoke(null);
            Method registerBatch = null;
            Method unregisterBatch = null;
            Method registerOne = null;
            Method unregisterOne = null;
            boolean unregisterOneUsesKey = false;
            try {
                registerBatch = foods.getClass().getMethod("registerAll", appliance, Collection.class);
                unregisterBatch = foods.getClass().getMethod("unregisterAll", appliance, Collection.class);
            } catch (NoSuchMethodException newerPerFoodApi) {
                registerOne = foods.getClass().getMethod("register", appliance, String.class);
                try {
                    unregisterOne = foods.getClass().getMethod("unregister", appliance, String.class);
                } catch (NoSuchMethodException keyOnlyUnregister) {
                    // KC accepts a String for register and a Key for unregister.
                    unregisterOne = foods.getClass().getMethod("unregister", appliance, key);
                    unregisterOneUsesKey = true;
                }
            }
            Method allowed = foods.getClass().getMethod("isAllowed", appliance, String.class);
            Object stockpot = null;
            for (Object constant : appliance.getEnumConstants()) {
                if ("STOCKPOT".equals(String.valueOf(constant))) {
                    stockpot = constant;
                    break;
                }
            }
            if (stockpot == null) {
                shutdown();
                return;
            }
            Listener newListener = new Listener() {
            };
            EventExecutor executor = (ignored, eventObject) -> handle(eventObject);
            @SuppressWarnings("unchecked")
            Class<? extends Event> typedEvent = (Class<? extends Event>) event;
            Bukkit.getPluginManager().registerEvent(typedEvent, newListener, EventPriority.NORMAL, executor,
                    plugin, false);
            KaleidoscopeStockpotBridge.plugin = plugin;
            KaleidoscopeStockpotBridge.kaleidoscopePlugin = kaleidoscopePlugin;
            listener = newListener;
            eventClass = event;
            keyClass = key;
            flexClass = flex;
            applianceClass = appliance;
            rawOutput = raw;
            ingredients = ingredientMethod;
            soupBase = soup;
            setOutput = output;
            flexOf = flexFactory;
            keyOf = keyFactory;
            stockpotAppliance = stockpot;
            applianceFoods = foods;
            registerFoodsBatch = registerBatch;
            unregisterFoodsBatch = unregisterBatch;
            registerFood = registerOne;
            unregisterFood = unregisterOne;
            unregisterFoodUsesKey = unregisterOneUsesKey;
            isFoodAllowed = allowed;
            warnedFailure.set(false);
        } catch (ClassNotFoundException versionWithoutEvent) {
            // An older Kaleidoscope build has no match event; the rest of the integration still works.
            shutdown();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            shutdown();
            if (warnedFailure.compareAndSet(false, true)) {
                I18n.logWarning("plugin.kaleidoscope_stockpot_failed", "error", String.valueOf(failure));
            }
        }
    }

    /** Removes the listener; safe to call repeatedly and when KC was disabled before FarmersDelight. */
    static synchronized void shutdown() {
        clearAllowedFoods();
        if (listener != null) {
            HandlerList.unregisterAll(listener);
        }
        plugin = null;
        kaleidoscopePlugin = null;
        listener = null;
        eventClass = null;
        keyClass = null;
        flexClass = null;
        applianceClass = null;
        rawOutput = null;
        ingredients = null;
        soupBase = null;
        setOutput = null;
        flexOf = null;
        keyOf = null;
        stockpotAppliance = null;
        applianceFoods = null;
        registerFoodsBatch = null;
        unregisterFoodsBatch = null;
        registerFood = null;
        unregisterFood = null;
        unregisterFoodUsesKey = false;
        isFoodAllowed = null;
    }

    private static void handle(Event event) {
        FarmersDelightPlugin current = plugin;
        if (current == null || !current.isEnabled() || event.getClass() != eventClass) {
            return;
        }
        try {
            if (rawOutput.invoke(event) != null) {
                return;
            }
            List<?> keys = (List<?>) ingredients.invoke(event);
            if (keys == null || keys.isEmpty()) {
                return;
            }
            List<String> itemIds = new ArrayList<>(keys.size());
            for (Object key : keys) {
                itemIds.add(String.valueOf(key));
            }
            CookingPotRecipe recipe = current.getCookingPotRecipes().findMatchingRecipeByItemIds(itemIds);
            if (recipe == null) {
                return;
            }
            String resultId = ItemUtils.resolveItemId(recipe.getResult());
            if (resultId == null) {
                return;
            }
            ItemStack resultStack = recipe.getResult();
            if (resultStack == null || resultStack.getType().isAir()) {
                return;
            }
            ItemStack container = recipe.getContainer();
            String carrierId = container == null || container.getType().isAir()
                    ? null : ItemUtils.resolveItemId(container);
            Map<Object, Integer> perfect = new LinkedHashMap<>();
            for (Object key : keys) {
                perfect.merge(key, 1, Integer::sum);
            }
            Object resultKey = keyOf.invoke(null, resultId);
            Object carrierKey = carrierId == null ? null : keyOf.invoke(null, carrierId);
            Object recipeKey = keyOf.invoke(null, recipeKey(recipe));
            Object soup = soupBase.invoke(event);
            List<Object> liquids = soup == null ? List.of() : List.of(soup);
            Object flexRecipe = flexOf.invoke(null, recipeKey, resultKey, stockpotAppliance, perfect, liquids,
                    carrierKey, false, false, Math.max(1, recipe.getCookTime()), 0);
            setOutput.invoke(event, flexRecipe, Math.max(1, resultStack.getAmount()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            if (warnedFailure.compareAndSet(false, true)) {
                I18n.logWarning("plugin.kaleidoscope_stockpot_failed", "error", String.valueOf(failure));
            }
        }
    }

    /**
     * Registers the FarmersDelight cooking-pot ingredient ids in KC's stockpot input whitelist. KC checks that
     * whitelist before an item may enter the pot, so the event listener alone would never be reached for them.
     */
    static synchronized void refreshAllowedFoods(FarmersDelightPlugin current) {
        if (current == null || !current.isEnabled() || listener == null || applianceFoods == null) {
            clearAllowedFoods();
            return;
        }
        try {
            CookingPotRecipeManager manager = current.getCookingPotRecipes();
            long generation = manager.recipeGeneration();
            if (generation == refreshedGeneration) {
                return;
            }
            Set<String> wanted = collectStockpotFoodIds(manager);
            List<String> toRegister = new ArrayList<>();
            for (String id : wanted) {
                try {
                    if (Boolean.TRUE.equals(isFoodAllowed.invoke(applianceFoods, stockpotAppliance, id))) {
                        continue;
                    }
                    toRegister.add(id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Skip ids KC cannot resolve.
                }
            }
            List<String> stale = new ArrayList<>();
            for (String id : List.copyOf(contributedFoods)) {
                if (!wanted.contains(id)) {
                    stale.add(id);
                }
            }
            registerFoodIds(toRegister);
            unregisterFoodIds(stale);
            refreshedGeneration = generation;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            if (warnedFailure.compareAndSet(false, true)) {
                I18n.logWarning("plugin.kaleidoscope_stockpot_failed", "error", String.valueOf(failure));
            }
        }
    }

    private static void registerFoodIds(List<String> ids) throws ReflectiveOperationException {
        if (ids.isEmpty()) {
            return;
        }
        List<String> accepted = new ArrayList<>(ids.size());
        if (registerFoodsBatch != null) {
            List<Object> keys = new ArrayList<>(ids.size());
            for (String id : ids) {
                try {
                    keys.add(keyOf.invoke(null, id));
                    accepted.add(id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Skip ids KC cannot resolve.
                }
            }
            if (keys.isEmpty()) {
                return;
            }
            registerFoodsBatch.invoke(applianceFoods, stockpotAppliance, keys);
        } else if (registerFood != null) {
            for (String id : ids) {
                try {
                    registerFood.invoke(applianceFoods, stockpotAppliance, id);
                    accepted.add(id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Skip ids KC cannot resolve.
                }
            }
        } else {
            return;
        }
        contributedFoods.addAll(accepted);
    }

    private static void unregisterFoodIds(List<String> ids) throws ReflectiveOperationException {
        if (ids.isEmpty()) {
            return;
        }
        List<String> accepted = new ArrayList<>(ids.size());
        if (unregisterFoodsBatch != null) {
            List<Object> keys = new ArrayList<>(ids.size());
            for (String id : ids) {
                try {
                    keys.add(keyOf.invoke(null, id));
                    accepted.add(id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Ignore ids KC no longer owns.
                }
            }
            if (keys.isEmpty()) {
                return;
            }
            unregisterFoodsBatch.invoke(applianceFoods, stockpotAppliance, keys);
        } else if (unregisterFood != null) {
            for (String id : ids) {
                try {
                    unregisterOne(id);
                    accepted.add(id);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Ignore ids KC no longer owns.
                }
            }
        } else {
            return;
        }
        contributedFoods.removeAll(accepted);
    }

    private static void unregisterOne(String id) throws ReflectiveOperationException {
        if (unregisterFoodUsesKey) {
            Object key = keyOf.invoke(null, id);
            unregisterFood.invoke(applianceFoods, stockpotAppliance, key);
        } else {
            unregisterFood.invoke(applianceFoods, stockpotAppliance, id);
        }
    }

    /** Drops the ids this bridge added to KC's stockpot whitelist, leaving KC's own entries alone. */
    static synchronized void clearAllowedFoods() {
        boolean canUnregister = unregisterFoodsBatch != null || unregisterFood != null;
        if (applianceFoods != null && canUnregister && stockpotAppliance != null
                && keyOf != null && !contributedFoods.isEmpty()) {
            if (unregisterFoodsBatch != null) {
                List<Object> keys = new ArrayList<>(contributedFoods.size());
                for (String id : List.copyOf(contributedFoods)) {
                    try {
                        keys.add(keyOf.invoke(null, id));
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Ignore ids that cannot be converted.
                    }
                }
                if (!keys.isEmpty()) {
                    try {
                        unregisterFoodsBatch.invoke(applianceFoods, stockpotAppliance, keys);
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Ignore stale registrations.
                    }
                }
            } else {
                for (String id : List.copyOf(contributedFoods)) {
                    try {
                        unregisterOne(id);
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        // Ignore stale registrations.
                    }
                }
            }
        }
        contributedFoods.clear();
        refreshedGeneration = Long.MIN_VALUE;
    }

    private static Set<String> collectStockpotFoodIds(CookingPotRecipeManager manager) {
        Set<String> ids = new LinkedHashSet<>();
        for (CookingPotRecipe recipe : manager.getAllRecipes()) {
            for (RecipeIngredient ingredient : recipe.getIngredients()) {
                collectIngredient(ingredient, manager, ids);
            }
        }
        return ids;
    }

    private static void collectIngredient(RecipeIngredient ingredient, CookingPotRecipeManager manager,
                                          Set<String> ids) {
        if (ingredient instanceof RecipeIngredient.Item item) {
            addFoodId(item.key().toString(), ids);
        } else if (ingredient instanceof RecipeIngredient.Choice choice) {
            for (RecipeIngredient option : choice.options()) {
                collectIngredient(option, manager, ids);
            }
        } else if (ingredient instanceof RecipeIngredient.Tag tag) {
            Set<String> members = CommonTagResolver.getMembers(tag.key());
            if (members.isEmpty()) {
                members = manager.getVanillaItemIdsByTag(tag.key());
            }
            for (String member : members) {
                String id = stockpotFoodId(member);
                if (id != null && !isExcluded(id, tag)) {
                    ids.add(id);
                }
            }
        }
    }

    private static boolean isExcluded(String id, RecipeIngredient.Tag tag) {
        for (var excluded : tag.excludedItems()) {
            if (id.equals(stockpotFoodId(excluded.toString()))) {
                return true;
            }
        }
        if (tag.excludedTags().isEmpty()) {
            return false;
        }
        Set<String> itemTags = CommonTagResolver.getTagsForItemId(id);
        for (var excludedTag : tag.excludedTags()) {
            if (itemTags.contains(excludedTag.toString())) {
                return true;
            }
        }
        return false;
    }

    private static void addFoodId(String raw, Set<String> ids) {
        String id = stockpotFoodId(raw);
        if (id != null) {
            ids.add(id);
        }
    }

    /** Normalizes a FarmersDelight recipe id into the item id KC stores in its whitelist. */
    static String stockpotFoodId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("craftengine:")) {
            id = id.substring("craftengine:".length());
        }
        return id.indexOf(':') > 0 && !id.startsWith("#") ? id : null;
    }

    static String recipeKey(CookingPotRecipe recipe) {
        String id = recipe.getId() == null ? "unknown" : recipe.getId().toLowerCase(Locale.ROOT);
        StringBuilder path = new StringBuilder("kc_");
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            path.append((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '/'
                    ? c : '_');
        }
        return "farmersdelight:" + path;
    }
}
