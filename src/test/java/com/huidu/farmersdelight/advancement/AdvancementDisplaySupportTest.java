package com.huidu.farmersdelight.advancement;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdvancementDisplaySupportTest {

    @Test
    void forkHasBothLayoutAndSilentRemoval() throws ReflectiveOperationException {
        assertTrue(AutomaticAdvancementLayout.isSupported());
        var tab = com.fren_gor.ultimateAdvancementAPI.AdvancementTab.class;
        var root = com.fren_gor.ultimateAdvancementAPI.advancement.RootAdvancement.class;
        assertEquals(void.class, tab.getMethod("registerAdvancements", root, java.util.Set.class, boolean.class).getReturnType());
        assertEquals(void.class, tab.getMethod("registerAdvancements", root, java.util.Set.class).getReturnType());
        assertEquals(void.class, com.fren_gor.ultimateAdvancementAPI.UltimateAdvancementAPI.class
                .getMethod("unregisterAdvancementTab", String.class, boolean.class).getReturnType());
    }

    @Test
    void addonsCannotReplaceTheBuiltinTabEvenBeforeStartup() {
        var registry = new AddonAdvancementRegistry(null);
        var root = new AdvancementDef("root", null, null, "title", "description", "task", 0, 0, List.of(), null);
        assertFalse(registry.register("farmersdelight", List.of(root)));
        assertTrue(registry.register("example", List.of(root)));
    }

    @Test
    void theCompileDependencyCarriesTheComponentConstructor() {
        // The plugin builds component displays unconditionally here; if this ever fails, the jar in libs/ was
        // replaced by a build without the fork's component constructor and the English fallback is all that runs.
        assertTrue(AdvancementDisplaySupport.isComponentDisplaySupported());
    }

    @Test
    void aDisplayClassWithoutTheConstructorIsUnsupported() {
        assertFalse(AdvancementDisplaySupport.hasComponentConstructor(String.class),
                "a class without the component constructor must fall back to text");
    }
}
