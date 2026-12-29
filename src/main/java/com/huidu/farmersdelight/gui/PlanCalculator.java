package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientMatching;
import com.huidu.farmersdelight.api.recipe.JumpTarget;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure snapshot solver. No Bukkit objects, configuration reads or addon callbacks. */
final class PlanCalculator {
    private static final int MAX_TOOL_SPLITS = 64;
    private static final int MAX_SPLIT_CELLS = 16_384;
    enum Role { MATERIAL, CONTAINER, TOOL }
    record Quantity(int index, int amount) {
        Quantity {
            if (index < 0 || amount <= 0) throw new IllegalArgumentException("Invalid stack");
        }
    }
    record Route(JumpTarget target, int product, List<Quantity> outputs, List<Quantity> inputs) {
        Route {
            outputs = List.copyOf(outputs);
            inputs = List.copyOf(inputs);
            if (inputs.isEmpty() || outputs.stream().noneMatch(q -> q.index == product)) {
                throw new IllegalArgumentException("Incomplete route");
            }
        }
        int yieldCount() {
            int count = 0;
            for (Quantity output : outputs) if (output.index == product) count = Math.addExact(count, output.amount);
            return count;
        }
    }
    record Part(Role role, List<Integer> slots, Route route) {
        Part { slots = List.copyOf(slots); }
    }
    record Input(Route root, int amount, boolean estimate, List<Part> parts, List<Integer> stock,
                 List<Integer> durability, int depth, int maxNodes) {
        Input {
            parts = List.copyOf(parts);
            stock = List.copyOf(stock);
            durability = List.copyOf(durability);
            if (amount < 1 || amount > 256 || depth < 1 || depth > 12 || maxNodes < 1 || maxNodes > 512
                    || stock.size() != durability.size() || parts.size() > maxNodes) {
                throw new IllegalArgumentException("Invalid plan bounds");
            }
        }
    }
    record Line(int index, int needed, int allocated, int uses, int batches, boolean expanded, boolean blocked) { }
    record Result(int batches, List<Line> lines, Map<Integer, Integer> leftovers,
                  int allocated, int needed, boolean estimate) {
        Result {
            lines = List.copyOf(lines);
            leftovers = Collections.unmodifiableMap(new LinkedHashMap<>(leftovers));
        }
        boolean ready() { return !estimate && needed > 0 && allocated == needed; }
        int missing() { return needed - allocated; }
        int percent() { return needed == 0 ? 0 : (int) (100L * allocated / needed); }
    }

    private final Input input;
    private final Set<Integer> visited = new HashSet<>();
    private final Set<Integer> stopped = new HashSet<>();
    private final Set<Integer> expanding = new HashSet<>();
    private final Set<JumpTarget> path = new HashSet<>();
    private final List<Integer> order = new ArrayList<>();
    private final int[] demand;
    private final Map<Integer, Integer> inventory = new LinkedHashMap<>();
    private int edges;

    private PlanCalculator(Input input) {
        this.input = input;
        demand = new int[input.parts.size()];
    }

    static Result calculate(Input input) {
        return new PlanCalculator(input).solve();
    }

    // Each parent contributes its full demand before a shared child is rounded to batches.
    private void visit(Route route, int depth) {
        path.add(route.target);
        for (Quantity q : route.inputs.reversed()) {
            if (++edges > input.maxNodes * 8) throw new ArithmeticException("Too many dependencies");
            if (visited.contains(q.index)) continue;
            Part part = input.parts.get(q.index);
            Route child = part.route;
            if (child != null) {
                expanding.add(q.index);
                if (depth >= input.depth || path.contains(child.target)
                        || child.inputs.stream().anyMatch(need -> expanding.contains(need.index))) {
                    stopped.add(q.index);
                } else {
                    visit(child, depth + 1);
                }
                expanding.remove(q.index);
            }
            if (visited.add(q.index)) order.add(q.index);
        }
        path.remove(route.target);
    }

