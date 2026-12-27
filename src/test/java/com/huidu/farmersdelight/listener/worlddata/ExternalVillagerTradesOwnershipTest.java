package com.huidu.farmersdelight.listener.worlddata;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExternalVillagerTradesOwnershipTest {

    private static final String ID = "ownership_test:trade";
    private final Plugin owner = plugin("owner");

    @AfterEach
    void cleanup() {
        ExternalVillagerTrades.unregister(owner, ID);
        ExternalVillagerTrades.unregister(ID);
    }

    @Test
    void differentOwnersCannotReplaceOrRemoveEachOthersTrade() {
        Plugin second = plugin("second");
        WorldDataConfig.TradeOffer offer = offer("minecraft:apple");

        assertTrue(ExternalVillagerTrades.register(owner, ID, offer));
        assertFalse(ExternalVillagerTrades.register(second, ID, offer));
        assertFalse(ExternalVillagerTrades.unregister(second, ID));
        assertFalse(ExternalVillagerTrades.register(ID, offer("minecraft:bread")));
        assertFalse(ExternalVillagerTrades.unregister(ID));
        assertTrue(ExternalVillagerTrades.isRegistered(ID));
        assertTrue(ExternalVillagerTrades.unregister(owner, ID));
        assertTrue(ExternalVillagerTrades.register(ID, offer));
        assertFalse(ExternalVillagerTrades.unregister(owner, ID));
    }

    @Test
    void sameOwnerCanRefreshItsTradeOnReload() {
        WorldDataConfig.TradeOffer replacement = offer("minecraft:bread");
        assertTrue(ExternalVillagerTrades.register(owner, ID, offer("minecraft:apple")));
        assertTrue(ExternalVillagerTrades.register(owner, ID, replacement));
        assertEquals(List.of(replacement), ExternalVillagerTrades.villagerTradesFor("ownership_test", 1));
        assertTrue(ExternalVillagerTrades.unregister(owner, ID));
    }

    private static WorldDataConfig.TradeOffer offer(String ingredient) {
        return new WorldDataConfig.TradeOffer("ownership_test", 1, ingredient, 1,
                "minecraft:emerald", 1, "minecraft:bread", 1, 12, 1, 0.05f, 0.15);
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(ExternalVillagerTradesOwnershipTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getName")) return name;
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == long.class) return 0L;
                    return null;
                });
    }
}
