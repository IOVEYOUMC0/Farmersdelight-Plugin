package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.util.scheduler.RegionDispatcher;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BuffCommandBatchTest {
    @Test
    void simultaneousOutcomesCountTargetsAndEffectsOnceEvenIfRetirementIsRepeated() throws Exception {
        List<Runnable> jobs = new ArrayList<>();
        var scheduler = new RegionDispatcher() {
            int count;
            public void runAt(World world, int x, int z, Runnable task) { fail("entity only"); }
            public void runForEntity(Entity entity, Runnable task, Runnable retired) {
                switch (count++) {
                    case 0 -> throw new IllegalArgumentException("refused");
                    case 1 -> jobs.add(() -> { retired.run(); retired.run(); task.run(); });
                    default -> jobs.add(() -> { task.run(); retired.run(); });
                }
            }
        };
        List<Player> players = List.of(player(true), player(true), player(true), player(false), player(true));
        List<BuffCommandBatch> results = new CopyOnWriteArrayList<>();
        BuffCommandBatch.dispatch(scheduler, players, player -> {
            if (player == players.getLast()) throw new IllegalStateException("provider");
            return new BuffCommandBatch(1, 0, 0, 3);
        }, results::add);
        assertTrue(results.isEmpty());
        var start = new CyclicBarrier(jobs.size());
        try (var pool = Executors.newFixedThreadPool(jobs.size())) {
            var futures = jobs.stream().map(job -> pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                job.run();
                return null;
            })).toList();
            for (var future : futures) future.get(10, TimeUnit.SECONDS);
        }
        assertEquals(List.of(new BuffCommandBatch(1, 2, 2, 3)), results);
    }

    @Test
    void aFailedRemovalDoesNotHideOtherClearsOrCountAsACompletedPlayer() {
        var player = player(true);
        var ok = new TestBuff("ok");
        var broken = new TestBuff("broken") {
            @Override public void remove(Player player) { throw new IllegalStateException(); }
        };
        CustomBuffRegistry.register(ok);
        CustomBuffRegistry.register(broken);
        try {
            assertEquals(new BuffCommandBatch(0, 1, 0, 1), BuffCommandBatch.clear(player, null));
            assertFalse(ok.active);
            assertTrue(broken.active);
            assertEquals(new BuffCommandBatch(0, 0, 1, 0), BuffCommandBatch.clear(player, ok));
            assertEquals(new BuffCommandBatch(0, 1, 0, 0), BuffCommandBatch.grant(player, ok, 1, 15));
        } finally {
            CustomBuffRegistry.unregister(ok);
            CustomBuffRegistry.unregister(broken);
        }
    }

    static class TestBuff implements CustomBuff {
        private final String id;
        boolean active = true;

        TestBuff(String suffix) { this.id = "test_command:" + suffix; }

        @Override public String id() { return id; }
        @Override public boolean isActive(Player player) { return active; }
        @Override public void remove(Player player) { active = false; }
        @Override public String nameKey() { return "command.recipe_pot"; }
    }

    private static Player player(boolean online) {
        UUID uuid = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isOnline" -> online;
                    case "getUniqueId" -> uuid;
                    default -> throw new AssertionError(method);
                });
    }
}
