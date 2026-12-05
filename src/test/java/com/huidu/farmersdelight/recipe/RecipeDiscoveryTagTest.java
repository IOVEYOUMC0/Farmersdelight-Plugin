package com.huidu.farmersdelight.recipe;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RecipeDiscoveryTagTest {
    @Test
    void onlyAnExplicitTriggerIndexesTomatoAndDeduplicatesTheSameRecipe() throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString("""
                legacy:
                  ingredients: ["#c:crops/tomato"]
                sauce:
                  discover-on-tags: ["c:crops/tomato", "#c:crops/tomato"]
                """);
        assertEquals(List.of(), RecipeDiscoveryManager.discoveryTags(yaml.getConfigurationSection("legacy")));
        assertEquals(List.of("c:crops/tomato"),
                RecipeDiscoveryManager.discoveryTags(yaml.getConfigurationSection("sauce")));
        var index = new RecipeDiscoveryManager.ObtainIndex(
                Map.of("demo:cherry_tomato", Set.of("pot sauce", "pot existing_exact")),
                Map.of("c:crops/tomato", Set.of("pot sauce")), RecipeUnlockRules.EMPTY, false);
        assertEquals(Set.of("pot sauce", "pot existing_exact"),
                index.keysFor("demo:cherry_tomato", "c:crops/tomato"::equals));
        assertEquals(Set.of("pot sauce"), index.keysFor("demo:second_tomato", "c:crops/tomato"::equals));
        assertTrue(index.keysFor("minecraft:stone", ignored -> false).isEmpty());
    }
}
