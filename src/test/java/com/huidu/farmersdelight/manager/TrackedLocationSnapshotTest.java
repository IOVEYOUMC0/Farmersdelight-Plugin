package com.huidu.farmersdelight.manager;

import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackedLocationSnapshotTest {

    @Test
    void reusesSnapshotUntilInvalidated() {
        TrackedLocationSnapshot snapshots = new TrackedLocationSnapshot();
        World world = world();
        List<Location> locations = new ArrayList<>();
        Location first = new Location(world, 1, 64, 1);
        locations.add(first);

        List<Location> initial = snapshots.get(locations);
        assertEquals(List.of(first), initial);
        assertSame(initial, snapshots.get(locations));

        Location second = new Location(world, 2, 64, 2);
        locations.add(second);
        assertSame(initial, snapshots.get(locations));

        snapshots.invalidate();
        List<Location> refreshed = snapshots.get(locations);
        assertNotSame(initial, refreshed);
        assertEquals(List.of(first, second), refreshed);
    }

    @Test
    void inFlightRebuildCannotOverwriteTheNextGeneration() throws Exception {
        TrackedLocationSnapshot snapshots = new TrackedLocationSnapshot();
        World world = world();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Location first = new Location(world, 1, 64, 1) {
            @Override public World getWorld() {
                entered.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return world;
            }
        };
        Location second = new Location(world, 2, 64, 2);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var slow = worker.submit(() -> snapshots.get(List.of(first)));
            List<Location> published;
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                snapshots.clear();
                published = snapshots.get(List.of(second));
            } finally {
                resume.countDown();
            }
            assertSame(first, slow.get(10, TimeUnit.SECONDS).getFirst());
            assertSame(published, snapshots.get(List.of(second)));
            assertEquals(List.of(second), published);
        }
    }

    @Test
    void filtersLocationsWithoutAWorld() {
        TrackedLocationSnapshot snapshots = new TrackedLocationSnapshot();
        Location valid = new Location(world(), 1, 64, 1);

        assertEquals(List.of(valid), snapshots.get(Arrays.asList(null, new Location(null, 2, 64, 2), valid)));
        snapshots.clear();
        assertEquals(List.of(), snapshots.get(List.of()));
    }

    private static World world() {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUID" -> id;
                    case "getName" -> "test-world";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "test-world";
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }
}
