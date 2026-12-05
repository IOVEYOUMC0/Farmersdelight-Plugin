package com.huidu.farmersdelight.recipe;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RecipeUnlockRulesTest {
    private static final Predicate<String> NO_TAGS = ignored -> false;
    private RecipeUnlockRules rules;

    @BeforeEach
    void loadBundledRules() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getClassLoader()
                .getResourceAsStream("recipes/discovery_triggers.json")), StandardCharsets.UTF_8)) {
            rules = RecipeUnlockRules.read(reader);
        }
    }

    @Test
    void lemonUnlocksItsCookieWithoutTreatingSugarOrTheCookieAsACondition() {
        String cookie = "fruitsdelight:lemon_cookie";
        assertTrue(matchesNative("fruitsdelight:lemon", cookie));
        assertFalse(matchesNative("minecraft:sugar", cookie));
        assertFalse(matchesNative(cookie, cookie));
    }

    @Test
    void crabbersFishStickRequiresAllThreeUpstreamItemsAtOnce() {
        String cod = "minecraft:cooked_cod";
        String salmon = "minecraft:cooked_salmon";
        String tropical = "crabbersdelight:cooked_tropical_fish";
        var fishStick = NamespacedKey.fromString("crabbersdelight:fish_stick");
        assertFalse(rules.match(salmon, NO_TAGS, () -> List.of(cod, salmon)::contains, true)
                .vanilla().contains(fishStick));
        assertTrue(rules.match(tropical, NO_TAGS, () -> List.of(cod, salmon, tropical)::contains, true)
                .vanilla().contains(fishStick));
    }

    @Test
    void barbecueUsesTheDeclaredTagAndKeepsTheLocalGrillRecipeId() {
        var basin = NamespacedKey.fromString("barbequesdelight:basin_from_logs_stonecutting");
        assertTrue(rules.match("minecraft:oak_log", "minecraft:logs"::equals, this::unexpectedInventory, true)
                .vanilla().contains(basin));
        assertFalse(matchesNative("example:decoration", basin.toString()));
        var grillRecipe = "barbequesdelight:grilling beef";
        assertTrue(rules.hasStationRule(grillRecipe));
        assertTrue(rules.match("barbequesdelight:raw_beef_skewer", NO_TAGS, this::unexpectedInventory, false)
                .stations().contains(grillRecipe));
        assertFalse(rules.match("barbequesdelight:grilled_beef_skewer", NO_TAGS, this::unexpectedInventory, false)
                .stations().contains(grillRecipe));
        assertTrue(rules.match("minecraft:stick", NO_TAGS, this::unexpectedInventory, false)
                .stations().contains("barbequesdelight:skewering barbequesdelight:raw_beef_skewer"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:beef", "minecraft:carrot", "minecraft:potato"})
    void beefStewAcceptsAnyOfItsUpstreamTriggers(String item) {
        assertTrue(rules.match(item, NO_TAGS, this::unexpectedInventory, false)
                .stations().contains("farmersdelight:cooking_pot beef_stew"));
    }

    @Test
    void contentPacksKeepTheirLocalItemAndRecipeIds() {
        assertTrue(matchesNative("corndelight:corn", "corndelight:corn_crate"));
        assertTrue(matchesNative("farmersdelight:tomato", "moredelight:tomato_sandwich"));
        assertFalse(rules.match("fruitsdelight:lemon", NO_TAGS, this::unexpectedInventory, false)
                .vanilla().contains(NamespacedKey.fromString("fruitsdelight:lemon_cookie")));
    }

    private boolean matchesNative(String item, String recipe) {
        return rules.match(item, NO_TAGS, this::unexpectedInventory, true)
                .vanilla().contains(NamespacedKey.fromString(recipe));
    }

    private Predicate<String> unexpectedInventory() {
        return fail("Single-item criteria must not scan the whole inventory");
    }
}
