package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.JumpTarget;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Stable recipe IDs and bounded route choices, never live recipes or stack data. */
record PlanningGoal(JumpTarget target, int amount, boolean expand, Map<UUID, Choice> choices) {
    static final int MAX_CHOICES = 32;
    record Choice(JumpTarget target, String product) {
        static final Choice CLOSED = new Choice(null, "");
    }

    PlanningGoal {
        choices = Map.copyOf(choices);
    }

    PlanningGoal(JumpTarget target, int amount) {
        this(target, amount, false, Map.of());
    }

    PlanningGoal amount(int next) {
        return new PlanningGoal(target, next, expand, choices);
    }

    PlanningGoal choose(UUID material, Choice selection) {
        Map<UUID, Choice> next = new LinkedHashMap<>(choices);
        if (selection == null) next.remove(material);
        else next.put(material, selection);
        return next.size() > MAX_CHOICES ? null : new PlanningGoal(target, amount, expand, next);
    }

    boolean custom() { return expand || !choices.isEmpty(); }

    List<String> encode() {
        var data = new ArrayList<>(List.of(target.typeId(), target.recipeId(), Integer.toString(amount),
                Boolean.toString(expand)));
        choices.forEach((key, option) -> {
            data.add(key.toString());
            data.add(option.target == null ? "" : option.target.typeId());
            data.add(option.target == null ? "" : option.target.recipeId());
            data.add(option.product);
        });
        return List.copyOf(data);
    }

    static PlanningGoal decode(List<String> data, int maximum) {
        if (data == null || data.size() < 4 || data.size() % 4 != 0 || data.size() > 4 + MAX_CHOICES * 4
                || !RecipeAccess.valid(data.get(0)) || !RecipeAccess.valid(data.get(1))
                || data.get(2).length() > 3 || !("true".equals(data.get(3)) || "false".equals(data.get(3)))) return null;
        try {
            int count = Integer.parseInt(data.get(2));
            if (count < 1 || count > maximum) return null;
            Map<UUID, Choice> choices = new LinkedHashMap<>();
            for (int i = 4; i < data.size(); i += 4) {
                if (data.get(i).length() != 36) return null;
                UUID key = UUID.fromString(data.get(i));
                if (choices.containsKey(key)) return null;
                String type = data.get(i + 1);
                String recipe = data.get(i + 2);
                String product = data.get(i + 3);
                if (type.isEmpty() && recipe.isEmpty() && product.isEmpty()) choices.put(key, Choice.CLOSED);
                else if (RecipeAccess.valid(type) && RecipeAccess.valid(recipe) && RecipeAccess.valid(product)) {
                    choices.put(key, new Choice(new JumpTarget(type, recipe), product));
                } else return null;
            }
            return new PlanningGoal(new JumpTarget(data.get(0), data.get(1)), count,
                    Boolean.parseBoolean(data.get(3)), choices);
        } catch (IllegalArgumentException badValue) {
            return null;
        }
    }
}
