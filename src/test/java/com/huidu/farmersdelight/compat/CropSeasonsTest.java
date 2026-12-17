package com.huidu.farmersdelight.compat;

import org.bukkit.World;
import org.bukkit.event.world.WorldUnloadEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CropSeasonsTest {
    private enum Season { SPRING, SUMMER, FALL, WINTER, RESTORE, DISABLED }

    public static final class Realistic {
        public static Realistic getInstance() { return new Realistic(); }

        public Season getSeason(World world) {
            return world == null ? Season.RESTORE : Season.FALL;
        }
    }

    public interface Calendar {
        static Optional<Calendar> of(World world) {
            return world == null ? Optional.empty() : Optional.of(() -> new Date(new Current(Season.WINTER)));
        }
        Date calendarSnapshot();
    }

    public record Date(Current currentSeason) {}
    public record Current(Season seasonType) {}

    @Test
    void providerBindingsUseThePublicCalendarApiAndIgnoreMissingSeasons() throws Exception {
        World world = world();
        SeasonProvider realistic = SeasonProvider.realistic(Realistic.class);
        SeasonProvider advanced = SeasonProvider.advanced(Calendar.class);
        assertEquals("FALL", realistic.read(world));
        assertNull(realistic.read(null));
        assertEquals("WINTER", advanced.read(world));
        assertNull(advanced.read(null));
        assertThrows(NoSuchMethodException.class, () -> SeasonProvider.advanced(Object.class));
    }

    @Test
    void ticksReadCachedValuesAndFailureInvalidatesOnlyTheAffectedWorld() {
        CropSeasons cache = new CropSeasons();
        World a = world(), b = world();
        AtomicInteger calls = new AtomicInteger();
        cache.update(w -> {
            calls.incrementAndGet();
            return w == a ? "SPRING" : "WINTER";
        }, List.of(a, b), "test");
        for (int i = 0; i < 1000; i++) {
            assertEquals("SPRING", cache.seasonOf(a));
            assertEquals("WINTER", cache.seasonOf(b));
        }
        assertEquals(2, calls.get());
        cache.update(w -> {
            if (w == a) throw new NoClassDefFoundError("provider disabled");
            return "FALL";
        }, List.of(a, b), "test");
        assertNull(cache.seasonOf(a));
        assertEquals("FALL", cache.seasonOf(b));
        cache.onUnload(new WorldUnloadEvent(b));
        assertNull(cache.seasonOf(b));
        cache.update(w -> "SUMMER", List.of(a), "test");
        cache.stop();
        assertNull(cache.seasonOf(a));
    }

    @Test
    void regionReadersSeeTheLastCompleteSnapshotWhileTheProviderIsBusy() throws Exception {
        CropSeasons cache = new CropSeasons();
        World a = world(), b = world();
        cache.update(w -> "FALL", List.of(a, b), "test");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var work = executor.submit(() -> cache.update(w -> {
                if (w == b) {
                    started.countDown();
                    try {
                        assertTrue(resume.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                }
                return "WINTER";
            }, List.of(a, b), "test"));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertEquals("FALL", cache.seasonOf(a));
                assertEquals("FALL", cache.seasonOf(b));
            } finally {
                resume.countDown();
            }
            work.get(5, TimeUnit.SECONDS);
        }
        assertEquals("WINTER", cache.seasonOf(a));
        assertEquals("WINTER", cache.seasonOf(b));
        cache.update(w -> null, List.of(a), "test");
        assertNull(cache.seasonOf(a));
        assertNull(cache.seasonOf(b));
    }

    private static World world() {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getUID")) return id;
                    throw new AssertionError(method);
                });
    }
}
