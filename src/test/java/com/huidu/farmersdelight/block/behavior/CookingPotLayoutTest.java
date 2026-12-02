package com.huidu.farmersdelight.block.behavior;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class CookingPotLayoutTest {

    @Test
    void constructorAndAccessorsCopyArrays() {
        int[] inputs = {0, 1};
        int[] pending = {2};
        int[] outputs = {3};
        int[] containers = {4};
        CookingPotLayout layout = new CookingPotLayout(inputs, pending, outputs, containers);

        inputs[0] = 99;
        pending[0] = 99;
        outputs[0] = 99;
        containers[0] = 99;

        assertArrayEquals(new int[]{0, 1}, layout.inputSlots());
        assertArrayEquals(new int[]{2}, layout.pendingOutputSlots());
        assertArrayEquals(new int[]{3}, layout.outputSlots());
        assertArrayEquals(new int[]{4}, layout.containerSlots());

        layout.inputSlots()[0] = 99;
        layout.pendingOutputSlots()[0] = 99;
        layout.outputSlots()[0] = 99;
        layout.containerSlots()[0] = 99;

        assertArrayEquals(new int[]{0, 1}, layout.inputSlots());
        assertArrayEquals(new int[]{2}, layout.pendingOutputSlots());
        assertArrayEquals(new int[]{3}, layout.outputSlots());
        assertArrayEquals(new int[]{4}, layout.containerSlots());
    }

    @Test
    void equalLayoutsCompareBySlotValues() {
        CookingPotLayout first = new CookingPotLayout(new int[]{0}, new int[]{1}, new int[]{2}, new int[]{3});
        CookingPotLayout second = new CookingPotLayout(new int[]{0}, new int[]{1}, new int[]{2}, new int[]{3});
        CookingPotLayout different = new CookingPotLayout(new int[]{0}, new int[]{1}, new int[]{2}, new int[]{9});

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, different);
    }

    @Test
    void defaultLayoutIsNotMutableThroughItsAccessors() {
        CookingPotLayout.DEFAULT.outputSlots()[0] = 0;
        assertEquals(8, CookingPotLayout.DEFAULT.outputSlots()[0]);
    }
}
