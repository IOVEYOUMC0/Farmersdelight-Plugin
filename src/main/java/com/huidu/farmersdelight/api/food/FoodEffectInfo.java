package com.huidu.farmersdelight.api.food;

import com.huidu.farmersdelight.api.content.ContentId;

/** Display levels start at one. Null denotes unknown and -1 ticks denotes infinite duration. */
public record FoodEffectInfo(String id, Integer level, Integer durationTicks, Double probability, boolean conditional) {
    public FoodEffectInfo {
        id = ContentId.parse(id).value();
        if (level != null && level <= 0 || durationTicks != null && durationTicks < -1
                || probability != null && (!Double.isFinite(probability) || probability < 0 || probability > 1)) {
            throw new IllegalArgumentException("Invalid effect metadata");
        }
    }
}
