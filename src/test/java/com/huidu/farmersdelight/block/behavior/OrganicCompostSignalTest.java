package com.huidu.farmersdelight.block.behavior;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The organic compost comparator mirrors the upstream block: a fresh heap is strongest and a heap one step from
 * rich soil is weakest.
 */
class OrganicCompostSignalTest {

    @Test
    void freshHeapIsStrongestAndLastStageIsWeakest() {
        assertEquals(8, OrganicCompostBlockBehavior.signalFor(7, 0));
        assertEquals(1, OrganicCompostBlockBehavior.signalFor(7, 7));
    }

    @Test
    void signalDecreasesWithEachStage() {
        for (int stage = 0; stage <= 7; stage++) {
            assertEquals(8 - stage, OrganicCompostBlockBehavior.signalFor(7, stage), "stage " + stage);
        }
    }

    @Test
    void customRangeAndOutliersStayInsideTheVanillaRange() {
        assertEquals(4, OrganicCompostBlockBehavior.signalFor(3, 0));
        assertEquals(1, OrganicCompostBlockBehavior.signalFor(3, 3));
        assertEquals(8, OrganicCompostBlockBehavior.signalFor(7, -5), "negative stages behave like stage 0");
        assertEquals(1, OrganicCompostBlockBehavior.signalFor(7, 99), "stages past the range behave like the last stage");
        assertEquals(15, OrganicCompostBlockBehavior.signalFor(Integer.MAX_VALUE, 0),
                "the output never exceeds a comparator's range");
    }

    @Test
    void behaviorOverridesTheComparatorAndRemovalHooks() throws Exception {
        for (String hook : new String[]{"hasAnalogOutputSignal", "getAnalogOutputSignal", "affectNeighborsAfterRemoval"}) {
            assertEquals(OrganicCompostBlockBehavior.class,
                    OrganicCompostBlockBehavior.class.getMethod(hook, Object.class, Object[].class).getDeclaringClass(),
                    hook);
        }
    }
}
