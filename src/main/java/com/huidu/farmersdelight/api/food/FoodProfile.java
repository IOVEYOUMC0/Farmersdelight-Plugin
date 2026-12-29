package com.huidu.farmersdelight.api.food;

import com.huidu.farmersdelight.api.content.ContentId;
import com.huidu.farmersdelight.api.recipe.JumpTarget;

import java.util.List;
import java.util.Set;

/** Pure metadata. Saturation is in points before the player's hunger cap. Null scalar fields inherit. */
public record FoodProfile(String id, String addon, String displayName, String displayItemId, String category,
                          Integer nutrition, Double saturation, Double seconds, Boolean alwaysEdible, String remainder,
                          List<FoodEffectInfo> effects, String description, Set<String> tags, List<JumpTarget> recipes,
                          Boolean listed, Boolean tracked) {
    public FoodProfile {
        id = ContentId.parse(id).value();
        if (id.length() > 256 || nutrition != null && nutrition < 0 || invalid(saturation) || invalid(seconds)) {
            throw new IllegalArgumentException("Invalid food metadata");
        }
        if (displayItemId != null) displayItemId = ContentId.parse(displayItemId).value();
        if (remainder != null) remainder = ContentId.parse(remainder).value();
        if (category != null) category = ContentId.parse(category).value();
        effects = effects == null ? List.of() : List.copyOf(effects);
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        recipes = recipes == null ? List.of() : List.copyOf(recipes);
        for (JumpTarget recipe : recipes) {
            if (recipe.recipeId() == null || recipe.typeId() == null) throw new IllegalArgumentException("Missing recipe id");
        }
    }

    private static boolean invalid(Double value) {
        return value != null && (!Double.isFinite(value) || value < 0);
    }

    public String namespace() {
        return id.substring(0, id.indexOf(':'));
    }

    /** Describe a food without replacing its component-based nutrition and timing. */
    public static FoodProfile describe(String id, String category, String description, List<FoodEffectInfo> effects) {
        return new FoodProfile(id, null, null, null, category, null, null, null, null, null,
                effects, description, Set.of(), List.of(), null, null);
    }
}
