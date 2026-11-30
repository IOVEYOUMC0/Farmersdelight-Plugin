package com.huidu.farmersdelight.util.compat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Recorded recipe data plus the id forms handed to and accepted from Kaleidoscope Cookery's registries. */
class KaleidoscopeCompatTest {

    @Test
    void parsesTheRecordedIdsInOrder() {
        assertEquals(List.of("minecraft:beef", "farmersdelight:tomato"),
                KaleidoscopeCompat.parseIngredients("minecraft:beef,farmersdelight:tomato"));
    }

    @Test
    void skipsSegmentsThatAreNotItemIds() {
        assertEquals(List.of("minecraft:beef", "minecraft:porkchop"),
                KaleidoscopeCompat.parseIngredients("minecraft:beef,not a key,minecraft:porkchop"));
        assertEquals(List.of("minecraft:beef", "minecraft:beef"),
                KaleidoscopeCompat.parseIngredients("minecraft:beef,not-an-id,minecraft:beef"),
                "duplicate ids stay because each one is one required unit");
    }

    @Test
    void refusesMoreSegmentsThanTheRecipeItemCanRecord() {
        assertTrue(KaleidoscopeCompat.parseIngredients(
                "a:a,a:b,a:c,a:d,a:e,a:f,a:g,a:h,a:i,a:j").isEmpty());
    }

    @Test
    void refusesEmptyAndOverlongRecordings() {
        assertTrue(KaleidoscopeCompat.parseIngredients(null).isEmpty());
        assertTrue(KaleidoscopeCompat.parseIngredients("  ").isEmpty());
        assertTrue(KaleidoscopeCompat.parseIngredients("x".repeat(2048)).isEmpty());
    }

    @Test
    void aCraftEngineItemIdIsPrefixedForTheOtherRegistry() {
        assertEquals("craftengine:farmersdelight:flint_knife",
                KaleidoscopeCompat.toKnifeRegisterId("farmersdelight:flint_knife"));
        assertEquals("craftengine:farmersdelight:iron_knife",
                KaleidoscopeCompat.toKnifeRegisterId(" FarmersDelight:Iron_Knife "));
    }

    @Test
    void vanillaAndAlreadyPrefixedIdsAreRegisteredAsTheyAre() {
        assertEquals("minecraft:iron_sword", KaleidoscopeCompat.toKnifeRegisterId("minecraft:iron_sword"));
        assertEquals("craftengine:other:knife", KaleidoscopeCompat.toKnifeRegisterId("craftengine:other:knife"));
    }

    @Test
    void multiPartAndMalformedIdsAreNotRegistered() {
        assertNull(KaleidoscopeCompat.toKnifeRegisterId("mmoitems:SWORD:steel_knife"), "a three-part id is not a CE id");
        assertNull(KaleidoscopeCompat.toKnifeRegisterId("knife"));
        assertNull(KaleidoscopeCompat.toKnifeRegisterId(""));
        assertNull(KaleidoscopeCompat.toKnifeRegisterId(null));
    }

    @Test
    void importedIdsLoseTheOtherPluginsPrefix() {
        assertEquals("farmersdelight:flint_knife",
                KaleidoscopeCompat.normalizeKnifeId("craftengine:farmersdelight:flint_knife"));
        assertEquals("minecraft:iron_sword", KaleidoscopeCompat.normalizeKnifeId("Minecraft:Iron_Sword"));
        assertNull(KaleidoscopeCompat.normalizeKnifeId(" "));
    }

    @Test
    void tagMembersKeepNestedReferencesAndLoseTheItemPrefix() {
        assertEquals("#kaleidoscopecookery:other", KaleidoscopeCompat.normalizeTagMember("#KaleidoscopeCookery:Other"));
        assertEquals("kaleidoscopecookery:iron_knife",
                KaleidoscopeCompat.normalizeTagMember("craftengine:kaleidoscopecookery:iron_knife"));
        assertNull(KaleidoscopeCompat.normalizeTagMember("plain"), "a tag member needs a namespace");
        assertNull(KaleidoscopeCompat.normalizeTagMember(null));
    }

    @Test
    void tagKeysAreLowercaseWithoutTheHash() {
        assertEquals("kaleidoscopecookery:kitchen_knife",
                KaleidoscopeCompat.normalizeTagKey("#KaleidoscopeCookery:Kitchen_Knife"));
        assertNull(KaleidoscopeCompat.normalizeTagKey("#"));
        assertNull(KaleidoscopeCompat.normalizeTagKey("kitchen_knife"));
    }

    @Test
    void importedKnivesAreIgnoredWhileTheSwitchIsOff() {
        assertFalse(KaleidoscopeCompat.isImportedKnife("craftengine:farmersdelight:flint_knife"));
        assertFalse(KaleidoscopeCompat.isImportedKnife(null));
    }
}
