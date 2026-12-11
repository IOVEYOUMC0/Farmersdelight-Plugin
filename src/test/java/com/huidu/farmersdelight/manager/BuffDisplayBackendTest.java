package com.huidu.farmersdelight.manager;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BuffDisplayBackendTest {

    @Test
    void parsesOptionalDisplayBackends() {
        assertEquals(BuffBossbarManager.Backend.ICON_HUD,
                BuffBossbarManager.Backend.parse("icon_hud"));
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse("bossbar"));
        assertEquals(BuffBossbarManager.Backend.BETTERHUD,
                BuffBossbarManager.Backend.parse("betterhud"));
        assertEquals(BuffBossbarManager.Backend.NONE,
                BuffBossbarManager.Backend.parse("none"));
    }

    @Test
    void unknownBackendKeepsExistingBossbarBehavior() {
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse("unknown"));
        assertEquals(BuffBossbarManager.Backend.BOSSBAR,
                BuffBossbarManager.Backend.parse(null));
    }
}
