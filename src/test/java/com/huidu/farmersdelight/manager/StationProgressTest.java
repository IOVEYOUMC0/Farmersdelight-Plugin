package com.huidu.farmersdelight.manager;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StationProgressTest {
    @Test
    void percentRoundsDownAndEveryPartialSecondRoundsUp() {
        check(0, 21, 0, 2);
        check(1, 21, 4, 1);
        check(20, 21, 95, 1);
        check(21, 21, 100, 0);
        check(22, 21, 100, 0);
    }

    @Test
    void corruptOrUnavailableClocksCannotShowMoreThanAFullCook() {
        check(Integer.MIN_VALUE, 40, 0, 2);
        check(Integer.MIN_VALUE, 0, 0, 0);
        check(Integer.MIN_VALUE, -1, 0, 0);
        check(Integer.MAX_VALUE, 1, 100, 0);
        check(Integer.MIN_VALUE, Integer.MAX_VALUE, 0, 107_374_183L);
        check(Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 99, 1);
    }

    private static void check(int ticks, int duration, int percent, long seconds) {
        var progress = new StationProgress(null, ticks, duration, null);
        assertEquals(percent, progress.percent());
        assertEquals(seconds, progress.remainingSeconds());
        assertNull(progress.heated());
    }
}
