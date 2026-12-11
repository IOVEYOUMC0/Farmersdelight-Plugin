package com.huidu.farmersdelight.api.buff;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuffDisplaySettingsTest {

    @Test
    void defaultsAreVisibleAndShowRemainingDuration() {
        BuffDisplaySettings settings = BuffDisplaySettings.DEFAULT;

        assertEquals("", settings.icon());
        assertEquals(0, settings.priority());
        assertTrue(settings.showDuration());
        assertFalse(settings.showAmplifier());
        assertEquals("beneficial", settings.category());
        assertTrue(settings.visible());
    }

    @Test
    void normalizesCategoryAndNullIcon() {
        BuffDisplaySettings settings = new BuffDisplaySettings(null, 10, false, true, "HARMFUL", false);

        assertEquals("", settings.icon());
        assertEquals("harmful", settings.category());
        assertFalse(settings.visible());
    }

    @Test
    void unknownCategoryFallsBackToBeneficial() {
        BuffDisplaySettings settings = new BuffDisplaySettings("addon:icon", 0, true, false, "other", true);

        assertEquals("beneficial", settings.category());
    }
}
