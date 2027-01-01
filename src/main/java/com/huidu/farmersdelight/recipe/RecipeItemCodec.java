package com.huidu.farmersdelight.recipe;

import com.google.gson.JsonElement;
import com.huidu.farmersdelight.api.compat.ce.CeItemInterop;
import com.huidu.farmersdelight.util.ItemUtils;
import net.momirealms.craftengine.bukkit.item.BukkitItem;
import net.momirealms.craftengine.bukkit.item.BukkitItemManager;
import net.momirealms.craftengine.bukkit.util.ItemStackUtils;
import net.momirealms.craftengine.core.item.component.DataComponentKeys;
import net.momirealms.craftengine.core.plugin.CraftEngine;
import net.momirealms.craftengine.core.util.GsonHelper;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.Tag;
import net.momirealms.craftengine.proxy.minecraft.nbt.TagParserProxy;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serialization support so recipe results and containers keep the full NBT of a real item (custom
 * components, MMOItems data) instead of being flattened to an id + count.
 */
public final class RecipeItemCodec {

    // The server bundle includes the Sparrow parser. Maven distributions can expose only the proxy.
    private static final class SnbtParser {
        static final Method PARSE = resolve();

        private static Method resolve() {
            try {
                return Class.forName("net.momirealms.craftengine.core.util.TagParser")
                        .getMethod("parseTagFully", String.class);
            } catch (ReflectiveOperationException | SecurityException | LinkageError absent) {
                return null;
            }
        }
    }

    private RecipeItemCodec() {
    }

    /** Full-item base64 snapshot. */
    public static String itemToBase64(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        byte[] bytes = ItemStackUtils.toBytes(item);
        return bytes == null ? null : Base64.getEncoder().encodeToString(bytes);
    }

    // Decoded snapshots, keyed by the encoded string the recipe owns. The ingredient matcher calls this
    // on every comparison with the same constant input, and each miss is a Base64 decode plus a full
    // ItemStack deserialisation. Bounded by the number of NBT-carrying ingredients that were loaded.
    private static final Map<String, Optional<ItemStack>> DECODED = new ConcurrentHashMap<>();

    public static ItemStack itemFromBase64(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        Optional<ItemStack> cached = DECODED.computeIfAbsent(encoded, RecipeItemCodec::decodeFromBase64);
        // An empty optional caches a failed decode without constructing an item during class initialization.
        return cached.map(ItemStack::clone).orElse(null);
    }

    /** Drops the decode cache; called when the recipe set is rebuilt. */
    public static void clearDecodeCache() {
        DECODED.clear();
    }

    private static Optional<ItemStack> decodeFromBase64(String encoded) {
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded.trim());
            ItemStack item = ItemStackUtils.fromBytes(bytes);
            return (item == null || item.getType().isAir()) ? Optional.empty() : Optional.of(item);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * True when the item differs from a freshly built default of its own id, i.e. it carries extra data
     * worth a snapshot. CE custom items are excluded; their data comes from the item definition, so the
     * id alone round-trips it. External items keep a snapshot because providers may rebuild random
     * attributes or omit data added after the original item was created.
     */
    public static boolean carriesExtraData(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        if (ItemUtils.isCustomItem(item)) {
            return false;
        }
        if (ItemUtils.getNonVanillaItemId(item) != null) {
            return true;
        }
        String id = RecipeSerializer.itemIdString(item);
        ItemStack rebuilt = ItemUtils.createItem(id);
        if (rebuilt == null) {
            return false;
        }
        rebuilt.setAmount(item.getAmount());
        byte[] original = ItemStackUtils.toBytes(item);
        byte[] plain = ItemStackUtils.toBytes(rebuilt);
        return original == null || plain == null || !Arrays.equals(original, plain);
    }

    /**
     * Serialize an item for a recipe body when it needs a snapshot: {item, count?, nbt}. Returns null when
     * the plain id string + count is enough, so ordinary recipes keep the short readable form.
     */
    public static Map<String, Object> snapshotIfCustom(ItemStack item) {
        if (!carriesExtraData(item)) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("item", RecipeSerializer.itemIdString(item));
        if (item.getAmount() > 1) {
            map.put("count", item.getAmount());
        }
        map.put("nbt", itemToBase64(item));
        return map;
    }

