package com.huidu.farmersdelight.effect;

import com.huidu.farmersdelight.api.buff.CustomBuff;
import com.huidu.farmersdelight.api.buff.CustomBuffRegistry;
import com.huidu.farmersdelight.api.effect.FarmersDelightFoodEffects;
import com.huidu.farmersdelight.api.event.FarmersDelightBuffChangeEvent;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EffectManagerLevelPersistenceTest {

    private final List<FarmersDelightBuffChangeEvent> events = new ArrayList<>();
    private final Player player = player(UUID.randomUUID(), persistentDataContainer());
    private final CustomBuff comfort = CustomBuffRegistry.byId("farmersdelight:comfort");
    private final CustomBuff nourishment = CustomBuffRegistry.byId("farmersdelight:nourishment");
    private Field server;
    private Object oldServer;
    private EffectListener listener;

    @BeforeEach
    void start() throws Exception {
        server = Bukkit.class.getDeclaredField("server");
        server.setAccessible(true);
        oldServer = server.get(null);
        var plugins = Proxy.newProxyInstance(PluginManager.class.getClassLoader(), new Class<?>[]{PluginManager.class},
                (proxy, method, args) -> {
                    if ("callEvent".equals(method.getName())) events.add((FarmersDelightBuffChangeEvent) args[0]);
                    return defaultValue(method.getReturnType());
                });
        server.set(null, Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isPrimaryThread" -> true;
                    case "getPluginManager" -> plugins;
                    default -> defaultValue(method.getReturnType());
                }));
        listener = new EffectListener(null);
    }

    @AfterEach
    void stop() throws Exception {
        server.set(null, oldServer);
        EffectListener.untrackPlayer(player.getUniqueId());
        EffectManager.clearPlayer(player);
        CustomBuffRegistry.forget(player);
        CustomBuffRegistry.unregister("farmersdelight:comfort");
        CustomBuffRegistry.unregister("farmersdelight:nourishment");
        if (comfort != null) CustomBuffRegistry.register(comfort);
        if (nourishment != null) CustomBuffRegistry.register(nourishment);
    }

    @Test
    void directFoodAndRegistryGrantsShareTheSameDiff() {
        FarmersDelightFoodEffects.applyComfort(player, 10);
        EffectManager.applyComfort(player, 30);
        assertTrue(CustomBuffRegistry.apply(player, "farmersdelight:comfort", 2, 60));
        FarmersDelightFoodEffects.removeComfort(player);
        FarmersDelightFoodEffects.applyComfort(player, 10, 2);
        assertEquals(List.of(1, 2, 0, 2), events.stream().map(FarmersDelightBuffChangeEvent::getNewLevel).toList());
        assertEquals(2, gains());
    }

    @Test
    void pdcRestoresAndRetriesAreNotNewFoodGrants() {
        FarmersDelightFoodEffects.applyNourishment(player, 30);
        CustomBuffRegistry.saveAll(player);
        EffectManager.clearPlayer(player);
        CustomBuffRegistry.forget(player);
        CustomBuffRegistry.restoreAll(player);
        CustomBuffRegistry.restoreAll(player);
        assertEquals(2, events.size());
        assertTrue(events.getLast().isRestored());
        assertEquals(1, gains());
        listener.onPlayerDeath(new PlayerDeathEvent(player, null, List.of(), 0, null, false));
        assertTrue(events.getLast().isLost());
        FarmersDelightFoodEffects.applyNourishment(player, 30);
        assertEquals(2, gains());
    }

    @Test
    void retryDoesNotReplayLostOrClearedBuffsOrCrossSessions() {
        EffectManager.applyComfort(player, 30);
        CustomBuffRegistry.saveAll(player);
        EffectManager.clearPlayer(player);
        CustomBuffRegistry.forget(player);
        Runnable old = CustomBuffRegistry.restoreOnJoin(player);
        assertTrue(EffectManager.hasComfort(player));
        EffectManager.clearPlayer(player);
        old.run();
        assertTrue(!EffectManager.hasComfort(player));
        CustomBuffRegistry.forget(player);
        Runnable death = CustomBuffRegistry.restoreOnJoin(player);
        listener.onPlayerDeath(new PlayerDeathEvent(player, null, List.of(), 0, null, false));
        death.run();
        assertTrue(!EffectManager.hasComfort(player));
        Runnable milk = CustomBuffRegistry.restoreOnJoin(player);
        CustomBuffRegistry.clearAll(player);
        milk.run();
        assertTrue(!EffectManager.hasComfort(player));
    }

    @Test
    void onlyUntouchedGapsAcceptLateData() {
        Runnable stale = CustomBuffRegistry.restoreOnJoin(player);
        CustomBuffRegistry.forget(player);
        Runnable retry = CustomBuffRegistry.restoreOnJoin(player);
        EffectManager.applyComfort(player, 30);
        CustomBuffRegistry.saveAll(player);
        EffectManager.removeComfort(player);
        stale.run();
        retry.run();
        assertTrue(!EffectManager.hasComfort(player));
        assertEquals(1, gains());
    }

    @Test
    void retryRestoresAnAddonThatWasMissingAtJoinOnce() {
        var late = new AtomicBoolean();
        var restored = new AtomicBoolean();
        var buff = new CustomBuff() {
            @Override public String id() { return "test:late"; }
            @Override public boolean isActive(Player player) { return restored.get(); }
            @Override public void remove(Player player) { restored.set(false); }
            @Override public void restoreState(Player player) { restored.set(late.get()); }
        };
        CustomBuffRegistry.register(buff);
        try {
            Runnable old = CustomBuffRegistry.restoreOnJoin(player);
            CustomBuffRegistry.forget(player);
            Runnable retry = CustomBuffRegistry.restoreOnJoin(player);
            late.set(true);
            old.run();
            assertTrue(!restored.get());
            retry.run();
            assertTrue(restored.get());
            CustomBuffRegistry.clear(player, buff.id());
            retry.run();
            assertTrue(!restored.get());
        } finally {
            CustomBuffRegistry.unregister(buff);
        }
    }

    @Test
    void togglingBuffsDoesNotSuppressImmediateRegrant() {
        EffectManager.applyComfort(player, 30);
        try {
            CustomBuffRegistry.setSystemEnabled(false);
            listener.applySystemEnabled(false);
        } finally {
            CustomBuffRegistry.setSystemEnabled(true);
        }
        EffectManager.applyComfort(player, 30);
        assertEquals(2, gains());
    }

    @Test
    void expiryClosesTheDiffBeforeAnImmediateRegrant() {
        // Exercise the duration ticker without loading the server's potion registry. The first
        // dead check admits a tick; the second skips only its health regeneration branch.
        var skipHealing = new AtomicBoolean();
        Player ticking = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isValid", "isOnline" -> true;
                    case "isDead" -> skipHealing.getAndSet(!skipHealing.get());
                    default -> method.invoke(player, args);
                });
        EffectManager.applyComfort(ticking, 1);
        for (int elapsed = 0; elapsed < 20; elapsed += EffectListener.tickInterval()) EffectManager.tick(ticking);
        assertTrue(events.getLast().isLost());
        EffectManager.applyComfort(ticking, 1);
        assertEquals(2, gains());
    }

    private long gains() {
        return events.stream().filter(event -> event.isGained() && !event.isRestored()).count();
    }

    @Test
    void comfortLevelSurvivesPdcRoundTrip() {
        try {
            EffectManager.applyComfort(player, 30, 3);
            assertEquals(3, EffectManager.comfortLevel(player));

            EffectManager.saveComfortToPdc(player);
            EffectManager.removeComfort(player);
            assertEquals(0, EffectManager.comfortLevel(player));

            assertTrue(EffectManager.restoreComfortFromPdc(player));
            assertEquals(3, EffectManager.comfortLevel(player));
        } finally {
            EffectManager.removeComfort(player);
        }
    }

    private static Player player(UUID id, PersistentDataContainer pdc) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getPersistentDataContainer" -> pdc;
                    case "getName", "toString" -> "test-player";
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static PersistentDataContainer persistentDataContainer() {
        Map<NamespacedKey, Object> values = new HashMap<>();
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(), new Class<?>[]{PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> {
                        values.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "get" -> values.get(args[0]);
                    case "getOrDefault" -> values.getOrDefault(args[0], args[2]);
                    case "has" -> values.containsKey(args[0]);
                    case "remove" -> {
                        values.remove(args[0]);
                        yield null;
                    }
                    case "isEmpty" -> values.isEmpty();
                    case "getKeys" -> values.keySet();
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0.0F;
        if (type == double.class) return 0.0D;
        if (type == char.class) return '\0';
        return null;
    }
}
