package com.huidu.farmersdelight.config;

import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport.CustomState;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Bukkit;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.Lightable;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

public class HeatSourceConfig {

    private static Logger LOGGER;
    // The live lookup tables double as the target of runtime api registrations (an addon may declare heat
    // sources at any time), while region threads iterate them on the block-interaction hot paths, so the
    // collections have to tolerate concurrent reads and writes. Entries are added, never removed in place, and
    // a /fd reload builds a fresh instance, which is why copy-on-write is cheap enough here.
    private final Set<Material> vanillaBlocks = ConcurrentHashMap.newKeySet();
    private final Set<Material> vanillaLitBlocks = ConcurrentHashMap.newKeySet();
    private final Set<Tag<Material>> resolvedVanillaBlockTags = ConcurrentHashMap.newKeySet();
    private final Set<Key> customBlockTags = ConcurrentHashMap.newKeySet();
    private final Set<CustomState> customBlockStates = ConcurrentHashMap.newKeySet();
    private final Set<Material> conductors = ConcurrentHashMap.newKeySet();
    private final Set<Key> conductorTags = ConcurrentHashMap.newKeySet();
    // Unified entries, evaluated IN ORDER before the legacy lists below; the first entry that matches
    // decides. One entry carries both what to match (vanilla block / vanilla tag / CE block / CE block
    // tag, each optionally narrowed by block state) and what it means (heat source? conductor?), so a
    // negative entry placed earlier can carve a state out of a broader entry that follows it.
    private final List<HeatEntry> entries = new CopyOnWriteArrayList<>();

    public static void setLogger(Logger logger) {
        LOGGER = logger;
    }

    public void loadDefaults() {
        // Tag = "always a heat source in every state". Blocks with an on/off state are registered
        // below as explicit state matchers instead, and must NOT carry the tag in their CE config.
        addCustomBlockTag(Key.of("farmersdelight:heat_sources"));
        addVanillaBlock("minecraft:magma_block");
        addVanillaBlock("minecraft:lava_cauldron");
        addVanillaBlock("minecraft:lava");
        addVanillaBlock("minecraft:fire");
        addVanillaBlock("minecraft:soul_fire");
        addVanillaTag("minecraft:campfires");
        CustomState stove = parseBlockState("farmersdelight:stove[fire:true]");
        if (stove != null) {
            customBlockStates.add(stove);
        }
        addVanillaConductor("minecraft:hopper");
    }

    public void loadFromConfig(ConfigurationSection section) {
        if (section == null) return;

        // JavaPlugin attaches the bundled YAML as defaults. Its ordered table must not override
        // the legacy lists in a file that never defined entries. loadDefaults supplies the base rules.
        if (section.contains("entries", true)) loadEntries(section);

        for (String blockId : readList(section, "vanilla-blocks")) {
            addVanillaBlock(blockId);
        }

        for (String tagId : readList(section, "vanilla-tags")) {
            addVanillaTag(tagId);
        }

        for (String tagId : readList(section, "tags")) {
            try {
                addCustomBlockTag(Key.of(tagId));
            } catch (IllegalArgumentException e) {
                I18n.logWarning("plugin.config_value_invalid", "file", "config.yml",
                        "path", section.getCurrentPath() + ".tags", "error", "invalid tag " + tagId);
            }
        }

        for (String blockId : readList(section, "custom-blocks")) {
            try {
                CustomState matcher = parseBlockState(blockId);
                if (matcher != null) {
                    customBlockStates.add(matcher);
                    continue;
                }
            } catch (IllegalArgumentException ignored) {
                // Fall through to the same per-entry diagnostic as a malformed state expression.
            }
            {
                I18n.logWarning("plugin.config_value_invalid", "file", "config.yml",
                        "path", section.getCurrentPath() + ".custom-blocks", "error", "invalid block state " + blockId);
            }
        }

        for (String conductorId : readList(section, "conductors")) {
            addVanillaConductor(conductorId);
        }

        for (String tagId : readList(section, "conductor-tags")) {
            try {
                addConductorTag(Key.of(tagId));
            } catch (IllegalArgumentException e) {
                I18n.logWarning("plugin.config_value_invalid", "file", "config.yml",
                        "path", section.getCurrentPath() + ".conductor-tags", "error", "invalid tag " + tagId);
            }
        }
    }

