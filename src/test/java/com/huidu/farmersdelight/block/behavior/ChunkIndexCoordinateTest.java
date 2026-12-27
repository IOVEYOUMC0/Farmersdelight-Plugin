package com.huidu.farmersdelight.block.behavior;

import com.huidu.farmersdelight.util.BlockPosKey;
import com.huidu.farmersdelight.util.ManagerSupport;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ManagerSupport#chunkKey(int, int) takes CHUNK coordinates, and the index behind the cooking-pot and
 * cutting-board registries is read back with chunk coordinates as well
 * (getBlockEntitiesInChunk(world, chunkX, chunkZ)). A block position handed to that overload therefore
 * creates its own bogus bucket - block x=50 lands under key chunk 50 instead of chunk 3 - so the entry is
 * invisible to the chunk lookup: a chunk unload never finds it, and the bucket for the real chunk stays empty.
 */
class ChunkIndexCoordinateTest {

    // A pot at (50, 64, -27): chunk (3, -2). The block-coordinate form keys it as chunk (50, -27).
    private static final BlockPosKey POT_IN_CHUNK_3_NEGATIVE_2 = new BlockPosKey(50, 64, -27);

    @Test
    void cuttingBoardPutIsVisibleToItsOwnChunk() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        BlockPosKey key = POT_IN_CHUNK_3_NEGATIVE_2;
        try {
            CuttingBoardBlockBehavior.putBlockEntity(world, key,
                    new CuttingBoardBlockEntity(null, key, world));

            assertEquals(Set.of(key), CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 3, -2).keySet(),
                    "A board at x=50,z=-27 must be found under chunk (3,-2); the write path must not key it by block coords");
            assertTrue(CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 50, -27).isEmpty(),
                    "chunk (50,-27) is the bogus bucket a block-coordinate key would create; nothing belongs there");
        } finally {
            CuttingBoardBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void cuttingBoardChunkBorderSplitsNeighbours() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        // x=15 is the last block of chunk 0, x=16 the first of chunk 1; same for z.
        BlockPosKey borderX = new BlockPosKey(15, 64, 16);
        BlockPosKey borderZ = new BlockPosKey(16, 64, 15);
        try {
            CuttingBoardBlockBehavior.putBlockEntity(world, borderX, new CuttingBoardBlockEntity(null, borderX, world));
            CuttingBoardBlockBehavior.putBlockEntity(world, borderZ, new CuttingBoardBlockEntity(null, borderZ, world));

            assertEquals(Set.of(borderX), CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 0, 1).keySet());
            assertEquals(Set.of(borderZ), CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 1, 0).keySet());
            assertTrue(CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 0, 0).isEmpty(),
                    "Blocks 15 and 16 must not share a chunk");
            assertTrue(CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 1, 1).isEmpty(),
                    "Blocks 15 and 16 must not share a chunk");
        } finally {
            CuttingBoardBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void cuttingBoardRemoveDropsTheEntryFromItsChunk() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        BlockPosKey removed = POT_IN_CHUNK_3_NEGATIVE_2;
        BlockPosKey kept = new BlockPosKey(49, 64, -26);  // Same chunk (3,-2).
        try {
            CuttingBoardBlockBehavior.putBlockEntity(world, removed, new CuttingBoardBlockEntity(null, removed, world));
            CuttingBoardBlockBehavior.putBlockEntity(world, kept, new CuttingBoardBlockEntity(null, kept, world));

            CuttingBoardBlockBehavior.removeBlockEntity(world, removed, false);

            assertEquals(Set.of(kept), CuttingBoardBlockBehavior.getBlockEntitiesInChunk(world, 3, -2).keySet(),
                    "Removal must clear the same bucket the add wrote, and only the removed position");
        } finally {
            CuttingBoardBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void cookingPotIndexAddIsVisibleToItsOwnChunk() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        BlockPosKey key = POT_IN_CHUNK_3_NEGATIVE_2;
        try {
            CookingPotBlockBehavior.getOrCreateBlockEntity(world, key, null);

            assertEquals(1, CookingPotBlockBehavior.getBlockEntityCountByWorld(worldId));
            assertEquals(0, CookingPotBlockBehavior.getBlockEntityCountByWorld(UUID.randomUUID()));
            assertEquals(Set.of(key), CookingPotBlockBehavior.getBlockEntitiesInChunk(world, 3, -2).keySet(),
                    "A pot at x=50,z=-27 must be found under chunk (3,-2); indexAdd must not key it by block coords");
            assertTrue(CookingPotBlockBehavior.getBlockEntitiesInChunk(world, 50, -27).isEmpty(),
                    "chunk (50,-27) is the bogus bucket a block-coordinate key would create; nothing belongs there");
        } finally {
            CookingPotBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void cookingPotNegativeBlockLandsInTheNegativeChunk() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        // x=-1 and z=-1 are inside chunk (-1,-1): arithmetic shift, not /16 (which would yield chunk 0).
        BlockPosKey key = new BlockPosKey(-1, 64, -1);
        try {
            CookingPotBlockBehavior.getOrCreateBlockEntity(world, key, null);

            assertEquals(Set.of(key), CookingPotBlockBehavior.getBlockEntitiesInChunk(world, -1, -1).keySet(),
                    "Block -1 belongs to chunk -1; a /16 would put it in chunk 0");
            assertTrue(CookingPotBlockBehavior.getBlockEntitiesInChunk(world, 0, 0).isEmpty(),
                    "Chunk 0 is where a naive division would file block -1; the shift must not do that");
        } finally {
            CookingPotBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void cookingPotIndexRemoveDropsTheEntryFromItsChunk() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);
        BlockPosKey removed = POT_IN_CHUNK_3_NEGATIVE_2;
        BlockPosKey kept = new BlockPosKey(49, 64, -26);  // Same chunk (3,-2).
        try {
            CookingPotBlockBehavior.getOrCreateBlockEntity(world, removed, null);
            CookingPotBlockBehavior.getOrCreateBlockEntity(world, kept, null);
            var before = CookingPotBlockBehavior.getBlockEntitiesInChunk(world, 3, -2);
            CookingPotBlockBehavior.removeBlockEntity(world, removed, false);
            assertEquals(Set.of(removed, kept), before.keySet(), "unload must iterate a detached chunk");
            assertEquals(1, CookingPotBlockBehavior.getBlockEntityCountByWorld(worldId));
            assertEquals(Set.of(kept), CookingPotBlockBehavior.getBlockEntitiesInChunk(world, 3, -2).keySet(),
                    "Removal must clear the same bucket the add wrote, and only the removed position");
        } finally {
            CookingPotBlockBehavior.cleanupWorld(worldId, false);
        }
    }

    @Test
    void detachedWorldCannotClearItsReplacementOrAnotherWorld() {
        StationEntityRegistry<String> stations = new StationEntityRegistry<>();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        BlockPosKey key = POT_IN_CHUNK_3_NEGATIVE_2;
        assertNull(stations.putIfAbsent(first, key, "first"));
        assertEquals("first", stations.putIfAbsent(first, key, "duplicate"));
        assertEquals("first", stations.put(first, key, "replaced"));
        stations.put(second, key, "other");
        Map<BlockPosKey, String> old = stations.inWorld(first);
        assertThrows(UnsupportedOperationException.class, () -> old.remove(key));
        stations.cleanupWorld(first, value -> {
            assertEquals("replaced", value);
            assertNull(stations.get(first, key));
            stations.put(first, key, "new");
        });
        assertTrue(old.isEmpty());
        assertEquals(Map.of(key, "new"), stations.inChunk(first, 3, -2));
        assertEquals(Map.of(key, "other"), stations.inChunk(second, 3, -2));
        stations.cleanupAll(null);
        assertTrue(stations.inWorld(first).isEmpty());
        assertTrue(stations.inChunk(second, 3, -2).isEmpty());
    }

    @Test
    void concurrentRegionsKeepEveryWinningPositionInTheWorldAndTheCorrectChunk() throws Exception {
        StationEntityRegistry<Integer> stations = new StationEntityRegistry<>();
        UUID world = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var jobs = new java.util.ArrayList<Future<Integer>>();
            for (int i = -3; i < 3; i++) {
                int region = i;
                jobs.add(pool.submit(() -> {
                    start.await();
                    BlockPosKey key = new BlockPosKey(region * 16, 64, 0);
                    for (int n = 0; n < 200; n++) {
                        assertNull(stations.putIfAbsent(world, key, region));
                        assertEquals(region, stations.remove(world, key));
                    }
                    stations.put(world, key, region);
                    Integer prior = stations.putIfAbsent(world, POT_IN_CHUNK_3_NEGATIVE_2, region);
                    return prior == null ? region : prior;
                }));
            }
            start.countDown();
            Integer winner = jobs.getFirst().get(10, TimeUnit.SECONDS);
            for (Future<Integer> job : jobs) assertEquals(winner, job.get(10, TimeUnit.SECONDS));
            assertEquals(7, stations.inWorld(world).size());
            assertEquals(Map.of(POT_IN_CHUNK_3_NEGATIVE_2, winner), stations.inChunk(world, 3, -2));
            for (int i = -3; i < 3; i++) {
                assertEquals(Map.of(new BlockPosKey(i * 16, 64, 0), i), stations.inChunk(world, i, 0));
            }
        }
    }

    @Test
    void chunkKeyShiftsBlockPositionsTowardsNegativeInfinity() {
        UUID worldId = UUID.randomUUID();
        World world = stubWorld(worldId);

        // x=15 and x=16 must land in different chunks; x=-1 in chunk -1 (while -1/16 == 0); x=-16 in chunk -1
        // (the last block of it); x=-17 in chunk -2.
        assertChunk(world, 15, 7, 0, 0);
        assertChunk(world, 16, 7, 1, 0);
        assertChunk(world, -1, -1, -1, -1);
        assertChunk(world, -16, -17, -1, -2);
        assertChunk(world, 7, 15, 0, 0);
        assertChunk(world, 7, 16, 0, 1);

        assertNotEquals(ManagerSupport.chunkKey(new Location(world, 15, 0, 0)),
                ManagerSupport.chunkKey(new Location(world, 16, 0, 0)),
                "x=15 and x=16 are in different chunks");
        assertNotEquals(ManagerSupport.chunkKey(new Location(world, -1, 0, 0)),
                ManagerSupport.chunkKey(new Location(world, 0, 0, 0)),
                "x=-1 and x=0 are in different chunks");
    }

    private static void assertChunk(World world, int blockX, int blockZ, int chunkX, int chunkZ) {
        assertEquals(ManagerSupport.chunkKey(chunkX, chunkZ),
                ManagerSupport.chunkKey(new Location(world, blockX, 64, blockZ)),
                "block (" + blockX + "," + blockZ + ") must hash to chunk (" + chunkX + "," + chunkZ + ")");
    }

    /** The cutting board and pot indexes both use the same block-coordinate bug; this pins the shared helper. */
    private static World stubWorld(UUID worldId) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "chunk-index-test";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "stub-world";
                    default -> defaultValue(method);
                });
    }

    private static Object defaultValue(Method method) {
        Class<?> type = method.getReturnType();
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) return false;
        if (type == void.class) return null;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0D;
        if (type == float.class) return 0.0F;
        if (type == char.class) return (char) 0;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        return 0;
    }
}