    private Result solve() {
        visit(input.root, 0);
        Collections.reverse(order);
        List<Integer> tools = new ArrayList<>();
        List<List<Integer>> sources = new ArrayList<>(input.parts.size());
        for (Part part : input.parts) sources.add(part.slots);
        for (int row : order) if (input.parts.get(row).role == Role.TOOL) tools.add(row);
        if (!tools.isEmpty()) {
            for (int slot = 0; slot < input.stock.size(); slot++) sources.add(List.of(slot));
        }
        var allocation = new IngredientMatching.Amounts(input.stock, sources);
        int batches = craft(input.root, input.amount);
        // Reserve known leaf demand before an expandable part can spend its only matching slot.
        // Later branches may add demand for the same leaf, so take only the difference below.
        int[] reserved = new int[demand.length];
        for (int i : order) {
            Part part = input.parts.get(i);
            if (demand[i] > 0 && part.role != Role.TOOL && (part.route == null || stopped.contains(i))) {
                reserved[i] = allocation.take(i, demand[i]);
            }
        }
        Line[] rows = new Line[demand.length];
        for (int i : order) {
            if (demand[i] == 0 || input.parts.get(i).role == Role.TOOL) continue;
            Part part = input.parts.get(i);
            Route route = stopped.contains(i) ? null : part.route;
            int count = demand[i];
            int have = reserved[i] + allocation.take(i, count - reserved[i]);
            int crafts = route == null ? 0 : craft(route, count - have);
            rows[i] = new Line(i, count, have, 0, crafts, route != null, stopped.contains(i));
        }
        tools.removeIf(row -> demand[row] == 0);
        if (!tools.isEmpty()) allocateTools(tools, allocation, rows);
        int needed = 0;
        int allocated = 0;
        List<Line> lines = new ArrayList<>();
        for (int i : order) {
            Line line = rows[i];
            if (line == null) continue;
            // An expanded intermediate is replaced by its inputs. Already owned units still count once.
            allocated = Math.addExact(allocated, line.allocated);
            needed = Math.addExact(needed, line.expanded ? line.allocated : line.needed);
            lines.add(line);
        }
        inventory.values().removeIf(value -> value == 0);
        return new Result(batches, lines, inventory, allocated, needed, input.estimate);
    }

    // Tools are leaves. First allocate uses across all expressions, then reserve the physical
    // stacks. A material or container occupying a requested slot may move to another valid slot.
    private void allocateTools(List<Integer> tools, IngredientMatching.Amounts stock, Line[] rows) {
        tools.sort(Comparator.comparingInt(row -> input.parts.get(row).slots.size()));
        List<List<Integer>> candidates = tools.stream().map(row -> input.parts.get(row).slots).toList();
        int[] used = new int[input.stock.size()];
        boolean possible = assignUses(tools, candidates, input.stock, rows, used, false);
        boolean conflict = false;
        for (int slot = 0; slot < used.length; slot++) {
            if (used[slot] > 0 && stock.take(input.parts.size() + slot, used[slot]) < used[slot]) conflict = true;
        }
        if (!conflict) return;
        // The first pass overestimated capacity where a consumable could not move. Resolve
        // once more with just the unclaimed items, including alternate tools not used above.
        List<Integer> free = new ArrayList<>(Collections.nCopies(used.length, 0));
        boolean[] checked = new boolean[used.length];
        for (List<Integer> slots : candidates) {
            for (int slot : slots) {
                if (checked[slot]) continue;
                checked[slot] = true;
                int row = input.parts.size() + slot;
                stock.take(row, input.stock.get(slot));
                free.set(slot, stock.assigned(row, slot));
            }
        }
        if (!assignUses(tools, candidates, free, rows, new int[used.length], false) && possible) {
            trySharedSlots(tools, candidates, rows);
        }
    }

