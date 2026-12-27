package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.ManagerSupport;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** A station's position table and chunk index share a lifetime and a structural lock per world. */
final class StationEntityRegistry<T> {
    private final Map<UUID, WorldIndex<T>> worlds = new ConcurrentHashMap<>();

    private static final class WorldIndex<T> {
        final Map<BlockPosKey, T> entities = new ConcurrentHashMap<>();
        final Map<BlockPosKey, T> view = Collections.unmodifiableMap(entities);
        final Map<Long, Set<BlockPosKey>> chunks = new HashMap<>();
    }

    private static long chunk(BlockPosKey pos) {
        return ManagerSupport.chunkKey(pos.x() >> 4, pos.z() >> 4);
    }

    T get(UUID worldId, BlockPosKey pos) {
        WorldIndex<T> index = worlds.get(worldId);
        return index == null ? null : index.entities.get(pos);
    }

    Map<BlockPosKey, T> inWorld(UUID worldId) {
        WorldIndex<T> index = worlds.get(worldId);
        return index == null ? Map.of() : index.view;
    }

    Iterable<UUID> worldIds() {
        return worlds.keySet();
    }

    T put(UUID worldId, BlockPosKey pos, T entity) {
        return insert(worldId, pos, entity, true);
    }

    T putIfAbsent(UUID worldId, BlockPosKey pos, T entity) {
        return insert(worldId, pos, entity, false);
    }

    private T insert(UUID worldId, BlockPosKey pos, T entity, boolean replace) {
        for (;;) {
            WorldIndex<T> index = worlds.computeIfAbsent(worldId, ignored -> new WorldIndex<>());
            synchronized (index) {
                if (worlds.get(worldId) != index) continue;
                T previous = replace ? index.entities.put(pos, entity) : index.entities.putIfAbsent(pos, entity);
                if (previous == null) {
                    index.chunks.computeIfAbsent(chunk(pos), ignored -> new HashSet<>()).add(pos);
                }
                return previous;
            }
        }
    }

    T remove(UUID worldId, BlockPosKey pos) {
        WorldIndex<T> index = worlds.get(worldId);
        if (index == null) return null;
        synchronized (index) {
            if (worlds.get(worldId) != index) return null;
            T removed = index.entities.remove(pos);
            if (removed != null) {
                long key = chunk(pos);
                Set<BlockPosKey> positions = index.chunks.get(key);
                positions.remove(pos);
                if (positions.isEmpty()) index.chunks.remove(key);
            }
            return removed;
        }
    }

    /** The unload loop removes positions from the registry while iterating this detached result. */
    Map<BlockPosKey, T> inChunk(UUID worldId, int chunkX, int chunkZ) {
        Map<BlockPosKey, T> result = new HashMap<>();
        WorldIndex<T> index = worldId == null ? null : worlds.get(worldId);
        if (index == null) return result;
        synchronized (index) {
            Set<BlockPosKey> positions = index.chunks.get(ManagerSupport.chunkKey(chunkX, chunkZ));
            if (positions != null) {
                for (BlockPosKey pos : positions) result.put(pos, index.entities.get(pos));
            }
        }
        return result;
    }

    void cleanupWorld(UUID worldId, Consumer<T> onRemoval) {
        WorldIndex<T> index = worlds.get(worldId);
        if (index == null) return;
        synchronized (index) {
            if (!worlds.remove(worldId, index)) return;
        }
        // Display removal may call back into the server. The detached world is no longer discoverable.
        try {
            if (onRemoval != null) index.entities.values().forEach(onRemoval);
        } finally {
            synchronized (index) {
                index.entities.clear();
                index.chunks.clear();
            }
        }
    }

    void cleanupAll(Consumer<T> onRemoval) {
        for (UUID id : worlds.keySet()) cleanupWorld(id, onRemoval);
    }
}
