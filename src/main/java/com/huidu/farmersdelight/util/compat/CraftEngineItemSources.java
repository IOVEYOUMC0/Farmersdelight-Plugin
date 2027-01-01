package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.recipe.RecipeContentEpoch;
import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.core.item.ItemBuildContext;
import net.momirealms.craftengine.core.item.component.DataComponentKeys;
import net.momirealms.craftengine.core.plugin.compatibility.CompatibilityManager;
import net.momirealms.craftengine.core.plugin.compatibility.ItemSource;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.libraries.nbt.StringTag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

public final class CraftEngineItemSources {
    private final Supplier<CompatibilityManager> compatibility;
    private final Function<ItemStack, Item> wrap;
    private final Function<Item, ItemStack> unwrap;
    private final Supplier<CustomFishingItems> fishingProvider;
    private volatile CustomFishingItems fishing;
    private boolean watchingFishing;
    private final Map<String, ItemSource> bound = new ConcurrentHashMap<>();
    private volatile List<String> configured = List.of("mmoitems");
    private volatile List<ItemSource> sources = List.of();

    public CraftEngineItemSources(Supplier<CompatibilityManager> compatibility,
                                 Function<ItemStack, Item> wrap, Function<Item, ItemStack> unwrap) {
        this(compatibility, wrap, unwrap, CustomFishingItems::connect);
    }

    CraftEngineItemSources(Supplier<CompatibilityManager> compatibility, Function<ItemStack, Item> wrap,
                           Function<Item, ItemStack> unwrap, Supplier<CustomFishingItems> fishingProvider) {
        this.compatibility = compatibility;
        this.wrap = wrap;
        this.unwrap = unwrap;
        this.fishingProvider = fishingProvider;
    }