    // When a consumable can also be a tool, a different split of the same physical stock may
    // satisfy both. Only search small conflicts. Keep the conservative allocation otherwise.
    private void trySharedSlots(List<Integer> tools, List<List<Integer>> candidates, Line[] rows) {
        int slots = input.stock.size();
        List<List<Integer>> ingredients = new ArrayList<>();
        List<Integer> required = new ArrayList<>();
        boolean[] consumed = new boolean[slots];
        for (Line line : rows) {
            if (line == null || line.uses > 0) continue;
            if (!line.expanded && line.allocated < line.needed) return;
            if (line.allocated == 0) continue;
            List<Integer> options = input.parts.get(line.index).slots;
            for (int slot : options) consumed[slot] = true;
            ingredients.add(options);
            required.add(line.allocated);
        }
        long[] uses = new long[slots];
        for (int i : tools) {
            for (int slot : input.parts.get(i).slots) if (consumed[slot]) uses[slot] += demand[i];
        }
        int[] choices = new int[slots];
        int splits = 1;
        for (int slot = 0; slot < slots; slot++) {
            if (uses[slot] == 0 || input.stock.get(slot) <= 0) continue;
            long maxTools = 1 + (uses[slot] - 1) / Math.max(1, input.durability.get(slot));
            long count = 1 + Math.min(maxTools, input.stock.get(slot));
            if (splits * count > MAX_TOOL_SPLITS) return;
            choices[slot] = (int) count;
            splits *= choices[slot];
        }
        if (splits == 1 || splits * slots * rows.length > MAX_SPLIT_CELLS) return;
        var items = new ArrayList<>(input.stock);
        var reusable = new ArrayList<>(input.stock);
        split: for (int trial = 0; trial < splits; trial++) {
            int code = trial;
            for (int slot = 0; slot < slots; slot++) {
                if (choices[slot] == 0) continue;
                int count = code % choices[slot];
                code /= choices[slot];
                reusable.set(slot, count);
                items.set(slot, input.stock.get(slot) - count);
            }
            var available = new IngredientMatching.Amounts(items, ingredients);
            for (int i = 0; i < required.size(); i++) {
                int need = required.get(i);
                if (available.take(i, need) < need) continue split;
            }
            if (assignUses(tools, candidates, reusable, rows, new int[slots], true)) return;
        }
    }

    private boolean assignUses(List<Integer> tools, List<List<Integer>> candidates, List<Integer> stock,
                               Line[] rows, int[] used, boolean requireAll) {
        List<Integer> capacity = new ArrayList<>(stock.size());
        for (int slot = 0; slot < stock.size(); slot++) {
            long uses = (long) stock.get(slot) * Math.max(1, input.durability.get(slot));
            capacity.add((int) Math.min(Integer.MAX_VALUE, uses));
        }
        var cuts = new IngredientMatching.Amounts(capacity, candidates);
        int[] matched = new int[tools.size()];
        boolean complete = true;
        for (int i = 0; i < tools.size(); i++) {
            int required = demand[tools.get(i)];
            matched[i] = cuts.take(i, required);
            if (matched[i] < required) {
                if (requireAll) return false;
                complete = false;
            }
        }
        // Count each physical tool on the first row that needs it. Remaining uses may be
        // shared only with rows assigned to the very same source slot after displacement.
        int[] spare = new int[stock.size()];
        for (int i = 0; i < tools.size(); i++) {
            int row = tools.get(i);
            int have = 0;
            for (int slot : candidates.get(i)) {
                int missing = cuts.assigned(i, slot) - spare[slot];
                if (missing <= 0) {
                    spare[slot] = -missing;
                    continue;
                }
                int durability = Math.max(1, input.durability.get(slot));
                int items = 1 + (missing - 1) / durability;
                spare[slot] = (int) ((long) items * durability - missing);
                used[slot] = Math.addExact(used[slot], items);
                have = Math.addExact(have, items);
            }
            int needed = matched[i] < demand[row] ? Math.addExact(have, 1) : have;
            rows[row] = new Line(row, needed, have, demand[row], 0, false, false);
        }
        return complete;
    }

    private int craft(Route route, int amount) {
        if (amount <= 0) return 0;
        int missing = amount - inventory.getOrDefault(route.product, 0);
        int batches = missing <= 0 ? 0 : 1 + (missing - 1) / route.yieldCount();
        if (batches > 0) {
            for (Quantity supply : route.outputs) {
                inventory.merge(supply.index, Math.multiplyExact(supply.amount, batches), Math::addExact);
            }
            for (Quantity need : route.inputs) {
                demand[need.index] = Math.addExact(demand[need.index], Math.multiplyExact(need.amount, batches));
            }
        }
        inventory.merge(route.product, -amount, Math::addExact);
        return batches;
    }
}