    /**
     * Build an item from a recipe map: nbt snapshot first, then item id + count + CE-style components.
     * Returns null when nothing usable is present.
     */
    public static ItemStack deserializeItem(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        Object nbtValue = map.get("nbt");
        if (nbtValue != null) {
            ItemStack fromNbt = itemFromBase64(nbtValue.toString());
            if (fromNbt != null) {
                fromNbt.setAmount(Math.max(1, countOf(map, 1)));
                return fromNbt;
            }
        }

        Object itemValue = map.get("item");
        if (itemValue == null) {
            return null;
        }
        ItemStack item = ItemUtils.createItem(itemValue.toString());
        if (item == null) {
            return null;
        }
        item.setAmount(Math.max(1, countOf(map, 1)));

        Object componentsValue = map.get("components");
        if (componentsValue instanceof Map<?, ?> components) {
            item = applyComponents(item, coerceStringMap(components));
        }
        return item;
    }

    /**
     * Apply a CE-style components map onto a freshly built item. "(snbt) ..." and "(json) ..." prefixes
     * parse the value; plain values go through the platform converter. The parsed value is handed to CE's
     * setComponent, which dispatches on its concrete type.
     */
    public static ItemStack applyComponents(ItemStack base, Map<String, Object> components) {
        if (components == null || components.isEmpty()) {
            return base;
        }
        ItemStack working = base.clone();
        BukkitItem wrapped = BukkitItemManager.instance().wrap(working);
        for (Map.Entry<String, Object> entry : components.entrySet()) {
            Key type = Key.of(entry.getKey());
            Object value = parseComponentValue(entry.getValue());
            if (value == null) {
                continue;
            }
            if (DataComponentKeys.CUSTOM_DATA.equals(type)) {
                // custom_data carries CraftEngine's own item identity on CE items, so merge the declared
                // keys into whatever is already there instead of replacing the whole component.
                setCustomDataMerged(wrapped, value);
            } else {
                wrapped.setComponent(type, value);
            }
        }
        ItemStack result = CeItemInterop.toBukkitStack(wrapped);
        return result != null ? result : base;
    }

    private static void setCustomDataMerged(BukkitItem wrapped, Object value) {
        if (!(value instanceof CompoundTag incoming)) {
            // NMS-form SNBT result: no merging done by FD — replace the whole component.
            wrapped.setComponent(DataComponentKeys.CUSTOM_DATA, value);
            return;
        }
        CompoundTag merged = new CompoundTag();
        Tag existing = wrapped.getComponentAsSparrowTag(DataComponentKeys.CUSTOM_DATA);
        if (existing instanceof CompoundTag compound) {
            for (Map.Entry<String, Tag> entry : compound.entrySet()) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, Tag> entry : incoming.entrySet()) {
            merged.put(entry.getKey(), entry.getValue());
        }
        wrapped.setSparrowTagComponent(DataComponentKeys.CUSTOM_DATA, merged);
    }

    private static Object parseComponentValue(Object value) {
        try {
            if (value instanceof String str) {
                if (str.startsWith("(snbt) ")) {
                    return parseSnbt(str.substring("(snbt) ".length()));
                }
                if (str.startsWith("(json) ")) {
                    JsonElement element = GsonHelper.get().fromJson(str.substring("(json) ".length()), JsonElement.class);
                    return CraftEngine.instance().platform().jsonToSparrowNBT(element);
                }
            }
            return CraftEngine.instance().platform().javaToSparrowNBT(value);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object parseSnbt(String snbt) throws Exception {
        Method method = SnbtParser.PARSE;
        return method != null ? method.invoke(null, snbt) : TagParserProxy.INSTANCE.parseCompoundFully(snbt);
    }

    private static int countOf(Map<String, Object> map, int fallback) {
        Object count = map.get("count");
        if (count == null) {
            return fallback;
        }
        try {
            return Math.max(1, Integer.parseInt(count.toString()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static Map<String, Object> coerceStringMap(Map<?, ?> raw) {
        Map<String, Object> typed = new HashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                typed.put(entry.getKey().toString(), entry.getValue());
            }
        }
        return typed;
    }
}