    public synchronized void configure(List<String> plugins) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        names.add("mmoitems");
        for (String plugin : plugins) {
            if (plugin != null && !plugin.isBlank()) names.add(plugin.trim().toLowerCase(Locale.ROOT));
        }
        boolean wasFishing = fishingConfigured();
        configured = List.copyOf(names);
        clear();
        if (wasFishing || fishingConfigured()) {
            refreshFishing();
        }
    }

    public synchronized void clear() {
        bound.clear();
        sources = List.of();
    }

    public boolean fishingConfigured() {
        return configured.contains(CustomFishingItems.SOURCE);
    }

    public synchronized void watchFishing(Plugin owner) {
        if (watchingFishing || !fishingConfigured()) return;
        try {
            watchingFishing = CustomFishingItems.watch(owner, () -> {
                if (fishingConfigured()) refreshFishing();
            });
        } catch (RuntimeException | LinkageError unavailable) {
            owner.getLogger().warning("CustomFishing reload events unavailable. Refresh items with /fd reload all.");
        }
    }

    // Only configuration, readiness and registry events may read the provider's mutable item map.
    public synchronized void refreshFishing() {
        try {
            fishing = fishingConfigured() ? fishingProvider.get() : null;
        } catch (RuntimeException | LinkageError unavailable) {
            fishing = null;
        }
        RecipeContentEpoch.advance();
    }

    public void bindPendingFishing() {
        if (fishing == null && fishingConfigured()) refreshFishing();
    }

    private synchronized ItemSource bind(String plugin) {
        ItemSource cached = bound.get(plugin);
        if (cached != null) return cached;
        CompatibilityManager manager = compatibility.get();
        ItemSource source = manager == null ? null : manager.getItemSource(plugin);
        // CE registers integrations during delayed enable; never remember an absent provider.
        if (source != null) {
            bound.put(plugin, source);
            List<ItemSource> ordered = new ArrayList<>(bound.values());
            ordered.sort(Comparator.comparing(ItemSource::plugin));
            sources = List.copyOf(ordered);
        }
        return source;
    }

    public ItemStack build(String itemId) {
        int separator = itemId.indexOf(':');
        if (separator <= 0 || separator == itemId.length() - 1) return null;
        String plugin = itemId.substring(0, separator).toLowerCase(Locale.ROOT);
        try {
            if (plugin.equals(CustomFishingItems.SOURCE)) {
                CustomFishingItems provider = fishing;
                if (provider == null) return null;
                String requested = itemId.substring(separator + 1);
                ItemStack built = provider.build(requested);
                // tag:false and items owned by CE or MMOItems cannot round-trip as a CustomFishing id.
                return built != null && (plugin + ":" + requested).equals(id(built)) ? built.clone() : null;
            }
            ItemSource source = bind(plugin);
            if (source == null) return null;
            Item item = source.build(itemId.substring(separator + 1), ItemBuildContext.empty());
            if (item == null || item.isEmpty()) return null;
            ItemStack built = unwrap.apply(item);
            return built == null || built.getType().isAir() ? null : built.clone();
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    public static boolean matchesId(String identity, String requested) {
        int separator = requested.indexOf(':');
        return separator > 0 && identity.equals(requested.substring(0, separator).toLowerCase(Locale.ROOT)
                + requested.substring(separator));
    }

    public static boolean isValidId(String itemId) {
        return itemId != null && itemId.matches("^[a-z0-9_]+:[A-Za-z0-9_./:-]+$");
    }

    /** An unavailable tagged ingredient has neither a usable id nor permission to match its material. */
    public record Identity(String id, Key craftEngineKey, boolean vanilla) {
        private static final Identity VANILLA = new Identity(null, null, true);
        private static final Identity UNAVAILABLE = new Identity(null, null, false);

        private static Identity external(String id) {
            return new Identity(id, null, false);
        }

        public boolean matches(String requested, String materialId) {
            String identity = vanilla ? materialId : id;
            if (identity == null) return false;
            if (vanilla || craftEngineKey != null || identity.startsWith("mmoitems:")) {
                return identity.equalsIgnoreCase(requested);
            }
            return matchesId(identity, requested);
        }
    }

    public Identity identify(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return Identity.UNAVAILABLE;
        return identify(wrap.apply(stack));
    }

    public String id(ItemStack stack) {
        return identify(stack).id();
    }

    public String id(Item item) {
        return identify(item).id();
    }

    public Identity identify(Item item) {
        if (item == null) return Identity.UNAVAILABLE;
        Key customId = item.customId().orElse(null);
        if (customId != null) return new Identity(customId.toString(), customId, false);
        try {
            if (item.hasComponent(DataComponentKeys.CUSTOM_DATA)) {
                // CE tag paths start inside custom_data. Read only identity fields, never decode the whole item.
                String legacyId = MMOItemsCompat.getItemId(item);
                if (legacyId != null) return Identity.external(legacyId);
                var marker = item.getSparrowTag("CustomFishing", "id");
                if (marker != null) {
                    if (!(marker instanceof StringTag value)) return Identity.UNAVAILABLE;
                    String id = value.getAsString();
                    CustomFishingItems provider = fishing;
                    try {
                        return provider != null && provider.accepts(id)
                                ? Identity.external(CustomFishingItems.SOURCE + ":" + id) : Identity.UNAVAILABLE;
                    } catch (RuntimeException | LinkageError unavailable) {
                        return Identity.UNAVAILABLE;
                    }
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Other providers can still identify an item when custom_data is unavailable.
        }
        try {
            for (String plugin : configured) {
                if (!plugin.equals("mmoitems") && !plugin.equals(CustomFishingItems.SOURCE)) bind(plugin);
            }
            for (ItemSource source : sources) {
                try {
                    if (source.plugin().equals("mmoitems")) continue;
                    String id = source.id(item);
                    if (id != null && !id.isBlank()) return Identity.external(source.plugin() + ":" + id);
                } catch (RuntimeException | LinkageError unavailable) {
                    // One unavailable integration must not prevent the remaining sources from identifying an item.
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return Identity.VANILLA;
        }
        return Identity.VANILLA;
    }
}
