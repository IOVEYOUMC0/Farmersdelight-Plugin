package com.huidu.farmersdelight.loot;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnifeDropOwnershipTest {

    @Test
    void ruleAndOwnerRemainPairedThroughRefreshAndRemoval() {
        KnifeDropHandler handler = new KnifeDropHandler(null);
        Plugin owner = owner();
        Plugin other = owner();
        KnifeDropRule original = rule("example:raw");
        KnifeDropRule updated = rule("example:updated");

        assertTrue(handler.registerExternalDropRule(owner, "SQUID", original));
        assertFalse(handler.registerExternalDropRule(other, "squid", updated));
        handler.registerExternalDropRule("squid", updated);
        assertFalse(handler.unregisterExternalDropRule("squid"));
        assertFalse(handler.unregisterExternalDropRule(other, "squid"));
        assertSame(original, handler.getDropRules().get("squid"));

        assertTrue(handler.registerExternalDropRule(owner, "squid", updated));
        assertSame(updated, handler.getDropRules().get("squid"));
        assertTrue(handler.unregisterExternalDropRule(owner, "squid"));
        assertFalse(handler.hasDropRule("squid"));
        assertTrue(handler.registerExternalDropRule(other, "squid", original));
    }

    private static KnifeDropRule rule(String itemId) {
        return new KnifeDropRule("squid", itemId, null, 1.0, 0.0, List.of(), List.of());
    }

    private static Plugin owner() {
        return (Plugin) Proxy.newProxyInstance(KnifeDropOwnershipTest.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, arguments) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
