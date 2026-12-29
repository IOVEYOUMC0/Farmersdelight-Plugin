package com.huidu.farmersdelight.manager;

import com.huidu.farmersdelight.manager.StationEffects.Frame;
import com.huidu.farmersdelight.manager.StationEffects.Limits;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.function.Consumer;

import static com.huidu.farmersdelight.manager.StationEffects.SoundGroup.*;
import static org.junit.jupiter.api.Assertions.*;

class StationEffectsTest {
    private static final Limits LIMITS = new Limits(100, 25, 3, 5, 2, 8);

    @Test
    void disabledByDefaultAndBundledLimitsMatchAnUpgradedServer() throws Exception {
        var existing = new YamlConfiguration();
        var bundled = new YamlConfiguration();
        bundled.load(Path.of("src/main/resources/config.yml").toFile());
        assertNull(Limits.read(existing));
        assertTrue(bundled.isBoolean("station-effects.enabled"));
        assertNull(Limits.read(bundled));
        existing.set("station-effects.enabled", true);
        bundled.set("station-effects.enabled", true);
        assertEquals(new Limits(1024, 256, 3, 48, 16, 8), Limits.read(existing));
        assertEquals(Limits.read(existing), Limits.read(bundled));
        var disabled = new StationEffects();
        Consumer<Player> packet = ignored -> fail("filtering must never send a packet itself");
        assertSame(packet, disabled.filter(null, 1, null, packet));
        disabled.close();
    }

    @Test
    void limitsClampBeforeNarrowingAndNeverSquareAnUnboundedRange() {
        var config = new YamlConfiguration();
        config.set("station-effects.enabled", true);
        for (long value : new long[]{1L << 32, -(1L << 32) + 99}) {
            for (String key : new String[]{"max-distance", "far-distance", "far-divisor", "particles-per-tick",
                    "stations-per-tick", "sound-interval"}) config.set("station-effects." + key, value);
            assertEquals(value > 0 ? new Limits(16384, 16384, 64, 4096, 256, 200)
                    : new Limits(1, 0, 1, 0, 0, 0), Limits.read(config));
        }
        config.set("station-effects.max-distance", 9);
        config.set("station-effects.far-distance", 72);
        assertEquals(81, Limits.read(config).far());
    }

    @Test
    void perViewerBudgetCountsDistinctPositionsAndRejectsWholeParticlesWithoutCharging() {
        var first = new Frame(LIMITS.stations());
        var second = new Frame(LIMITS.stations());
        assertTrue(first.allow(LIMITS, 1, 0, 61, 2, null));
        assertFalse(first.allow(LIMITS, 1, 0, 62, 4, null));
        assertTrue(first.allow(LIMITS, 1, 0, 63, 1, null));
        assertFalse(first.allow(LIMITS, 1, 0, 62, 0, POT));
        assertTrue(first.allow(LIMITS, 1, 0, 63, 0, POT));
        assertTrue(first.allow(LIMITS, 1, 0, 61, 2, null));
        assertFalse(first.allow(LIMITS, 1, 0, 61, 1, null));
        assertTrue(second.allow(LIMITS, 1, 0, 62, 5, null));
        assertTrue(second.allow(LIMITS, 1, 0, 61, 0, POT));
        assertTrue(first.allow(LIMITS, 2, 0, 62, 5, null));
        assertFalse(first.allow(LIMITS, 2, 0, 62, 0, POT));
    }

    @Test
    void zeroBudgetsAndInvalidCostsCannotCreateExtraCapacity() {
        var muted = new Limits(100, 25, 1, 0, 1, 0);
        var frame = new Frame(1);
        assertFalse(frame.allow(muted, 0, 0, 1, -1, null));
        assertFalse(frame.allow(muted, 0, 0, 1, 0, null));
        assertFalse(frame.allow(muted, 0, 0, 1, 1, null));
        assertTrue(frame.allow(muted, 0, 0, 2, 0, FRY));
        assertTrue(frame.allow(muted, 0, 0, 2, 0, FRY));
        var none = new Limits(100, 25, 1, 32, 0, 0);
        var closed = new Frame(0);
        assertFalse(closed.allow(none, 0, 0, 1, 0, FRY));
        assertFalse(closed.allow(none, 0, 0, 1, 1, null));
    }

    @Test
    void squaredDistanceGatesAreInclusiveAndFarChannelsDoNotStarveOneAnother() {
        var frame = new Frame(LIMITS.stations());
        for (double invalid : new double[]{-1, 100.01, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertFalse(frame.allow(LIMITS, 0, invalid, 1, 1, null));
        }
        for (int pass = 0; pass < 12; pass++) {
            long tick = pass * 10L;
            assertTrue(frame.allow(LIMITS, tick, 25, 1, 1, null));
            boolean expected = pass % 3 == 0;
            assertEquals(expected, frame.allow(LIMITS, tick, 100, 1, 1, null));
            assertEquals(expected, frame.allow(LIMITS, tick, 26, 1, 0, POT));
            assertEquals(expected, frame.allow(LIMITS, tick, 26, 1, 0, FRY));
        }
    }

    @Test
    void soundCooldownIsPerGroupAcrossPositionsAndReopensAtTheExactInterval() {
        var frame = new Frame(LIMITS.stations());
        assertTrue(frame.allow(LIMITS, 40, 0, 1, 0, CRACKLE));
        assertFalse(frame.allow(LIMITS, 40, 0, 2, 0, CRACKLE));
        assertTrue(frame.allow(LIMITS, 40, 0, 2, 0, FRY));
        assertFalse(frame.allow(LIMITS, 47, 0, 2, 0, CRACKLE));
        assertTrue(frame.allow(LIMITS, 48, 0, 2, 0, CRACKLE));
    }

    @Test
    void aRestartedViewerClockClearsCooldownsEvenForOtherSoundGroups() {
        var frame = new Frame(LIMITS.stations());
        assertTrue(frame.allow(LIMITS, 3, 0, 1, 0, POT));
        assertTrue(frame.allow(LIMITS, 400, 0, 1, 0, FRY));
        assertTrue(frame.allow(LIMITS, 1, 0, 2, 0, FRY));
        assertTrue(frame.allow(LIMITS, 3, 0, 2, 0, POT));
        assertFalse(frame.allow(LIMITS, 3, 0, 2, 0, FRY));
        assertTrue(frame.allow(LIMITS, Integer.MAX_VALUE, 0, 2, 0, POT));
        assertTrue(frame.allow(LIMITS, Integer.MIN_VALUE, 0, 2, 0, POT));
        assertFalse(frame.allow(LIMITS, Integer.MIN_VALUE + 1L, 0, 2, 0, POT));
        assertTrue(frame.allow(LIMITS, Long.MIN_VALUE, 0, 2, 0, POT));
        assertFalse(frame.allow(LIMITS, Long.MIN_VALUE, 0, 2, 0, POT));
        assertTrue(frame.allow(LIMITS, Long.MAX_VALUE, 0, 2, 0, POT));
    }
}
