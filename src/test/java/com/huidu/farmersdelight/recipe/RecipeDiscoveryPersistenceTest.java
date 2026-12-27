package com.huidu.farmersdelight.recipe;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import com.huidu.farmersdelight.api.event.FarmersDelightRecipeDiscoveryEvent.Source;
import java.util.ArrayList;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RecipeDiscoveryPersistenceTest {
    private static final String TYPE = RecipeDiscoveryManager.TYPE_COOKING_POT;
    private final YamlConfiguration config = new YamlConfiguration();
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    @TempDir Path temp;

    @Test
    void refusedSecondBatchCompletesObserversOutsideManagerLock() {
        var dispatch = new AtomicInteger();
        var manager = new RecipeDiscoveryManager(null, store(), () -> config,
                task -> dispatch.incrementAndGet() == 1 && tasks.offer(task), ignored -> {});
        for (int i = 0; i < 64; i++) manager.prepareCommand(new UUID(0, i));
        var last = new UUID(0, 64);
        var result = manager.prepareCommand(last).thenApply(ok -> {
            assertFalse(Thread.holdsLock(manager));
            manager.releaseCommand(last);
            return ok;
        });
        drain();
        assertFalse(result.join());
        assertEquals(0, manager.storageStatus().pending());
        assertEquals(2, dispatch.get());
    }

    @Test
    void successfulWriteDoesNotConcealAnOutstandingReadFailure() {
        var storage = new RecipeDiscoveryStore(database(), legacy()) {
            boolean reject;
            @Override
            Map<UUID, Set<String>> loadBatch(List<UUID> ids) throws IOException, SQLException {
                if (reject) throw new SQLException("read failure");
                return super.loadBatch(ids);
            }
        };
        var manager = enabledManager(storage);
        var first = UUID.randomUUID();
        manager.join(first);
        drain();
        manager.unlock(first, TYPE, "stew");
        storage.reject = true;
        manager.join(UUID.randomUUID());
        drain();
        manager.save();
        assertEquals(0, manager.storageStatus().dirty());
        assertTrue(manager.storageStatus().failed());
        storage.reject = false;
        manager.join(UUID.randomUUID());
        drain();
        assertFalse(manager.storageStatus().failed());
    }

    @Test
    void delayedLoadOnlyPublishesRealDiscoveriesOnce() throws Exception {
        UUID player = UUID.randomUUID();
        var db = store();
        db.write(Map.of(player, Map.of(TYPE + " soup", true)));
        var events = new ArrayList<String>();
        config.set("enabled", true);
        var manager = new RecipeDiscoveryManager(null, db, () -> config, tasks::offer,
                event -> events.add(event.getRecipeId()));
        manager.load();
        manager.join(player);
        var obtain = Source.OBTAIN;
        assertFalse(manager.unlock(player, TYPE, "soup", obtain));
        manager.unlock(player, TYPE, "stew", obtain);
        manager.unlock(player, TYPE, "stew", obtain);
        assertTrue(events.isEmpty());
        manager.quit(player);
        drain();
        manager.save();
        assertEquals(List.of("stew"), events);
        assertEquals(Set.of(TYPE + " soup", TYPE + " stew"), db.load(player));
        assertEquals(0, cacheSize(manager));
    }

    @Test
    void earlyFlushAndQueuedWorkerShareOneBaselineAndOnlyPublishNetChanges() throws Exception {
        UUID player = UUID.randomUUID();
        var attempts = new AtomicInteger();
        var storage = new RecipeDiscoveryStore(database(), legacy()) {
            @Override
            Map<UUID, Set<String>> loadBatch(List<UUID> ids) throws IOException, SQLException {
                attempts.incrementAndGet();
                return super.loadBatch(ids);
            }
        };
        config.set("enabled", true);
        var events = new ArrayList<String>();
        var manager = new RecipeDiscoveryManager(null, storage, () -> config, tasks::offer,
                event -> events.add(event.getRecipeId()));
        manager.load();
        manager.join(player);
        var view = manager.pendingView(player);
        manager.unlock(player, TYPE, "stew", Source.OBTAIN);
        manager.lock(player, TYPE, "stew");
        manager.unlock(player, TYPE, "soup");
        manager.save();
        assertTrue(view.join());
        assertNull(manager.pendingView(player));
        drain();
        assertEquals(1, attempts.get());
        assertEquals(List.of("soup"), events);
        assertEquals(Set.of(TYPE + " soup"), store().load(player));
        assertEquals(0, manager.storageStatus().dirty());
    }

    @Test
    void failedBaselineRemainsDirtyUntilRepairedAndStaleWorkerCannotRetry() throws Exception {
        UUID player = UUID.randomUUID();
        var manager = enabledManager(store());
        Files.writeString(legacy(), "invalid: ['bad']");
        manager.join(player);
        var pending = manager.pendingView(player);
        manager.unlock(player, TYPE, "soup");
        manager.save();
        assertFalse(pending.join());
        assertTrue(manager.storageStatus().failed());
        assertEquals(1, manager.storageStatus().dirty());
        Files.writeString(legacy(), player + ": ['" + TYPE + " fish']");
        drain();
        assertEquals(1, manager.storageStatus().dirty());
        manager.save();
        assertFalse(manager.storageStatus().failed());
        assertEquals(Set.of(TYPE + " soup", TYPE + " fish"), store().load(player));
    }

    @Test
    void refusedLoadReleasesCommandAndExplicitSaveStillFlushes() throws Exception {
        UUID player = UUID.randomUUID();
        var manager = new RecipeDiscoveryManager(null, store(), () -> config, ignored -> false, ignored -> {});
        assertFalse(manager.prepareCommand(player).get(1, TimeUnit.SECONDS));
        manager.unlock(player, TYPE, "soup");
        manager.releaseCommand(player);
        manager.save();
        assertEquals(Set.of(TYPE + " soup"), store().load(player));
        assertEquals(0, cacheSize(manager));
    }

    @Test
    void importsLegacyOnceAndDoesNotResurrectADeletedUnlock() throws Exception {
        UUID player = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        String original = player + ": ['" + TYPE + " soup']\n" + offline + ": ['" + TYPE + " fish']\n";
        Files.writeString(legacy(), original);
        var store = store();
        assertEquals(Set.of(TYPE + " soup"), store.load(player));
        store.write(Map.of(player, Map.of(TYPE + " soup", false, TYPE + " stew", true)));
        assertEquals(Set.of(TYPE + " stew"), store().load(player));
        assertEquals(Set.of(TYPE + " fish"), store().load(offline));
        assertEquals(original, Files.readString(legacy()));
    }

    @Test
    void invalidLegacyDataRollsBackAndCanBeRetriedAfterRepair() throws Exception {
        UUID player = UUID.randomUUID();
        Files.writeString(legacy(), player + ": ['" + TYPE + " soup']\ninvalid: ['anything']\n");
        assertThrows(IOException.class, () -> store().initialize());
        Files.writeString(legacy(), player + ": ['" + TYPE + " fish']\n");
        assertEquals(Set.of(TYPE + " fish"), store().load(player));
    }

    @Test
    void changesBeforeThePlayerLoadOverlayStoredData() throws Exception {
        UUID player = UUID.randomUUID();
        Files.writeString(legacy(), player + ": ['" + TYPE + " soup', '" + TYPE + " fish']");
        var manager = enabledManager(store());
        manager.join(player);
        manager.lock(player, TYPE, "soup");
        manager.unlock(player, TYPE, "stew");
        drain();
        assertEquals(Set.of("fish", "stew"), manager.unlockedOf(player, TYPE));
        manager.queueSave();
        drain();
        assertEquals(Set.of(TYPE + " fish", TYPE + " stew"), store().load(player));
    }

    @Test
    void failedWriteDuringQuitKeepsTheChangesAndRejoiningUsesTheSameState() throws Exception {
        UUID player = UUID.randomUUID();
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        var failing = new RecipeDiscoveryStore(database(), legacy()) {
            @Override
            void write(Map<UUID, Map<String, Boolean>> changes) throws IOException, SQLException {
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
                super.write(changes);
            }
        };
        Files.writeString(legacy(), player + ": ['" + TYPE + " soup']");
        var manager = enabledManager(failing);
        manager.join(player);
        drain();
        manager.unlock(player, TYPE, "stew");
        try (var executor = Executors.newSingleThreadExecutor()) {
            var flush = executor.submit(manager::save);
            try {
                assertTrue(writing.await(10, TimeUnit.SECONDS));
                manager.quit(player);
                manager.join(player);
                manager.lock(player, TYPE, "soup");
            } finally {
                release.countDown();
            }
            flush.get(10, TimeUnit.SECONDS);
        }
        assertEquals(Set.of("stew"), manager.unlockedOf(player, TYPE));
        manager.quit(player);
        assertEquals(1, cacheSize(manager));
        manager.queueSave();
        drain();
        assertEquals(0, cacheSize(manager));
        assertEquals(Set.of(TYPE + " stew"), store().load(player));
        assertEquals(2, writes.get());
    }

    @Test
    void aSuccessfulFlushDoesNotDiscardChangesMadeWhileItRuns() throws Exception {
        UUID player = UUID.randomUUID();
        var storage = new RecipeDiscoveryStore(database(), legacy()) {
            Runnable beforeCommit;
            @Override
            void write(Map<UUID, Map<String, Boolean>> changes) throws IOException, SQLException {
                if (beforeCommit != null) {
                    Runnable action = beforeCommit;
                    beforeCommit = null;
                    action.run();
                }
                super.write(changes);
            }
        };
        var manager = enabledManager(storage);
        manager.join(player);
        drain();
        manager.unlock(player, TYPE, "stew");
        storage.beforeCommit = () -> {
            manager.lock(player, TYPE, "stew");
            manager.quit(player);
        };
        manager.save();
        assertEquals(Set.of(TYPE + " stew"), store().load(player));
        assertEquals(1, cacheSize(manager));
        manager.save();
        assertTrue(store().load(player).isEmpty());
        assertEquals(0, cacheSize(manager));
    }

    @Test
    void disabledDiscoveryDoesNotAllocateAndCommandsCanStillReadAndSave() throws Exception {
        UUID offline = UUID.randomUUID();
        Files.writeString(legacy(), offline + ": ['" + TYPE + " soup']");
        var manager = manager(store());
        manager.load();
        for (int i = 0; i < 1000; i++) {
            UUID player = new UUID(0, i);
            manager.join(player);
            manager.quit(player);
        }
        assertTrue(tasks.isEmpty());
        assertEquals(0, cacheSize(manager));
        assertFalse(Files.exists(database()));

        var prepared = manager.prepareCommand(offline);
        assertFalse(prepared.isDone());
        drain();
        assertTrue(prepared.join());
        assertEquals(Set.of("soup"), manager.unlockedOf(offline, TYPE));
        manager.lock(offline, TYPE, "soup");
        manager.unlock(offline, TYPE, "stew");
        manager.releaseCommand(offline);
        manager.queueSave();
        manager.queueSave();
        assertEquals(1, tasks.size());
        drain();
        assertEquals(Set.of(TYPE + " stew"), store().load(offline));
        assertEquals(0, cacheSize(manager));
    }

    @Test
    void staleLoadCannotPopulateAnEvictedPlayerAfterRejoin() throws Exception {
        UUID player = UUID.randomUUID();
        Files.writeString(legacy(), player + ": ['" + TYPE + " soup']");
        var manager = enabledManager(store());
        manager.join(player);
        manager.quit(player);
        manager.join(player);
        drain();
        assertEquals(Set.of("soup"), manager.unlockedOf(player, TYPE));
        assertEquals(1, cacheSize(manager));
    }

    @Test
    void batchKeepsPlayerBaselinesAndDeferredChangesSeparate() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var store = store();
        store.write(Map.of(a, Map.of(TYPE + " soup", true), b, Map.of(TYPE + " fish", true)));
        var manager = enabledManager(store);
        manager.join(a);
        manager.join(b);
        manager.lock(a, TYPE, "soup");
        manager.unlock(b, TYPE, "stew");
        drain();
        assertEquals(Set.of(), manager.unlockedOf(a, TYPE));
        assertEquals(Set.of("fish", "stew"), manager.unlockedOf(b, TYPE));
    }

    @Test
    void aLoginBurstSharesOneLoadWorker() throws Exception {
        var batches = new ArrayList<Integer>();
        var manager = enabledManager(new RecipeDiscoveryStore(database(), legacy()) {
            @Override
            Map<UUID, Set<String>> loadBatch(List<UUID> ids) throws IOException, SQLException {
                batches.add(ids.size());
                return super.loadBatch(ids);
            }
        });
        drain();
        for (int i = 0; i < 600; i++) {
            manager.join(new UUID(0, i));
        }
        assertEquals(1, tasks.size());
        drain();
        assertTrue(manager.prepareCommand(new UUID(0, 599)).isDone());
        manager.releaseCommand(new UUID(0, 599));
        assertEquals(600, cacheSize(manager));
        assertEquals(10, batches.size());
        assertEquals(24, batches.getLast());
        assertEquals(600, batches.stream().mapToInt(Integer::intValue).sum());
        assertTrue(batches.stream().allMatch(size -> size <= 64));
    }

    private RecipeDiscoveryManager enabledManager(RecipeDiscoveryStore store) {
        config.set("enabled", true);
        var manager = manager(store);
        manager.load();
        return manager;
    }

    private RecipeDiscoveryManager manager(RecipeDiscoveryStore store) {
        return new RecipeDiscoveryManager(null, store, () -> config, tasks::offer, event -> {});
    }

    private RecipeDiscoveryStore store() {
        return new RecipeDiscoveryStore(database(), legacy());
    }

    private Path database() {
        return temp.resolve("recipe-discovery.db");
    }

    private Path legacy() {
        return temp.resolve("recipe-discovery.yml");
    }

    private static int cacheSize(RecipeDiscoveryManager manager) throws Exception {
        var field = RecipeDiscoveryManager.class.getDeclaredField("players");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(manager)).size();
    }

    private void drain() {
        while (!tasks.isEmpty()) tasks.remove().run();
    }
}
