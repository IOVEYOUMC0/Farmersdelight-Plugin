package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class RecipeDiscoveryPersistenceTest {
    private static final String TYPE = RecipeDiscoveryManager.TYPE_COOKING_POT;
    private final YamlConfiguration config = new YamlConfiguration();

    @TempDir Path temp;

    @Test
    void failedWriteDuringQuitRetriesTheNewUnlockAndReloadsItFromDisk() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = temp.resolve("recipe-discovery.yml");
        ConfigFileUpdater.writeStringAtomically(file, player + ": ['" + TYPE + " soup']", true);
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        config.set("enabled", true);
        RecipeDiscoveryManager manager = manager(file, task -> { task.run(); return true; }, (path, yaml) -> {
            if (writes.incrementAndGet() == 1) {
                writing.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("write timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                throw new IOException("injected failure");
            }
            ConfigFileUpdater.writeStringAtomically(path, yaml, true);
        });
        manager.load();
        manager.ensureLoaded(player, manager.markJoin(player));
        assertTrue(manager.unlock(player, TYPE, "stew"));

        try (var executor = Executors.newSingleThreadExecutor()) {
            var flush = executor.submit(manager::save);
            try {
                assertTrue(writing.await(10, TimeUnit.SECONDS));
                long quit = manager.markQuit(player);
                assertNotEquals(0, quit);
                manager.evict(player, quit);
            } finally {
                release.countDown();
            }
            flush.get(10, TimeUnit.SECONDS);
        }

        manager.save();
        RecipeDiscoveryManager restarted = manager(file, task -> { task.run(); return true; },
                (path, yaml) -> fail("restart must read the previous write"));
        restarted.load();
        assertEquals(Set.of("soup", "stew"), restarted.unlockedOf(player, TYPE));
        assertEquals(2, writes.get());
        assertFalse(table(manager, "unlocked").containsKey(player));
    }

    @Test
    void deferredEvictionAndStaleQuitCannotEvictARejoinedPlayer() throws Exception {
        config.set("enabled", true);
        RecipeDiscoveryManager manager = manager(temp.resolve("discovery.yml"),
                task -> { task.run(); return true; },
                (path, yaml) -> ConfigFileUpdater.writeStringAtomically(path, yaml, true));
        manager.load();
        UUID player = UUID.randomUUID();
        long oldJoin = manager.markJoin(player);
        manager.ensureLoaded(player, oldJoin);
        manager.unlock(player, TYPE, "soup");
        long oldQuit = manager.markQuit(player);
        long newJoin = manager.markJoin(player);
        manager.ensureLoaded(player, newJoin);

        manager.evict(player, oldQuit);
        assertEquals(newJoin, table(manager, "lifecycleVersions").get(player));
        assertTrue(table(manager, "unlocked").containsKey(player));
        assertTrue(manager.isUnlocked(player, TYPE, "soup"));

        assertEquals(0, manager.markQuit(player));
        long thirdJoin = manager.markJoin(player);
        assertNotEquals(oldJoin, thirdJoin);
    }

    @Test
    void disabledDiscoveryAllocatesNothingForUntrackedPlayersAndStillFlushesOldData() throws Exception {
        Path file = temp.resolve("discovery.yml");
        Queue<Runnable> tasks = new ArrayDeque<>();
        RecipeDiscoveryManager manager = manager(file, tasks::offer,
                (path, yaml) -> ConfigFileUpdater.writeStringAtomically(path, yaml, true));
        manager.load();
        for (int i = 0; i < 1000; i++) {
            UUID player = new UUID(0, i);
            assertEquals(0, manager.markJoin(player));
            assertEquals(0, manager.markQuit(player));
        }
        assertTrue(tasks.isEmpty());
        assertTrue(table(manager, "lifecycleVersions").isEmpty());
        var pending = RecipeDiscoveryManager.class.getDeclaredField("pendingEvictions");
        pending.setAccessible(true);
        assertTrue(((Set<?>) pending.get(manager)).isEmpty());

        config.set("enabled", true);
        manager.reloadConfig();
        drain(tasks);
        UUID player = UUID.randomUUID();
        manager.ensureLoaded(player, manager.markJoin(player));
        manager.unlock(player, TYPE, "stew");
        config.set("enabled", false);
        manager.reloadConfig();
        long quit = manager.markQuit(player);
        manager.evict(player, quit);
        drain(tasks);
        YamlConfiguration saved = new YamlConfiguration();
        saved.load(file.toFile());
        assertEquals(Set.of(TYPE + " stew"), Set.copyOf(saved.getStringList(player.toString())));
    }

    private RecipeDiscoveryManager manager(Path file, Predicate<Runnable> async,
                                           RecipeDiscoveryManager.SnapshotWriter writer) {
        return new RecipeDiscoveryManager(null, file.toFile(), () -> config, async, event -> {}, writer);
    }

    private static Map<?, ?> table(RecipeDiscoveryManager manager, String name) throws Exception {
        var field = RecipeDiscoveryManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<?, ?>) field.get(manager);
    }

    private static void drain(Queue<Runnable> tasks) {
        while (!tasks.isEmpty()) tasks.remove().run();
    }
}
