package com.huidu.farmersdelight.util;

import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.util.BlockStateMatcherSupport.CustomState;
import net.momirealms.craftengine.core.plugin.config.KnownResourceException;
import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class SoilRuleSupport {
    private static final String PARSE_LIST_FAILED = "resource.argument.parser.list";

    // Resolved Bukkit block tags stay constant for the server's lifetime; cache them so the crop
    // grow/place hot path skips rerunning NamespacedKey.fromString + Bukkit.getTag per call.
    private static final Map<Key, Optional<Tag<Material>>> blockTagResolveCache = new ConcurrentHashMap<>();

    private SoilRuleSupport() {
    }

    public static SoilRules parseSoilRules(Map<String, Object> arguments) {
        return parseSoilRules(arguments == null ? null : arguments.get("bottom-blocks"),
                arguments == null ? null : arguments.get("bottom-block-tags"));
    }

    /** An explicit grow-on group replaces both legacy bottom lists, even when only one key is set. */
    public static SoilRules parseGrowSoilRules(Map<String, Object> arguments) {
        if (!BehaviorArgParser.hasArgument(arguments, "grow-on.blocks")
                && !BehaviorArgParser.hasArgument(arguments, "grow-on.block-tags")) {
            return parseSoilRules(arguments);
        }
        return parseSoilRules(BehaviorArgParser.getRaw(arguments, "grow-on.blocks"),
                BehaviorArgParser.getRaw(arguments, "grow-on.block-tags"));
    }

    /** Mushroom placement is independent of growth and never inherits the legacy bottom lists. */
    public static SoilRules parsePlacementSoilRules(Map<String, Object> arguments) {
        return parseSoilRules(BehaviorArgParser.getRaw(arguments, "place-on.blocks"),
                BehaviorArgParser.getRaw(arguments, "place-on.block-tags"));
    }

    private static SoilRules parseSoilRules(Object raw, Object rawTags) {
        if (raw == null && rawTags == null) {
            return new SoilRules(Set.of(), Set.of(), Set.of(), List.of(), Set.of());
        }
        Set<Key> tags = new HashSet<>();
        boolean supplied = readKeys(rawTags, "bottom-block-tags", tags);
        Set<Material> materials = new HashSet<>();
        Set<String> customBlockIds = new HashSet<>();
        List<BlockData> vanillaStates = new ArrayList<>();
        Map<String, CustomState> customStates = new HashMap<>();

        if (raw != null && !(raw instanceof Iterable<?>)) {
            throw new KnownResourceException(PARSE_LIST_FAILED, "bottom-blocks", String.valueOf(raw));
        }
        if (raw instanceof Iterable<?> iterable) {
            for (Object value : iterable) {
                supplied = true;
                if (value == null) {
                    continue;
                }
                String text = String.valueOf(value).trim();
                if (text.isEmpty()) {
                    continue;
                }

                String normalized = text.toLowerCase(Locale.ROOT);
                int colon = normalized.indexOf(':');
                int open = normalized.indexOf('[');
                if (colon >= 0 && (open < 0 || colon < open) && !normalized.startsWith("minecraft:")) {
                    CustomState state = BlockStateMatcherSupport.parseCustomState(normalized);
                    if (state == null) {
                        if (open >= 0) {
                            I18n.logWarning("soil_rule.invalid_state", "id", text);
                        } else {
                            I18n.logWarning("soil_rule.invalid_custom_id", "id", text);
                        }
                    } else if (state.properties().isEmpty()) {
                        customBlockIds.add(state.blockId().toString());
                    } else {
                        customStates.put(state.toString(), state);
                    }
                    continue;
                }

                if (open >= 0) {
                    try {
                        vanillaStates.add(Bukkit.createBlockData(normalized));
                    } catch (IllegalArgumentException | IllegalStateException invalid) {
                        I18n.logWarning("soil_rule.invalid_state", "id", text);
                    }
                    continue;
                }

                NamespacedKey key = NamespacedKey.fromString(normalized);
                Material material = key == null ? null : Registry.MATERIAL.get(key);
                if (material == null) {
                    I18n.logWarning("block_set.unknown_material", "id", text);
                } else if (!material.isBlock()) {
                    I18n.logWarning("soil_rule.non_block_material", "id", text);
                } else {
                    materials.add(material);
                }
            }
        }

        return new SoilRules(materials, tags, customBlockIds, vanillaStates,
                customStates.isEmpty() ? Set.of() : new CompiledStates(customStates), supplied);
    }

    // The public SoilRules record exposes a Set of canonical expressions. Keep the corresponding
    // matchers with that set so a reload drops them together, without a global parsing cache.
    private static final class CompiledStates extends AbstractSet<String> {
        private final Map<String, CustomState> rules;

        private CompiledStates(Map<String, CustomState> rules) {
            this.rules = Map.copyOf(rules);
        }

        @Override
        public Iterator<String> iterator() {
            return rules.keySet().iterator();
        }

        @Override
        public int size() {
            return rules.size();
        }

        @Override
        public boolean contains(Object value) {
            return rules.containsKey(value);
        }
    }

    public static boolean matches(Block block, SoilRules configuredRules) {
        if (configuredRules == null || !configuredRules.hasMatchers() || !BlockStateMatcherSupport.canRead(block)) {
            return false;
        }

        Material material = block.getType();
        if (configuredRules.materials().contains(material)) {
            return true;
        }

        for (Key configuredTag : configuredRules.tags()) {
            Tag<Material> blockTag = blockTagResolveCache
                    .computeIfAbsent(configuredTag, SoilRuleSupport::resolveBlockTag)
                    .orElse(null);
            if (blockTag != null && blockTag.isTagged(material)) {
                return true;
            }
        }

        if (BlockStateMatcherSupport.matchesVanilla(block, configuredRules.vanillaStates())) {
            return true;
        }
        if (configuredRules.customBlockIds().isEmpty() && configuredRules.customStateStrings().isEmpty()
                && configuredRules.tags().isEmpty()) {
            return false;
        }
        ImmutableBlockState configuredState = CustomBlockUtils.getState(block);
        if (configuredState == null || configuredState.isEmpty()) {
            return false;
        }
        if (!configuredRules.customBlockIds().isEmpty()
                && configuredRules.customBlockIds().contains(configuredState.owner().value().id().toString())) {
            return true;
        }
        if (configuredRules.customStateStrings() instanceof CompiledStates compiled) {
            for (CustomState rule : compiled.rules.values()) {
                if (rule.matches(configuredState)) {
                    return true;
                }
            }
        }
        if (configuredState.settings() != null) {
            Set<Key> tags = configuredState.settings().tags();
            for (Key tag : tags) {
                if (configuredRules.tags().contains(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Optional<Tag<Material>> resolveBlockTag(Key configuredTag) {
        NamespacedKey namespacedKey = NamespacedKey.fromString(configuredTag.toString());
        if (namespacedKey == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(Bukkit.getTag("blocks", namespacedKey, Material.class));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public static Set<Key> parseKeys(Map<String, Object> arguments, String key) {
        Set<Key> result = new HashSet<>();
        readKeys(arguments == null ? null : BehaviorArgParser.getRaw(arguments, key, key), key, result);
        return result;
    }

    private static boolean readKeys(Object raw, String key, Set<Key> result) {
        if (raw != null && !(raw instanceof Iterable<?>)) {
            throw new KnownResourceException(PARSE_LIST_FAILED, key, String.valueOf(raw));
        }
        if (!(raw instanceof Iterable<?> iterable)) {
            return false;
        }

        boolean supplied = false;
        for (Object value : iterable) {
            supplied = true;
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.startsWith("#")) {
                text = text.substring(1);
            }
            try {
                Key parsed = Key.of(text.toLowerCase(Locale.ROOT));
                if (BlockStateMatcherSupport.validKey(parsed.toString())) {
                    result.add(parsed);
                } else {
                    I18n.logWarning("soil_rule.invalid_tag", "tag", value);
                }
            } catch (IllegalArgumentException invalid) {
                I18n.logWarning("soil_rule.invalid_tag", "tag", value);
            }
        }
        return supplied;
    }

    public record SoilRules(
            Set<Material> materials,
            Set<Key> tags,
            Set<String> customBlockIds,
            List<BlockData> vanillaStates,
            Set<String> customStateStrings,
            boolean isConfigured
    ) {
        public SoilRules(Set<Material> materials, Set<Key> tags, Set<String> customBlockIds,
                         List<BlockData> vanillaStates, Set<String> customStateStrings) {
            this(materials, tags, customBlockIds, vanillaStates, customStateStrings, false);
        }

        public SoilRules {
            // Explicit nonempty rules disable crop defaults even when validation rejects every entry.
            isConfigured = isConfigured || !materials.isEmpty() || !tags.isEmpty()
                    || !customBlockIds.isEmpty() || !vanillaStates.isEmpty() || !customStateStrings.isEmpty();
            if (!(customStateStrings instanceof CompiledStates) && !customStateStrings.isEmpty()) {
                Map<String, CustomState> compiled = new HashMap<>();
                for (String expression : customStateStrings) {
                    if (expression == null) continue;
                    CustomState state = BlockStateMatcherSupport.parseCustomState(expression.toLowerCase(Locale.ROOT));
                    if (state != null) {
                        compiled.put(expression, state);
                    }
                }
                customStateStrings = new CompiledStates(compiled);
            }
        }

        private boolean hasMatchers() {
            return !materials.isEmpty()
                    || !tags.isEmpty()
                    || !customBlockIds.isEmpty()
                    || !vanillaStates.isEmpty()
                    || !customStateStrings.isEmpty();
        }
    }
}
