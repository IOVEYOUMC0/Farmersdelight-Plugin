package com.huidu.farmersdelight.api.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebugToolRegistryTest {
    @Test
    void aDuplicateExtensionCannotReplaceOrUnregisterTheOwner() {
        String name = "registry-test";
        DebugToolExtension first = () -> name;
        DebugToolExtension second = () -> "REGISTRY-TEST";
        try {
            assertTrue(DebugToolRegistry.registerIfAbsent(first));
            assertFalse(DebugToolRegistry.registerIfAbsent(second));
            DebugToolRegistry.unregister(name, second);
            assertSame(first, DebugToolRegistry.find(name));
            DebugToolRegistry.unregister(name, first);
            assertNull(DebugToolRegistry.find(name));
            assertTrue(DebugToolRegistry.registerIfAbsent(second));
            DebugToolRegistry.unregister(name, first);
            assertSame(second, DebugToolRegistry.find(name));
        } finally {
            DebugToolRegistry.unregister(name);
        }
    }
}