    /**
     * A list read that reports a wrong value type once and keeps the rest of the section loading.
     */
    private static List<String> readList(ConfigurationSection section, String key) {
        try {
            return ConfigSectionReader.optionalStringList(section, key);
        } catch (RuntimeException invalid) {
            I18n.logWarning("plugin.config_value_invalid", "file", "config.yml",
                    "path", section.getCurrentPath() + "." + key, "error", "expected a list of ids");
            return List.of();
        }
    }

    public void addVanillaBlock(String blockId) {
        Material material = resolveVanillaBlock(blockId);
        if (material == null) warn("heat_source.invalid_vanilla_block", "id", blockId);
        else vanillaBlocks.add(material);
    }

    private static NamespacedKey vanillaKey(String id) {
        String normalized = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        return NamespacedKey.fromString(normalized.indexOf(':') >= 0 ? normalized : "minecraft:" + normalized);
    }

    Material resolveVanillaBlock(String id) {
        try {
            NamespacedKey key = vanillaKey(id);
            Material material = key == null || !"minecraft".equals(key.getNamespace())
                    ? null : Registry.MATERIAL.get(key);
            return material == null || !material.isBlock() ? null : material;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static boolean explicitlyHeatsHopper(ConfigurationSection section) {
        if (section == null) return false;
        if (section.contains("vanilla-blocks", true)) {
            NamespacedKey hopper = NamespacedKey.minecraft("hopper");
            for (String id : section.getStringList("vanilla-blocks")) {
                if (hopper.equals(vanillaKey(id))) return true;
            }
        }
        if (section.contains("vanilla-tags", true)) {
            for (String id : section.getStringList("vanilla-tags")) {
                Tag<Material> tag = resolveVanillaBlockTag(id);
                if (tag != null && tag.isTagged(Material.HOPPER)) return true;
            }
        }
        return false;
    }

    public void addVanillaTag(String tagId) {
        String normalizedTag = tagId == null ? "" : (tagId.startsWith("#") ? tagId.substring(1) : tagId)
                .trim().toLowerCase(Locale.ROOT);
        NamespacedKey tagKey = NamespacedKey.fromString(normalizedTag.indexOf(':') >= 0
                ? normalizedTag : "minecraft:" + normalizedTag);
        if (tagKey == null) {
            warn("heat_source.invalid_vanilla_block", "id", tagId);
            return;
        }
        normalizedTag = tagKey.toString();
        if (normalizedTag.equals("minecraft:campfires")) {
            // Campfires count as heat sources only when lit, so vanillaLitBlocks handles the exact campfire tag.
            // Generic tag matching would ignore lit state and substring matching would also catch unrelated tags.
            vanillaLitBlocks.add(Material.CAMPFIRE);
            vanillaLitBlocks.add(Material.SOUL_CAMPFIRE);
            return;
        }
        Tag<Material> blockTag = resolveVanillaBlockTag(tagId);
        if (blockTag != null) {
            resolvedVanillaBlockTags.add(blockTag);
        } else if (LOGGER != null) {
            LOGGER.warning(I18n.formatConsole("heat_source.invalid_vanilla_block", "id", tagId));
        }
    }

    private static Tag<Material> resolveVanillaBlockTag(String tagId) {
        String normalized = (tagId == null ? "" : (tagId.startsWith("#") ? tagId.substring(1) : tagId))
                .trim().toLowerCase(Locale.ROOT);
        if (normalized.indexOf(':') < 0) {
            normalized = "minecraft:" + normalized;
        }
        NamespacedKey key = NamespacedKey.fromString(normalized);
        if (key == null) {
            return null;
        }
        try {
            return Bukkit.getTag(Tag.REGISTRY_BLOCKS, key, Material.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public void addCustomBlockTag(Key tag) {
        if (tag != null && BlockStateMatcherSupport.validKey(tag.toString().toLowerCase(Locale.ROOT))) {
            customBlockTags.add(tag);
        } else {
            warn("plugin.config_value_invalid", "file", "config.yml", "path", "heat-sources.tags",
                    "error", "invalid tag " + tag);
        }
    }

    /**
     * Registers a CraftEngine block as a heat source, optionally only in certain states
     * ("namespace:block" or "namespace:block[fire:true]").
     *
     * @return false when the id could not be parsed
     */
    public boolean addCustomBlockState(String blockIdWithOptionalState) {
        CustomState matcher = parseBlockState(blockIdWithOptionalState);
        if (matcher == null) {
            if (LOGGER != null) {
                LOGGER.warning(I18n.formatConsole("heat_source.invalid_custom_block",
                        "id", String.valueOf(blockIdWithOptionalState)));
            }
            return false;
        }
        customBlockStates.add(matcher);
        return true;
    }

    public void addConductorTag(Key tag) {
        if (tag != null && BlockStateMatcherSupport.validKey(tag.toString().toLowerCase(Locale.ROOT))) {
            conductorTags.add(tag);
        } else {
            warn("plugin.config_value_invalid", "file", "config.yml", "path", "heat-sources.conductor-tags",
                    "error", "invalid tag " + tag);
        }
    }

    public void addVanillaConductor(String conductorId) {
        Material material = resolveVanillaBlock(conductorId);
        if (material == null) warn("heat_source.invalid_vanilla_conductor", "id", conductorId);
        else conductors.add(material);
    }

    /** One configured heat-source rule: how to match a block, and what matching it means. */
    private record HeatEntry(EntryMatcher matcher, boolean heatSource, boolean conductor) {
    }

    private interface EntryMatcher {
        boolean matches(Block block, ImmutableBlockState customState);
    }

    private record VanillaBlockMatcher(Material material, Map<String, String> states) implements EntryMatcher {
        @Override
        public boolean matches(Block block, ImmutableBlockState customState) {
            return block.getType() == material && vanillaStatesMatch(block, states);
        }
    }

    private record VanillaTagMatcher(Tag<Material> tag, Map<String, String> states) implements EntryMatcher {
        @Override
        public boolean matches(Block block, ImmutableBlockState customState) {
            return tag.isTagged(block.getType()) && vanillaStatesMatch(block, states);
        }
    }

    private record CustomBlockMatcher(CustomState delegate) implements EntryMatcher {
        @Override
        public boolean matches(Block block, ImmutableBlockState customState) {
            return customState != null && !customState.isEmpty() && delegate.matches(customState);
        }
    }

    private record CustomTagMatcher(Key tag, Map<String, String> states) implements EntryMatcher {
        @Override
        public boolean matches(Block block, ImmutableBlockState customState) {
            return customState != null && !customState.isEmpty()
                    && customState.settings() != null && customState.settings().tags().contains(tag)
                    && BlockStateMatcherSupport.matchesProperties(customState, states);
        }
    }

    // Compares the requested properties against the block's real state. Reading them out of
    // BlockData#getAsString avoids a typed cast per property (Lightable, Ageable, ...) and works for
    // any vanilla block, which is the whole point of letting the config name states at all.
    private static boolean vanillaStatesMatch(Block block, Map<String, String> required) {
        if (required.isEmpty()) {
            return true;
        }
        return statesMatch(block.getBlockData().getAsString(), required);
    }

    /** Compares requested properties without constructing a parsed state map. */
    static boolean statesMatch(String data, Map<String, String> required) {
        if (required.isEmpty()) {
            return true;
        }
        if (data == null) {
            return false;
        }
        int open = data.indexOf('[');
        if (open < 0 || !data.endsWith("]")) {
            return false;
        }
        int matched = 0;
        for (String pair : data.substring(open + 1, data.length() - 1).split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String expected = required.get(pair.substring(0, eq).trim());
            if (expected == null) {
                continue;
            }
            if (!expected.equalsIgnoreCase(pair.substring(eq + 1).trim())) {
                return false;
            }
            matched++;
        }
        return matched == required.size();
    }

    private void loadEntries(ConfigurationSection section) {
        for (Map<?, ?> raw : ConfigSectionReader.optionalMapList(section, "entries")) {
            HeatEntry entry = parseEntry(raw);
            if (entry != null) {
                entries.add(entry);
            } else {
                I18n.logWarning("plugin.config_value_invalid", "file", "config.yml",
                        "path", section.getCurrentPath() + ".entries", "error", "entry matches nothing: " + raw);
            }
        }
    }

    private HeatEntry parseEntry(Map<?, ?> raw) {
        Map<String, String> states = entryStates(raw);
        if (states == null) {
            return null;
        }
        String vanillaBlock = entryString(raw, "vanilla-block");
        String vanillaTag = entryString(raw, "vanilla-block-tag");
        String customBlock = entryString(raw, "custom-block");
        String customTag = entryString(raw, "custom-block-tag");
        boolean heatSource = entryBoolean(raw, "heat-source", true);
        boolean conductor = entryBoolean(raw, "conductor", false);

        EntryMatcher matcher = null;
        if (vanillaBlock != null) {
            Material material = resolveVanillaBlock(vanillaBlock);
            matcher = material == null ? null : new VanillaBlockMatcher(material, states);
        } else if (vanillaTag != null) {
            Tag<Material> tag = resolveVanillaBlockTag(vanillaTag);
            matcher = tag == null ? null : new VanillaTagMatcher(tag, states);
        } else if (customBlock != null) {
            CustomState delegate = parseBlockState(appendStates(customBlock, states));
            matcher = delegate == null ? null : new CustomBlockMatcher(delegate);
        } else if (customTag != null) {
            try {
                Key key = Key.of(customTag.trim().toLowerCase(Locale.ROOT));
                matcher = BlockStateMatcherSupport.validKey(key.toString()) ? new CustomTagMatcher(key, states) : null;
            } catch (IllegalArgumentException ignored) {
                matcher = null;
            }
        }

        return matcher == null ? null : new HeatEntry(matcher, heatSource, conductor);
    }

    // The CE matcher is already driven by the "id[key:value]" syntax, so a states map is folded into it
    // instead of duplicating the property-comparison logic.
    private static String appendStates(String blockId, Map<String, String> states) {
        if (states.isEmpty()) {
            return blockId;
        }
        StringBuilder builder = new StringBuilder(blockId).append('[');
        boolean first = true;
        for (Map.Entry<String, String> entry : states.entrySet()) {
            if (!first) {
                builder.append(',');
            }
            builder.append(entry.getKey()).append(':').append(entry.getValue());
            first = false;
        }
        return builder.append(']').toString();
    }

    private static String entryString(Map<?, ?> raw, String key) {
        Object value = raw.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean entryBoolean(Map<?, ?> raw, String key, boolean defaultValue) {
        Object value = raw.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value == null ? defaultValue : Boolean.parseBoolean(String.valueOf(value).trim());
    }

    // Malformed constraints invalidate the entry. Dropping them would match unrelated block states.
    private static Map<String, String> entryStates(Map<?, ?> raw) {
        if (!raw.containsKey("states")) {
            return Map.of();
        }
        if (!(raw.get("states") instanceof Map<?, ?> stateMap)) {
            return null;
        }
        Map<String, String> states = new HashMap<>();
        for (Map.Entry<?, ?> entry : stateMap.entrySet()) {
            Object value = entry.getValue();
            if (entry.getKey() == null || !(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                return null;
            }
            String name = String.valueOf(entry.getKey()).trim();
            String expected = String.valueOf(value).trim();
            if (name.isEmpty() || expected.isEmpty() || states.putIfAbsent(name, expected) != null) {
                return null;
            }
        }
        return states;
    }

    private static boolean needsCustomState(EntryMatcher matcher) {
        return matcher instanceof CustomBlockMatcher || matcher instanceof CustomTagMatcher;
    }

    private CustomState parseBlockState(String input) {
        if (input == null) {
            return null;
        }
        CustomState parsed = BlockStateMatcherSupport.parseCustomState(input.trim());
        return parsed != null && parsed.properties().isEmpty() && input.indexOf('[') >= 0 ? null : parsed;
    }

    public boolean isHeatSource(Block block) {
        return isHeatSource(block, null);
    }

    public boolean isHeatSource(Block block, ImmutableBlockState preFetchedState) {
        return classify(block, preFetchedState, true, false) == Role.HEAT_SOURCE;
    }

    public boolean isConductor(Block block) {
        return isConductor(block, null);
    }

    public boolean isConductor(Block block, ImmutableBlockState preFetchedState) {
        return classify(block, preFetchedState, false, true) == Role.CONDUCTOR;
    }

    /** A station accepts direct heat first, then optionally heat through a single conductor. */
    public boolean heatsStation(Block support, boolean allowConductors) {
        Role role = classify(support, null, true, allowConductors);
        return role == Role.HEAT_SOURCE
                || (role == Role.CONDUCTOR && support.getY() > support.getWorld().getMinHeight()
                && isHeatSource(support.getRelative(0, -1, 0)));
    }

    private enum Role { HEAT_SOURCE, CONDUCTOR, NONE }

    // A null read means the block is vanilla. Remember it across ordered entries and legacy
    // fallbacks so a miss never triggers a second lookup through the CraftEngine world proxy.
    private Role classify(Block block, ImmutableBlockState preFetchedState, boolean checkHeat, boolean checkConductor) {
        if (!BlockStateMatcherSupport.canRead(block)) {
            return Role.NONE;
        }

        ImmutableBlockState customState = preFetchedState;
        boolean customResolved = preFetchedState != null;
        for (HeatEntry entry : entries) {
            if (!customResolved && needsCustomState(entry.matcher())) {
                customState = readCustomState(block);
                customResolved = true;
            }
            if (entry.matcher().matches(block, customState)) {
                if (checkHeat && entry.heatSource()) return Role.HEAT_SOURCE;
                return checkConductor && entry.conductor() ? Role.CONDUCTOR : Role.NONE;
            }
        }

        Material blockType = block.getType();
        if (checkHeat) {
            if (vanillaBlocks.contains(blockType)) return Role.HEAT_SOURCE;
            if (vanillaLitBlocks.contains(blockType)) {
                if (block.getBlockData() instanceof Lightable lightable && lightable.isLit()) return Role.HEAT_SOURCE;
            } else {
                for (Tag<Material> tag : resolvedVanillaBlockTags) {
                    if (tag.isTagged(blockType)) return Role.HEAT_SOURCE;
                }
                if (!customBlockStates.isEmpty() || !customBlockTags.isEmpty()) {
                    if (!customResolved) {
                        customState = readCustomState(block);
                        customResolved = true;
                    }
                    if (matchesLegacyCustomState(Role.HEAT_SOURCE, customState)) return Role.HEAT_SOURCE;
                }
            }
        }

        if (!checkConductor) return Role.NONE;
        if (conductors.contains(blockType)) return Role.CONDUCTOR;
        if (conductorTags.isEmpty()) return Role.NONE;
        return matchesLegacyCustomState(Role.CONDUCTOR, customResolved ? customState : readCustomState(block))
                ? Role.CONDUCTOR : Role.NONE;
    }

    private boolean matchesLegacyCustomState(Role role, ImmutableBlockState customState) {
        if (customState == null || customState.isEmpty()) {
            return false;
        }
        if (role == Role.HEAT_SOURCE) {
            for (CustomState matcher : customBlockStates) {
                if (matcher.matches(customState)) {
                    return true;
                }
            }
        }
        Set<Key> tags = role == Role.HEAT_SOURCE ? customBlockTags : conductorTags;
        if (!tags.isEmpty() && customState.settings() != null) {
            Set<Key> blockTags = customState.settings().tags();
            for (Key tag : tags) {
                if (blockTags.contains(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    ImmutableBlockState readCustomState(Block block) {
        return CustomBlockUtils.getState(block);
    }

    private static void warn(String key, Object... args) {
        if (LOGGER != null) {
            LOGGER.warning(I18n.formatConsole(key, args));
        }
    }
}
