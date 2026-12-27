package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.i18n.I18n;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport.CustomState;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class ConfiguredBlockSet {
    private static final String PARSE_LIST_FAILED = "resource.argument.parser.list";

    public static final ConfiguredBlockSet EMPTY =
            new ConfiguredBlockSet(Set.<Material>of(), List.<BlockData>of(), Set.<Key>of(),
                    Set.<CustomState>of(), Set.<Key>of(), Set.<Tag<Material>>of());

    private final Set<Material> materials;
    private final List<BlockData> vanillaStates;
    private final Set<Key> customIds;
    private final Set<CustomState> customStates;
    private final Set<Key> tags;
    private final Set<Tag<Material>> vanillaTags;

    private ConfiguredBlockSet(Set<Material> materials,
                               List<BlockData> vanillaStates,
                               Set<Key> customIds,
                               Set<CustomState> customStates,
                               Set<Key> tags,
                               Set<Tag<Material>> vanillaTags) {
        this.materials = materials;
        this.vanillaStates = vanillaStates;
        this.customIds = customIds;
        this.customStates = customStates;
        this.tags = tags;
        this.vanillaTags = vanillaTags;
    }

    public static ConfiguredBlockSet parse(Object rawValue) {
        if (rawValue != null && !(rawValue instanceof Iterable<?>)) {
            throw new KnownResourceException(PARSE_LIST_FAILED, "blocks", String.valueOf(rawValue));
        }
        if (!(rawValue instanceof Iterable<?> entries)) {
            return EMPTY;
        }
        // LinkedHashSet keeps the config's declaration order for callers that enumerate members
        // (e.g. the recipe GUI's catalyst slots render the list as written in blocks.yml).
        Set<Material> materials = new LinkedHashSet<>();
        List<BlockData> vanillaStates = new ArrayList<>();
        Set<Key> customIds = new LinkedHashSet<>();
        Set<CustomState> customStates = new LinkedHashSet<>();
        Set<Key> tags = new LinkedHashSet<>();
        Set<Tag<Material>> vanillaTags = new LinkedHashSet<>();
        for (Object entry : entries) {
            if (entry == null) {
                continue;
            }
            String id = String.valueOf(entry).trim();
            if (id.isEmpty()) {
                continue;
            }
            String normalized = id.toLowerCase(Locale.ROOT);
            if (normalized.charAt(0) == '#') {
                addTag(normalized, tags, vanillaTags);
            } else if (normalized.startsWith("minecraft:") || normalized.indexOf(':') < 0) {
                if (normalized.indexOf('[') >= 0) {
                    try {
                        vanillaStates.add(Bukkit.createBlockData(normalized));
                    } catch (IllegalArgumentException | IllegalStateException invalid) {
                        I18n.logWarning("block_set.invalid_state", "id", id);
                    }
                    continue;
                }
                Material material = Material.matchMaterial(normalized);
                if (material == null) {
                    I18n.logWarning("block_set.unknown_material", "id", id);
                } else if (!material.isBlock()) {
                    I18n.logWarning("block_set.non_block_material", "id", id);
                } else {
                    materials.add(material);
                }
            } else {
                if (normalized.indexOf('[') >= 0) {
                    CustomState matcher = BlockStateMatcherSupport.parseCustomState(normalized);
                    if (matcher != null) {
                        customStates.add(matcher);
                    } else {
                        I18n.logWarning("block_set.invalid_state", "id", id);
                    }
                } else if (BlockStateMatcherSupport.validKey(normalized)) {
                    customIds.add(Key.of(normalized));
                } else {
                    I18n.logWarning("block_set.invalid_custom_id", "id", id);
                }
            }
        }
        if (materials.isEmpty() && vanillaStates.isEmpty() && customIds.isEmpty()
                && customStates.isEmpty() && tags.isEmpty()) {
            return EMPTY;
        }
        return new ConfiguredBlockSet(materials, vanillaStates, customIds, customStates, tags, vanillaTags);
    }

    private static void addTag(String entry, Set<Key> tags, Set<Tag<Material>> vanillaTags) {
        String id = entry.substring(1).trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) {
            return;
        }
        if (id.indexOf(':') < 0) {
            id = "minecraft:" + id;
        }
        if (!BlockStateMatcherSupport.validKey(id)) {
            I18n.logWarning("block_set.invalid_tag", "tag", entry);
            return;
        }
        Key key = Key.of(id);
        tags.add(key);

        Tag<Material> vanillaTag = resolveVanillaTag(key);
        if (vanillaTag != null) {
            vanillaTags.add(vanillaTag);
        } else if (Key.MINECRAFT_NAMESPACE.equals(key.namespace())) {
            I18n.logWarning("block_set.unknown_tag", "tag", "#" + key);
        }
    }

    private static Tag<Material> resolveVanillaTag(Key key) {
        NamespacedKey namespacedKey = NamespacedKey.fromString(key.toString());
        if (namespacedKey == null) {
            return null;
        }
        try {
            return Bukkit.getTag(Tag.REGISTRY_BLOCKS, namespacedKey, Material.class);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            return null;
        }
    }

    public boolean isEmpty() {
        return this.materials.isEmpty() && this.vanillaStates.isEmpty() && this.customIds.isEmpty()
                && this.customStates.isEmpty() && this.tags.isEmpty();
    }

    // Concrete members (vanilla ids + CraftEngine custom block ids) in config order; tags stay
    // separate so callers expand them through their own tag lookup.
    public List<String> memberIds() {
        List<String> ids = new ArrayList<>(this.materials.size() + this.customIds.size());
        collectMemberIds(ids, true);
        return ids;
    }

    /** A display item represents the block type once, regardless of how many states are allowed. */
    public Set<String> itemIds() {
        Set<String> ids = new LinkedHashSet<>();
        collectMemberIds(ids, false);
        return ids;
    }

    private void collectMemberIds(Collection<String> ids, boolean includeStates) {
        for (Material material : this.materials) {
            ids.add(materialId(material));
        }
        for (BlockData state : this.vanillaStates) {
            ids.add(includeStates ? state.getAsString(true) : materialId(state.getMaterial()));
        }
        for (Key id : this.customIds) {
            ids.add(id.toString());
        }
        for (CustomState state : this.customStates) {
            ids.add(includeStates ? state.toString() : state.blockId().toString());
        }
    }

    private static String materialId(Material material) {
        return "minecraft:" + material.name().toLowerCase(Locale.ROOT);
    }

    public Set<Key> tags() {
        return this.tags;
    }

    public boolean contains(Block block) {
        if (isEmpty() || !BlockStateMatcherSupport.canRead(block)) {
            return false;
        }
        ImmutableBlockState state = CustomBlockUtils.getState(block);
        if (state != null && !state.isEmpty()) {
            if (this.customIds.contains(state.owner().value().id())) {
                return true;
            }
            for (CustomState customState : this.customStates) {
                if (customState.matches(state)) {
                    return true;
                }
            }
            if (this.tags.isEmpty()) {
                return false;
            }
            if (state.settings() != null) {
                for (Key tag : state.settings().tags()) {
                    if (this.tags.contains(tag)) {
                        return true;
                    }
                }
            }
            return false;
        }
        Material material = block.getType();
        if (this.materials.contains(material)) {
            return true;
        }
        if (BlockStateMatcherSupport.matchesVanilla(block, vanillaStates)) {
            return true;
        }
        for (Tag<Material> tag : this.vanillaTags) {
            if (tag.isTagged(material)) {
                return true;
            }
        }
        return false;
    }
}
