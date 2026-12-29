package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.food.FoodConsumptions.Shape;
import com.huidu.farmersdelight.food.FoodConsumptions.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FoodConsumptionsTest {
    @TempDir Path folder;

    @Test void realConsumableTemplatesAndPotionFunctionsKeepTheirDifferentTimeUnits() {
        var file = Path.of("src/main/resources/craftengine/farmersdelight/configuration/items.yml");
        var run = new Source(file, List.of(Shape.RUN));
        var effects = FoodConsumptions.read(Map.of("farmersdelight:beef_stew", run,
                "farmersdelight:apple_cider", run, "farmersdelight:apple_pie_slice", run,
                "farmersdelight:nether_salad", run, "farmersdelight:wheat_dough", run,
                "farmersdelight:hot_cocoa", run, "minecraft:mushroom_stew", run));
        assertEquals(List.of(new FoodEffectInfo("farmersdelight:nourishment", 1, 3600, 1d, false)),
                effects.get("farmersdelight:beef_stew"));
        assertEquals(effects.get("farmersdelight:beef_stew"), effects.get("minecraft:mushroom_stew"));
        assertEquals(List.of(new FoodEffectInfo("minecraft:absorption", 1, 3600, 1d, false)),
                effects.get("farmersdelight:apple_cider"));
        assertEquals(List.of(new FoodEffectInfo("minecraft:speed", 1, 600, 1d, false)),
                effects.get("farmersdelight:apple_pie_slice"));
        assertEquals(List.of(new FoodEffectInfo("minecraft:hunger", 1, 600, .3d, false)),
                effects.get("farmersdelight:wheat_dough"));
        assertEquals(List.of(new FoodEffectInfo("minecraft:nausea", 1, 240, .3d, false)),
                effects.get("farmersdelight:nether_salad"));
        assertEquals(List.of(new FoodEffectInfo(FoodProfiles.DYNAMIC, null, null, null, true)),
                effects.get("farmersdelight:hot_cocoa"));
    }

    @Test void deployedActionsRespectConditionsAndNeverEvaluateProvidersOrGuessFromLore() throws IOException {
        var file = Files.writeString(folder.resolve("items.yml"), """
                items:
                  demo:tea:
                    data:
                      lore: "Nourishment 03:00"
                    events:
                      - 'on': consume
                        conditions: [{type: expression, expression: 'random() < 0.3 && custom()'}]
                        functions:
                          - {type: farmersdelight:comfort, duration: 13, level: 3}
                          - {type: potion_effect, potion_effect: speed, duration: 'custom()', amplifier: 2}
                          - {type: potion_effect, potion_effect: night_vision, target: '@a'}
                      - on: attack
                        functions: [{type: farmersdelight:nourishment}]
                  demo:tonic:
                    events:
                      consume:
                        - {type: potion_effect, potion-effect: 'minecraft:luck'}
                  demo:cycle:
                    template: demo:cycle
                templates:
                  demo:cycle:
                    template: demo:cycle
                """);
        var run = new Source(file, List.of(Shape.RUN));
        var effects = FoodConsumptions.read(Map.of("demo:tea", run, "demo:cycle", run,
                "demo:tonic", new Source(file, List.of(Shape.POTION))));
        assertEquals(List.of(new FoodEffectInfo("farmersdelight:comfort", 3, 260, null, true),
                new FoodEffectInfo("minecraft:speed", 3, null, null, true),
                new FoodEffectInfo(FoodProfiles.DYNAMIC, null, null, null, true)), effects.get("demo:tea"));
        assertEquals(List.of(new FoodEffectInfo("minecraft:luck", 1, 20, 1d, false)), effects.get("demo:tonic"));
        assertFalse(effects.containsKey("demo:cycle"));
        assertTrue(FoodConsumptions.read(Map.of("demo:tonic", run, "demo:tea",
                new Source(file, List.of(Shape.RUN, Shape.RUN)))).isEmpty());
    }

    @Test void opaqueOrStaleSourcesCannotSupplyEffects() throws IOException {
        var bad = Files.writeString(folder.resolve("items.yml"), "items: [");
        var missing = folder.resolve("missing.yml");
        assertTrue(FoodConsumptions.read(Map.of("demo:bad", new Source(bad, List.of(Shape.RUN)),
                "demo:gone", new Source(missing, List.of(Shape.RUN)))).isEmpty());
    }
}
