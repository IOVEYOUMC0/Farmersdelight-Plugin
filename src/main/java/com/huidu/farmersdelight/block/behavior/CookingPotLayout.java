package com.huidu.farmersdelight.block.behavior;

import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.stream.IntStream;

/** Slot groups of a cooking pot layout. The arrays are copied on the way in and out. */
public record CookingPotLayout(
        int[] inputSlots,
        int[] pendingOutputSlots,
        int[] outputSlots,
        int[] containerSlots
) {
    static final int MAX_SLOTS = 54;

    public static final CookingPotLayout DEFAULT = new CookingPotLayout(
            range(0, 6),
            new int[]{6},
            new int[]{8},
            new int[]{7}
    );

    public CookingPotLayout {
        inputSlots = inputSlots == null ? new int[0] : inputSlots.clone();
        pendingOutputSlots = pendingOutputSlots == null ? new int[0] : pendingOutputSlots.clone();
        outputSlots = outputSlots == null ? new int[0] : outputSlots.clone();
        containerSlots = containerSlots == null ? new int[0] : containerSlots.clone();
        checkSize(inputSlots.length, pendingOutputSlots.length, outputSlots.length, containerSlots.length);
    }

    private static void checkSize(int input, int pending, int output, int container) {
        long total = (long) input + pending + output + container;
        if (total > MAX_SLOTS) {
            throw new IllegalArgumentException("Cooking pot has " + total + " slots, maximum " + MAX_SLOTS);
        }
    }

    public static CookingPotLayout custom(int inputSlots, int pendingOutputSlots, int outputSlots, int containerSlots) {
        int inputCount = Math.max(1, inputSlots);
        int pendingCount = Math.max(1, pendingOutputSlots);
        int outputCount = Math.max(1, outputSlots);
        int containerCount = Math.max(0, containerSlots);
        checkSize(inputCount, pendingCount, outputCount, containerCount);

        int index = 0;
        int[] inputs = range(index, inputCount);
        index += inputCount;
        int[] pending = range(index, pendingCount);
        index += pendingCount;
        int[] outputs = range(index, outputCount);
        index += outputCount;
        int[] containers = range(index, containerCount);
        return new CookingPotLayout(inputs, pending, outputs, containers);
    }

    @Override
    public int[] inputSlots() {
        return inputSlots.clone();
    }

    @Override
    public int[] pendingOutputSlots() {
        return pendingOutputSlots.clone();
    }

    @Override
    public int[] outputSlots() {
        return outputSlots.clone();
    }

    @Override
    public int[] containerSlots() {
        return containerSlots.clone();
    }

    int[] inputSlotsInternal() {
        return inputSlots;
    }

    int[] pendingOutputSlotsInternal() {
        return pendingOutputSlots;
    }

    int[] outputSlotsInternal() {
        return outputSlots;
    }

    int[] containerSlotsInternal() {
        return containerSlots;
    }

    public int size() {
        return inputSlots.length + pendingOutputSlots.length + outputSlots.length + containerSlots.length;
    }

    public boolean isInputSlot(int slot) {
        return contains(inputSlots, slot);
    }

    public boolean isOutputSlot(int slot) {
        return contains(outputSlots, slot);
    }

    public boolean isPendingOutputSlot(int slot) {
        return contains(pendingOutputSlots, slot);
    }

    public boolean isContainerSlot(int slot) {
        return contains(containerSlots, slot);
    }

    ItemStack[] migrate(ItemStack[] source, CookingPotLayout target) {
        ItemStack[] result = new ItemStack[target.size()];
        if (!moveGroup(source, result, inputSlots, target.inputSlots)
                || !moveGroup(source, result, pendingOutputSlots, target.pendingOutputSlots)
                || !moveGroup(source, result, outputSlots, target.outputSlots)
                || !moveGroup(source, result, containerSlots, target.containerSlots)) {
            return null;
        }
        return result;
    }

    private static boolean moveGroup(ItemStack[] source, ItemStack[] result, int[] from, int[] to) {
        int next = 0;
        for (int slot : from) {
            ItemStack stack = source[slot];
            if (stack == null || stack.isEmpty()) continue;
            if (next == to.length) return false;
            result[to[next++]] = stack;
        }
        return true;
    }

    public boolean isDefault() {
        return Arrays.equals(inputSlots, DEFAULT.inputSlots)
                && Arrays.equals(pendingOutputSlots, DEFAULT.pendingOutputSlots)
                && Arrays.equals(outputSlots, DEFAULT.outputSlots)
                && Arrays.equals(containerSlots, DEFAULT.containerSlots);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CookingPotLayout that)) {
            return false;
        }
        return Arrays.equals(inputSlots, that.inputSlots)
                && Arrays.equals(pendingOutputSlots, that.pendingOutputSlots)
                && Arrays.equals(outputSlots, that.outputSlots)
                && Arrays.equals(containerSlots, that.containerSlots);
    }

    @Override
    public int hashCode() {
        int result = Arrays.hashCode(inputSlots);
        result = 31 * result + Arrays.hashCode(pendingOutputSlots);
        result = 31 * result + Arrays.hashCode(outputSlots);
        result = 31 * result + Arrays.hashCode(containerSlots);
        return result;
    }

    @Override
    public String toString() {
        return "CookingPotLayout[input=" + Arrays.toString(inputSlots)
                + ", pending=" + Arrays.toString(pendingOutputSlots)
                + ", output=" + Arrays.toString(outputSlots)
                + ", container=" + Arrays.toString(containerSlots) + "]";
    }

    private static int[] range(int start, int count) {
        return IntStream.range(start, start + Math.max(0, count)).toArray();
    }

    private static boolean contains(int[] slots, int slot) {
        for (int candidate : slots) {
            if (candidate == slot) {
                return true;
            }
        }
        return false;
    }
}
