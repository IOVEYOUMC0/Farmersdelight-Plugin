package com.huidu.farmersdelight.util;

import net.momirealms.craftengine.core.util.Key;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RecipeItemTagTest {
    private static final Key LOGS = Key.of("minecraft:logs");
    private static final Key TIMBER = Key.of("demo:timber");

    @Test
    void vanillaOakMatchesTheVanillaLogsTag() {
        assertTrue(CommonTagResolver.matchesItemTag(LOGS, Set.of(), Set.of(), LOGS::equals));
    }

    @Test
    void anOakBasedCustomItemNeedsItsOwnLogsMembership() {
        assertFalse(CommonTagResolver.matchesItemTag(LOGS, Set.of(), Set.of(), ignored -> false));
        assertTrue(CommonTagResolver.matchesItemTag(LOGS, Set.of(), Set.of(LOGS.toString()), ignored -> false));
    }

    @Test
    void vanillaExclusionWinsOverRegisteredOrCraftEngineMembership() {
        assertFalse(CommonTagResolver.matchesItemTag(TIMBER, Set.of(LOGS), Set.of(TIMBER.toString()), LOGS::equals));
        assertFalse(CommonTagResolver.matchesItemTag(TIMBER, Set.of(LOGS), Set.of(),
                key -> TIMBER.equals(key) || LOGS.equals(key)));
    }
}
