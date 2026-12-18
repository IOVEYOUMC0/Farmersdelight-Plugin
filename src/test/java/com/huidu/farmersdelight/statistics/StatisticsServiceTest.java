package com.huidu.farmersdelight.statistics;

import com.huidu.farmersdelight.statistics.StatisticsStore.Counter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.JDBC;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class StatisticsServiceTest {
    private static final String KEY = "farmersdelight:cooking_pot_taken";
    private static final String SOUP = "farmersdelight:vegetable_soup";
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);
    @TempDir Path temp;

    private Path database() {
        return temp.resolve("statistics.db");
    }

    private StatisticsService service(StatisticsStore store) throws Exception {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        StatisticsService service = new StatisticsService(store, 3600, logger, key -> key);
        await(service.flushAsync());
        return service;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static void waitFor(CountDownLatch gate) throws SQLException {
        try {
            if (!gate.await(10, TimeUnit.SECONDS)) throw new SQLException("test timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SQLException(interrupted);
        }
    }

    @Test
    void globalOnlyAndPlayerCountsIncludeDetailsOnceAndSurviveRestart() throws Exception {
        try (var service = service(new StatisticsStore(database()))) {
            assertTrue(service.ready());
            assertEquals(0L, await(service.getAsync(FIRST, KEY, "")));
            assertEquals(0L, service.get(FIRST, KEY, "").orElseThrow());
            assertTrue(service.record(null, KEY, SOUP, 7));
            assertTrue(service.record(FIRST, KEY, SOUP, 3));
            assertTrue(service.record(FIRST, KEY, "", 2));
            assertTrue(service.record(SECOND, KEY, SOUP, 5));
            assertFalse(service.record(FIRST, KEY, SOUP, 0));
            assertFalse(service.record(FIRST, KEY, SOUP, -1));
            assertFalse(service.record(FIRST, "", SOUP, 1));
            assertEquals(5L, service.get(FIRST, KEY, "").orElseThrow());
            assertEquals(17L, await(service.getAsync(null, KEY, "")));
            assertEquals(15L, await(service.getAsync(null, KEY, SOUP)));
            var ranking = await(service.top(KEY, "", 10));
            assertEquals(List.of(FIRST, SECOND), List.copyOf(ranking.keySet()));
            assertEquals(Map.of(FIRST, 5L, SECOND, 5L), ranking);
            assertThrows(UnsupportedOperationException.class, ranking::clear);
            assertEquals(Map.of(SECOND, 5L), await(service.top(KEY, SOUP, 1)));
            assertThrows(ExecutionException.class, () -> await(service.top(KEY, SOUP, 101)));
            assertTrue(service.record(FIRST, KEY, SOUP, 2));
        }
        try (var service = service(new StatisticsStore(database()))) {
            assertEquals(19L, await(service.getAsync(null, KEY, "")));
            assertEquals(17L, await(service.getAsync(null, KEY, SOUP)));
            assertEquals(7L, await(service.getAsync(FIRST, KEY, "")));
            assertEquals(5L, await(service.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void coldPollingDeduplicatesReadsAndCombinesIncrementsDuringLoad() throws Exception {
        try (var seed = service(new StatisticsStore(database()))) {
            seed.record(FIRST, KEY, SOUP, 6);
        }
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override long load(Counter counter) throws SQLException {
                reads.incrementAndGet();
                long stored = super.load(counter);
                reading.countDown();
                waitFor(release);
                return stored;
            }
        };
        try (var service = service(store)) {
            assertTrue(service.get(FIRST, KEY, SOUP).isEmpty());
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 2_000; i++) assertTrue(service.get(FIRST, KEY, SOUP).isEmpty());
                var caller = service.getAsync(FIRST, KEY, SOUP);
                assertTrue(caller.cancel(false));
                assertTrue(service.record(FIRST, KEY, SOUP, 4));
            } finally {
                release.countDown();
            }
            assertEquals(10L, await(service.getAsync(FIRST, KEY, SOUP)));
            assertEquals(10L, service.get(FIRST, KEY, SOUP).orElseThrow());
            assertEquals(1, reads.get());
        }
    }

    @Test
    void postCommitFailureAndConcurrentUpdatesDoNotLoseOrDuplicateAnything() throws Exception {
        var committed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var writes = new ArrayList<UUID>();
        var store = new StatisticsStore(database()) {
            @Override void write(UUID id, Map<Counter, Long> changes) throws SQLException {
                writes.add(id);
                super.write(id, changes);
                if (writes.size() == 1) {
                    committed.countDown();
                    waitFor(release);
                    throw new SQLException("lost acknowledgement");
                }
            }
        };
        try (var service = service(store)) {
            assertEquals(0L, await(service.getAsync(null, KEY, "")));
            service.record(FIRST, KEY, SOUP, 4);
            var first = service.flushAsync();
            try {
                assertTrue(committed.await(5, TimeUnit.SECONDS));
                assertTrue(service.record(FIRST, KEY, SOUP, 6));
                assertEquals(10L, service.get(null, KEY, "").orElseThrow());
            } finally {
                release.countDown();
            }
            assertThrows(ExecutionException.class, () -> await(first));
            assertFalse(service.ready());
            // The cold read must settle the previous receipt before adding newer increments.
            assertEquals(10L, await(service.getAsync(FIRST, KEY, SOUP)));
            await(service.flushAsync());
            assertEquals(3, writes.size());
            assertEquals(writes.get(0), writes.get(1));
            assertNotEquals(writes.get(1), writes.get(2));
        }
        try (var restarted = service(new StatisticsStore(database()))) {
            assertEquals(10L, await(restarted.getAsync(null, KEY, "")));
            assertEquals(10L, await(restarted.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void abortedSqlTransactionRollsBackBothCountersAndReceipt() throws Exception {
        var counter = new Counter(FIRST, KEY, SOUP);
        var total = new Counter(null, KEY, "");
        UUID id = UUID.randomUUID();
        var store = new StatisticsStore(database());
        try {
            store.initialize();
            try (var db = new JDBC().connect("jdbc:sqlite:" + database(), new Properties());
                 var statement = db.createStatement()) {
                statement.execute("""
                        CREATE TRIGGER reject_detail BEFORE INSERT ON counters WHEN NEW.detail <> ''
                        BEGIN SELECT RAISE(ABORT, 'reject detail'); END
                        """);
                var changes = new java.util.LinkedHashMap<Counter, Long>();
                changes.put(total, 4L);
                changes.put(counter, 4L);
                assertThrows(SQLException.class, () -> store.write(id, changes));
                store.close();
                store.initialize();
                assertEquals(0L, store.load(total));
                assertEquals(0L, store.load(counter));
                statement.execute("DROP TRIGGER reject_detail");
                store.write(id, changes);
                store.write(id, changes);
                assertEquals(4L, store.load(total));
                assertEquals(4L, store.load(counter));
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM last_batch")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                }
            }
        } finally {
            store.close();
        }
    }

    @Test
    void firstColdPollCanWarmAnEntryWhileStartupIsStillOpeningTheDatabase() throws Exception {
        var opening = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new StatisticsStore(database()) {
            @Override void initialize() throws java.io.IOException, SQLException {
                opening.countDown();
                waitFor(release);
                super.initialize();
            }
        };
        try (var service = new StatisticsService(store, 3600, Logger.getAnonymousLogger(), key -> key)) {
            try {
                assertTrue(opening.await(5, TimeUnit.SECONDS));
                assertFalse(service.ready());
                assertTrue(service.get(FIRST, KEY, SOUP).isEmpty());
                assertTrue(service.record(FIRST, KEY, SOUP, 2));
            } finally {
                release.countDown();
            }
            await(service.flushAsync());
            assertEquals(2L, service.get(FIRST, KEY, SOUP).orElseThrow());
        }
    }

    @Test
    void failedInitializationKeepsAcceptedChangesAndDoesNotInventZero() throws Exception {
        var blocked = new AtomicBoolean(true);
        var store = new StatisticsStore(database()) {
            @Override void initialize() throws java.io.IOException, SQLException {
                if (blocked.get()) throw new SQLException("cannot access database");
                super.initialize();
            }
        };
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        try (var service = new StatisticsService(store, 3600, logger, key -> key)) {
            assertTrue(service.record(FIRST, KEY, SOUP, 5));
            assertThrows(ExecutionException.class, () -> await(service.getAsync(FIRST, KEY, SOUP)));
            assertFalse(service.ready());
            assertTrue(service.get(FIRST, KEY, SOUP).isEmpty());
            blocked.set(false);
            await(service.flushAsync());
            assertTrue(service.ready());
            assertEquals(5L, await(service.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void closeFromWorkerContinuationDoesNotWaitForItself() throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new StatisticsStore(database()) {
            @Override long load(Counter counter) throws SQLException {
                reading.countDown();
                waitFor(release);
                return super.load(counter);
            }
        };
        var service = service(store);
        try {
            var result = service.getAsync(FIRST, KEY, SOUP);
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            var closed = result.thenRun(service::close);
            assertTrue(service.record(FIRST, KEY, SOUP, 7));
            release.countDown();
            closed.get(3, TimeUnit.SECONDS);
            assertFalse(service.ready());
        } finally {
            release.countDown();
            service.close();
        }
        try (var restarted = service(new StatisticsStore(database()))) {
            assertEquals(7L, await(restarted.getAsync(null, KEY, "")));
        }
    }

    @Test
    void bufferBackpressureRejectsWholeUpdatesAndAllowsExistingKeys() throws Exception {
        var captured = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override void write(UUID id, Map<Counter, Long> changes) {
                captured.set(changes.size());
            }
        };
        try (var service = service(store)) {
            assertEquals(0L, await(service.getAsync(null, KEY, "")));
            for (int i = 0; i < 65_534; i++) {
                assertTrue(service.record(null, KEY, "test" + i, 1));
            }
            assertFalse(service.record(FIRST, KEY, SOUP, 3));
            assertEquals(65_534L, service.get(null, KEY, "").orElseThrow());
            assertEquals(0L, await(service.getAsync(FIRST, KEY, "")));
            assertTrue(service.record(null, KEY, SOUP, 2));
            assertTrue(service.record(null, KEY, SOUP, 2));
            assertEquals(65_538L, service.get(null, KEY, "").orElseThrow());
            await(service.flushAsync());
            assertEquals(65_536, captured.get());
            assertTrue(service.record(FIRST, KEY, SOUP, 3));
        }
    }

    @Test
    void coldReadQueueIsBoundedAndKnownValuesRemainResponsive() throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new StatisticsStore(database()) {
            @Override long load(Counter counter) throws SQLException {
                if (!counter.detail().isEmpty()) {
                    reading.countDown();
                    waitFor(release);
                }
                return super.load(counter);
            }
        };
        try (var service = service(store)) {
            await(service.getAsync(null, KEY, ""));
            var first = service.getAsync(FIRST, KEY, SOUP);
            CompletableFuture<Void> forced;
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 1200; i++) service.get(null, KEY, "item_" + i);
                assertTrue(service.getAsync(null, KEY, "too_many").isCompletedExceptionally());
                assertTrue(service.record(FIRST, KEY, SOUP, 3));
                assertEquals(3L, service.get(null, KEY, "").orElseThrow());
                forced = service.flushAsync();
                assertFalse(forced.isCompletedExceptionally());
                assertTrue(service.flushAsync().cancel(false));
            } finally {
                release.countDown();
            }
            assertEquals(3L, await(first));
            await(forced);
            try (var saved = new StatisticsStore(database())) {
                saved.initialize();
                assertEquals(3L, saved.load(new Counter(FIRST, KEY, SOUP)));
            }
        }
    }

    @Test
    void simultaneousRegionWritesAndFlushesPersistExactCounts() throws Exception {
        int threads = 6, iterations = 1000;
        try (var service = service(new StatisticsStore(database()));
             var regions = Executors.newFixedThreadPool(threads + 1)) {
            var start = new CountDownLatch(1);
            var tasks = new ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < threads; i++) {
                UUID player = new UUID(0, i + 1);
                tasks.add(CompletableFuture.runAsync(() -> {
                    try {
                        waitFor(start);
                    } catch (SQLException e) {
                        throw new AssertionError(e);
                    }
                    for (int j = 0; j < iterations; j++) assertTrue(service.record(player, KEY, SOUP, 1));
                }, regions));
            }
            start.countDown();
            for (int i = 0; i < 10; i++) await(service.flushAsync());
            await(CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)));
            assertEquals((long) threads * iterations, await(service.getAsync(null, KEY, "")));
        }
        try (var restarted = service(new StatisticsStore(database()))) {
            assertEquals((long) threads * iterations, await(restarted.getAsync(null, KEY, SOUP)));
            assertEquals((long) iterations, await(restarted.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void closeRetriesTransientFailuresAndRejectsNewWork() throws Exception {
        var fail = new AtomicBoolean(true);
        var store = new StatisticsStore(database()) {
            @Override void write(UUID id, Map<Counter, Long> changes) throws SQLException {
                if (fail.getAndSet(false)) throw new SQLException("database busy");
                super.write(id, changes);
            }
        };
        var service = service(store);
        service.record(FIRST, KEY, SOUP, 5);
        service.close();
        assertFalse(service.ready());
        assertFalse(service.record(FIRST, KEY, SOUP, 8));
        assertTrue(service.get(FIRST, KEY, SOUP).isEmpty());
        assertTrue(service.getAsync(FIRST, KEY, SOUP).isCompletedExceptionally());
        assertTrue(service.top(KEY, SOUP, 10).isCompletedExceptionally());
        assertTrue(service.flushAsync().isCompletedExceptionally());
        try (var restarted = service(new StatisticsStore(database()))) {
            assertEquals(5L, await(restarted.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void oversizedIncrementsSaturateInsteadOfWrappingInMemoryOrSqlite() throws Exception {
        try (var service = service(new StatisticsStore(database()))) {
            service.record(FIRST, KEY, SOUP, Long.MAX_VALUE - 1);
            await(service.flushAsync());
            assertEquals(Long.MAX_VALUE - 1, await(service.getAsync(FIRST, KEY, SOUP)));
            service.record(FIRST, KEY, SOUP, 10);
            service.record(FIRST, KEY, SOUP, Long.MAX_VALUE);
            assertEquals(Long.MAX_VALUE, service.get(FIRST, KEY, SOUP).orElseThrow());
        }
        try (var restarted = service(new StatisticsStore(database()))) {
            assertEquals(Long.MAX_VALUE, await(restarted.getAsync(FIRST, KEY, SOUP)));
        }
    }

    @Test
    void heldContinuationDoesNotBlockSavingOrOtherReaders() throws Exception {
        var reading = new CountDownLatch(1);
        var allowRead = new CountDownLatch(1);
        var callback = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = new StatisticsStore(database()) {
            @Override long load(Counter counter) throws SQLException {
                reading.countDown();
                waitFor(allowRead);
                return super.load(counter);
            }
        };
        try (var service = service(store)) {
            var first = service.getAsync(FIRST, KEY, "");
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                var waiting = first.thenRun(() -> {
                    callback.countDown();
                    try {
                        waitFor(release);
                    } catch (SQLException e) {
                        throw new AssertionError(e);
                    }
                });
                allowRead.countDown();
                assertTrue(callback.await(5, TimeUnit.SECONDS));
                assertTrue(service.record(FIRST, KEY, SOUP, 8));
                service.flushAsync().get(3, TimeUnit.SECONDS);
                assertEquals(8L, service.top(KEY, SOUP, 1).get(3, TimeUnit.SECONDS).get(FIRST));
                assertFalse(waiting.isDone());
                release.countDown();
                await(waiting);
            } finally {
                allowRead.countDown();
                release.countDown();
            }
        }
    }

    @Test
    void eachSaveCoversChangesAcceptedBeforeItsRequestEvenWhileWriting() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var writes = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override void write(UUID id, Map<Counter, Long> batch) throws SQLException {
                if (writes.incrementAndGet() == 1) {
                    writing.countDown();
                    waitFor(release);
                }
                super.write(id, batch);
            }
        };
        try (var service = service(store)) {
            service.record(FIRST, KEY, "", 5);
            var first = service.flushAsync();
            try {
                assertTrue(writing.await(5, TimeUnit.SECONDS));
                service.record(FIRST, KEY, "", 6);
                var second = service.flushAsync();
                release.countDown();
                await(first);
                await(second);
                assertEquals(2, writes.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void rankInvalidationDuringLoadDoesNotPublishOldResultAsCurrent() throws Exception {
        var queried = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var selects = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override Map<UUID,Long> top(String key, String detail, int limit) throws SQLException {
                var rows = super.top(key, detail, limit);
                if (selects.incrementAndGet() == 1) {
                    queried.countDown();
                    waitFor(release);
                }
                return rows;
            }
        };
        try (var service = service(store)) {
            service.record(FIRST, KEY, SOUP, 2);
            var before = service.top(KEY, SOUP, 1);
            try {
                assertTrue(queried.await(5, TimeUnit.SECONDS));
                assertTrue(service.top(KEY, SOUP, 10).cancel(false));
                assertTrue(service.pollTop(KEY, SOUP).isEmpty());
                service.record(SECOND, KEY, SOUP, 5);
                var after = service.top(KEY, SOUP, 1);
                release.countDown();
                assertEquals(Map.of(FIRST, 2L), await(before));
                assertEquals(Map.of(SECOND, 5L), await(after));
                service.record(null, KEY, SOUP, 4);
                service.record(FIRST, KEY, "other", 2);
                var all = await(service.top(KEY, SOUP, 100));
                assertEquals(List.of(SECOND, FIRST), List.copyOf(all.keySet()));
                assertEquals(2, selects.get());
                assertEquals(4L, await(service.top(KEY, "", 10)).get(FIRST));
                service.record(FIRST, KEY, SOUP, 3);
                for (int i = 0; i < 500; i++) assertEquals(all, service.pollTop(KEY, SOUP));
                assertEquals(7L, await(service.top(KEY, "", 10)).get(FIRST));
                assertEquals(4, selects.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void failedRankingCanRetryAndCancelledClientCannotPoisonCache() throws Exception {
        var calls = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override Map<UUID,Long> top(String key, String detail, int limit) throws SQLException {
                if (calls.incrementAndGet() == 1) throw new SQLException("busy");
                return super.top(key, detail, limit);
            }
        };
        try (var service = service(store)) {
            service.record(FIRST, KEY, "", 4);
            assertThrows(ExecutionException.class, () -> await(service.top(KEY, "", 10)));
            assertEquals(Map.of(FIRST, 4L), await(service.top(KEY, "", 1)));
            assertTrue(service.ready());
            assertEquals(2, calls.get());
        }
    }

    @Test
    void mixedBatchUsesOneSelectAndMergesBothHotAndColdChangesAtSameInstant() throws Exception {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var store = new StatisticsStore(database()) {
            @Override Map<String, Long> loadTotals(UUID id, List<String> keys) throws SQLException {
                var rows = super.loadTotals(id, keys);
                calls.incrementAndGet();
                reading.countDown();
                waitFor(release);
                return rows;
            }
        };
        try (var service = service(store)) {
            var keys = List.of(KEY, "another", "empty");
            service.record(FIRST, KEY, SOUP, 4);
            service.record(FIRST, "another", "", 7);
            await(service.flushAsync());
            await(service.getAsync(FIRST, KEY, ""));
            var request = service.totals(FIRST, keys);
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS));
                service.record(FIRST, KEY, SOUP, 1);
                service.record(FIRST, "another", "", 3);
            } finally {
                release.countDown();
            }
            var counts = await(request);
            assertEquals(Map.of(KEY, 5L, "another", 10L, "empty", 0L), counts);
            assertEquals(keys, List.copyOf(counts.keySet()));
            assertThrows(UnsupportedOperationException.class, counts::clear);
            assertEquals(counts, await(service.totals(FIRST, keys)));
            assertEquals(Map.of(), await(service.totals(FIRST, List.of())));
            assertEquals(1, calls.get());
        }
    }
}
