package com.huidu.farmersdelight.util;

import net.momirealms.craftengine.core.block.ImmutableBlockState;
import net.momirealms.craftengine.core.block.property.Property;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Shared parsing and matching for configured block states. */
public final class BlockStateMatcherSupport {

    private static final Pattern KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private BlockStateMatcherSupport() {
    }

    /** Check before any vanilla or CraftEngine state read, including reads of neighbouring blocks. */
    public static boolean canRead(Block block) {
        World world = block == null ? null : block.getWorld();
        if (world == null) {
            return false;
        }
        int chunkX = block.getX() >> 4;
        int chunkZ = block.getZ() >> 4;
        return (Bukkit.getServer() == null || Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ))
                && world.isChunkLoaded(chunkX, chunkZ);
    }

    public static boolean matchesVanilla(Block block, Collection<BlockData> rules) {
        if (rules.isEmpty()) {
            return false;
        }
        BlockData current = block.getBlockData();
        for (BlockData rule : rules) {
            // Only the argument to matches retains the subset of explicitly configured properties.
            if (current.matches(rule)) {
                return true;
            }
        }
        return false;
    }

    public static boolean validKey(String id) {
        return id != null && KEY.matcher(id).matches();
    }

    public record CustomState(Key blockId, Map<String, String> properties) {
        public boolean matches(ImmutableBlockState state) {
            return state != null && !state.isEmpty() && state.owner() != null && state.owner().matchesKey(blockId)
                    && matchesProperties(state, properties);
        }

        @Override
        public String toString() {
            if (properties.isEmpty()) {
                return blockId.toString();
            }
            StringJoiner result = new StringJoiner(",", blockId + "[", "]");
            properties.forEach((name, value) -> result.add(name + "=" + value));
            return result.toString();
        }
    }

    /** Compiles an id and its optional property subset once when reading the configuration. */
    public static CustomState parseCustomState(String raw) {
        if (raw == null) {
            return null;
        }
        int open = raw.indexOf('[');
        String id = open < 0 ? raw : raw.substring(0, open);
        if (!validKey(id)) {
            return null;
        }
        if (open < 0) {
            return new CustomState(Key.of(id), Map.of());
        }
        if (!raw.endsWith("]")) {
            return null;
        }
        String body = raw.substring(open + 1, raw.length() - 1).trim();
        if (body.isEmpty()) {
            return new CustomState(Key.of(id), Map.of());
        }
        if (body.indexOf('[') >= 0 || body.indexOf(']') >= 0) {
            return null;
        }
        Map<String, String> properties = new TreeMap<>();
        for (String pair : body.split(",", -1)) {
            String[] parts = pair.split(pair.contains("=") ? "=" : ":", 2);
            if (parts.length != 2) {
                return null;
            }
            // CE string properties can distinguish HOT from hot. Callers with case-insensitive
            // configuration normalize their expressions before parsing.
            String name = parts[0].trim();
            String value = parts[1].trim();
            if (name.isEmpty() || value.isEmpty() || properties.put(name, value) != null) {
                return null;
            }
        }
        return new CustomState(Key.of(id), Collections.unmodifiableMap(properties));
    }

    public static boolean matchesProperties(ImmutableBlockState state, Map<String, String> requiredProperties) {
        if (requiredProperties.isEmpty()) {
            return true;
        }
        for (Map.Entry<String, String> entry : requiredProperties.entrySet()) {
            Property<?> property = state.owner().value().getProperty(entry.getKey());
            if (property == null) {
                property = state.getProperty(entry.getKey());
            }
            if (property == null) {
                for (Property<?> candidate : state.getProperties()) {
                    if (candidate.name().equalsIgnoreCase(entry.getKey())) {
                        property = candidate;
                        break;
                    }
                }
            }
            if (property == null || !matchesValue(state, property, entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static <T extends Comparable<T>> boolean matchesValue(ImmutableBlockState state, Property<T> property,
                                                                  String required) {
        T actual = state.getNullable(property);
        if (actual == null) {
            return false;
        }
        T expected = property.valueByName(required);
        return expected != null ? expected.equals(actual) : property.valueName(actual).equalsIgnoreCase(required);
    }
}
