package com.huidu.farmersdelight.food;

import com.huidu.farmersdelight.api.food.FoodEffectInfo;
import com.huidu.farmersdelight.api.food.FoodProfile;
import com.huidu.farmersdelight.api.food.FoodRegistry;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.statistics.TasteHistory;
import org.bukkit.Material;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FoodInformationTest {
    private static final String ID = "bakery:bread";
    private static final FoodEffectInfo SPEED = new FoodEffectInfo("minecraft:speed", 2, 600, .5, false);
    private static final FoodProfile BREAD = new FoodProfile(ID, null, null, ID, "bakery:loaf",
            12, 9.6, 1.6, false, null, List.of(SPEED, SPEED), null, Set.of("c:foods"),
            List.of(new JumpTarget("bakery:oven", "white"), new JumpTarget("bakery:oven", "brown")), true, true);

    @AfterEach void close() { FoodRegistry.clear(); }

    private static Plugin owner(String name) {
        return (Plugin) Proxy.newProxyInstance(FoodInformationTest.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (plugin, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> true;
                    default -> throw new AssertionError(method);
                });
    }

    private static FoodIndex index(Map<String, FoodProfile> foods) {
        return FoodIndex.index(foods, Map.of(), Map.of(), Map.of(ID, "bakery:bread 面包"), Map.of(), Map.of(),
                FoodRegistry.declarations(), Map.of(), FoodOptions.Icons.AUTO, Map.of());
    }

    @Test void detectionRequiresActualConsumabilityAndRetainsComponentPointsAndTicks() {
        assertFalse(FoodProfiles.recognizes(false, false, true, false));
        assertFalse(FoodProfiles.recognizes(false, true, false, false));
        assertTrue(FoodProfiles.recognizes(false, true, true, false));
        assertTrue(FoodProfiles.recognizes(false, true, false, true));
        assertTrue(FoodProfiles.recognizes(true, false, false, false));
        assertEquals(9.6d, FoodProfiles.points(9.6f));
        assertEquals(0d, FoodProfiles.points(0f));
        assertNull(FoodProfiles.points(Float.NaN));
        assertEquals(SPEED, FoodProfiles.potion("minecraft:speed", 1, 600, .5f));
        assertEquals("farmersdelight:soup", FoodProfiles.classify("town:x", Set.of("c:foods/soup", "farmersdelight:meals")));
        assertEquals("farmersdelight:soup", FoodProfiles.classify("farmersdelight:onion_soup", Set.of("farmersdelight:meals")));
        assertEquals("farmersdelight:staple", FoodProfiles.classify("town:onion_soup", Set.of("farmersdelight:meals")));
        assertEquals("farmersdelight:other", FoodProfiles.classify("town:not_meat", Set.of()));
    }

    @Test void vanillaPreviewsKeepDistinctCarriersForUnclassifiedAddonItems() {
        assertEquals(Material.MUSHROOM_STEW, FoodLore.fallback("farmersdelight:other", Material.MUSHROOM_STEW));
        assertEquals(Material.HONEY_BOTTLE, FoodLore.fallback("bakery:nectar", Material.HONEY_BOTTLE));
        assertEquals(Material.APPLE, FoodLore.fallback("farmersdelight:fruit", Material.PAPER));
        assertEquals(Material.PAPER, FoodLore.fallback("bakery:unknown", null));
    }

    @Test void externalItemIdsFallBackBeforeCallingAnyComponentProvider() {
        for (String external : List.of("mmoitems:FOOD:TEST", "addon:Food", "addon:" + "a".repeat(251))) {
            assertFalse(FoodProfiles.supportsProfile(external));
            assertNull(FoodProfiles.detect(external, null, null, false, null));
        }
        assertNull(FoodProfiles.stack("mmoitems:FOOD:TEST"));
        assertTrue(FoodProfiles.supportsProfile("addon:food/desserts.lemon"));
    }

    @Test void rebuildKeepsTrackingOverridesAndRevokesDepartingOwnersImmediately() {
        var addon = owner("Bakery");
        var excluded = FoodOptions.parse(Map.of("id", ID, "tracked", false)).profile();
        FoodRegistry.bind(() -> {});
        assertTrue(FoodRegistry.register(addon, FoodProfile.describe(ID, "bakery:loaf", null, List.of())));
        assertFalse(FoodRegistry.ready());
        assertEquals(Boolean.TRUE, FoodRegistry.tracked(ID));
        assertNull(FoodRegistry.tracked("other:bread"));
        FoodRegistry.bind(() -> {}, Map.of(ID, excluded));
        assertEquals(Boolean.FALSE, FoodRegistry.tracked(ID));
        FoodRegistry.refresh();
        assertEquals(Boolean.FALSE, FoodRegistry.tracked(ID));
        assertTrue(FoodRegistry.register(addon, excluded));
        FoodRegistry.bind(() -> {}, Map.of(ID, FoodProfile.describe(ID, null, "Description", List.of())));
        assertEquals(Boolean.FALSE, FoodRegistry.tracked(ID));
        FoodRegistry.bind(() -> {}, Map.of(ID, BREAD));
        assertEquals(Boolean.TRUE, FoodRegistry.tracked(ID));
        FoodRegistry.bind(() -> {});
        assertEquals(Boolean.FALSE, FoodRegistry.tracked(ID));
        FoodRegistry.unregister(addon);
        assertNull(FoodRegistry.tracked(ID));
        FoodRegistry.bind(() -> {}, Map.of(ID, excluded));
        assertTrue(FoodRegistry.publish(FoodRegistry.declarations().generation(), index(Map.of()).data()));
        assertTrue(FoodRegistry.ready());
        assertEquals(Boolean.FALSE, FoodRegistry.tracked(ID));
    }

    @Test void publishingAnIndexDrainsOnlineViewersInOrderAndInBoundedBatches() {
        var viewers = new ArrayDeque<UUID>();
        for (int i = 0; i < 500; i++) viewers.addLast(new UUID(0, i));
        var expected = List.copyOf(viewers);
        var visited = new ArrayList<UUID>();
        int batches = 0;
        while (!viewers.isEmpty()) {
            int before = visited.size();
            boolean more = FoodInformationService.visitBatch(viewers, visited::add);
            assertTrue(visited.size() > before && visited.size() - before <= 8);
            assertEquals(!viewers.isEmpty(), more);
            batches++;
        }
        assertEquals(63, batches);
        assertEquals(expected, visited);
        assertFalse(FoodInformationService.visitBatch(viewers, ignored -> fail("queue is empty")));
    }

    @Test void removalUsesTheUnderlyingKeyAndKeepsTheEffectNamespace() {
        var key = io.papermc.paper.registry.TypedKey.create(io.papermc.paper.registry.RegistryKey.MOB_EFFECT,
                "town:poison");
        assertEquals("farmersdelight:remove/town/poison", FoodProfiles.removal(key).id());
    }

    @Test void curingPoisonCannotMakeAFoodAPoisonProvider() {
        var cure = FoodProfiles.removal("minecraft:poison");
        var description = FoodProfile.describe(ID, "bakery:buns", null, List.of(cure, SPEED));
        var lookup = index(Map.of(ID, description)).data().byEffect();
        assertEquals(List.of(ID), lookup.get("farmersdelight:remove/minecraft/poison"));
        assertEquals(List.of(ID), lookup.get("minecraft:speed"));
        assertFalse(lookup.containsKey("minecraft:poison"));
    }

    @Test void defaultsAndExplicitListReplacementPreserveOtherFields() {
        var config = new MemoryConfiguration();
        var defaults = FoodOptions.read(config);
        assertTrue(defaults.info() && defaults.effects());
        assertFalse(defaults.collection() || defaults.tasting());
        config.set("food-collection.enabled", true);
        config.set("food-information.enabled", false);
        config.set("food-effects-browser.enabled", false);
        config.set("food-information.index-items-per-tick", Integer.MAX_VALUE);
        config.set("food-information.overrides", List.of(Map.of("id", ID, "nutrition", 0, "effects", List.of())));
        var options = FoodOptions.read(config);
        assertTrue(options.collection() && options.tasting() && options.active());
        assertEquals(128, options.batch());
        var override = options.overrides().get(ID);
        var result = FoodProfiles.merge(BREAD, override.profile(), null, override.replaceEffects());
        assertEquals(9.6, result.saturation());
        assertEquals(0, result.nutrition());
        assertTrue(result.effects().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> FoodOptions.parse(Map.of("id", ID, "nutrition", 1.5)));
        assertThrows(IllegalArgumentException.class, () -> FoodOptions.parse(Map.of("id", ID, "effects",
                List.of(Map.of("id", SPEED.id(), "probability", 2)))));
    }

    private static Player viewer(boolean loaded) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if ("hasResourcePack".equals(method.getName())) return loaded;
                    throw new AssertionError(method);
                });
    }

    @Test void previewModeRespectsTheViewersPackAndServerOverride() {
        var cfg = new MemoryConfiguration();
        var auto = FoodOptions.read(cfg).icons();
        Player plain = viewer(false);
        assertFalse(auto.usePack(plain, ignored -> false));
        assertTrue(auto.usePack(plain, ignored -> true));
        assertTrue(auto.usePack(viewer(true), ignored -> { throw new AssertionError("Java pack already applied"); }));
        cfg.set("food-information.icon-mode", "PACK");
        assertTrue(FoodOptions.read(cfg).icons().usePack(plain, ignored -> false));
        cfg.set("food-information.icon-mode", "vanilla");
        assertFalse(FoodOptions.read(cfg).icons().usePack(viewer(true), ignored -> true));
        assertEquals(org.bukkit.Material.MUSHROOM_STEW, FoodLore.fallback("farmersdelight:soup", null));
        assertEquals(org.bukkit.Material.CARROT, FoodLore.fallback("farmersdelight:vegetable", null));
        var key = net.kyori.adventure.text.Component.translatable("item.farmersdelight.beef_stew");
        var zh = (net.kyori.adventure.text.TranslatableComponent) FoodLore.localize(key, "zh_cn");
        var en = (net.kyori.adventure.text.TranslatableComponent) FoodLore.localize(key, "en_us");
        assertEquals("牛肉炖", zh.fallback());
        assertEquals("Beef Stew", en.fallback());
        assertNull(key.fallback());
    }

    @Test void addonReplacesSameEffectAndPreservesIndependentRolls() {
        var conditional = new FoodEffectInfo(SPEED.id(), null, null, null, true);
        var extra = FoodProfile.describe(ID, null, "bread", List.of(conditional, conditional));
        var combined = FoodProfiles.merge(BREAD, extra, "Bakery", false);
        assertEquals(List.of(conditional, conditional), combined.effects());
        assertEquals("Bakery", combined.addon());
        assertEquals(BREAD.tags(), combined.tags());
        assertThrows(UnsupportedOperationException.class, () -> combined.effects().clear());
        assertThrows(IllegalArgumentException.class, () -> new FoodEffectInfo("speed", 1, 10, .5, false));
    }

    @Test void ownerIdentityRevokesOldPublicationWithoutClobberingReplacement() {
        Plugin first = owner("Bakery"), replacement = owner("Bakery");
        FoodRegistry.bind(() -> {});
        assertTrue(FoodRegistry.register(first, BREAD));
        assertTrue(FoodRegistry.registerCategory(first, new FoodRegistry.Category("bakery:loaf", "Bread")));
        assertTrue(FoodRegistry.registerEffect(first, new FoodRegistry.Effect("bakery:warm",
                FoodRegistry.Kind.BENEFICIAL, null, null, null)));
        assertFalse(FoodRegistry.register(replacement, BREAD));
        var input = FoodRegistry.declarations();
        var snapshot = index(input.foods()).data();
        assertTrue(FoodRegistry.publish(input.generation(), snapshot));
        assertEquals(List.of(ID), FoodRegistry.byEffect(SPEED.id()));
        assertEquals(List.of(ID), FoodRegistry.byStation("bakery:oven"));
        assertThrows(UnsupportedOperationException.class, () -> FoodRegistry.foods().clear());
        FoodRegistry.unregister(first);
        assertFalse(FoodRegistry.publish(input.generation(), snapshot));
        assertFalse(FoodRegistry.ready());
        assertTrue(FoodRegistry.byStation("bakery:oven").isEmpty());
        assertTrue(FoodRegistry.declarations().categories().isEmpty());
        assertTrue(FoodRegistry.declarations().effects().isEmpty());
        assertTrue(FoodRegistry.register(replacement, BREAD));
        FoodRegistry.unregister(first);
        assertEquals(Map.of(ID, BREAD), FoodRegistry.declarations().foods());
    }

    @Test void missingAndHiddenFoodsDoNotInflateCompletionOrLeakThroughSearch() {
        var snapshot = new TasteHistory.Snapshot(TasteHistory.State.READY, Map.of(ID, 4L, "removed:pie", 1L));
        var index = index(Map.of(ID, BREAD));
        var summary = CollectionView.summarize(index, snapshot, food -> true);
        assertEquals(new CollectionView.Progress(1, 1), summary.namespaces().get("bakery"));
        assertEquals(100, summary.namespaces().get("").percent());
        assertFalse(summary.namespaces().containsKey("removed"));
        var search = CollectionView.parse(new String[]{"search", "面包"});
        assertEquals(List.of(ID), search.rows(index, snapshot, FoodOptions.Locked.NO_RECIPE, food -> false));
        assertEquals(List.of(), search.rows(index, snapshot, FoodOptions.Locked.UNKNOWN, food -> false));
        assertEquals(List.of(), search.rows(index, snapshot, FoodOptions.Locked.HIDDEN, food -> false));
        assertEquals(1L, snapshot.count("removed:pie"));
        assertEquals(0L, snapshot.count("never:eaten"));
    }

    @Test void hiddenProgressIsInvalidatedByAccessChangesWithoutNewFoodOrHistory() {
        var history = new TasteHistory.Snapshot(TasteHistory.State.READY, Map.of(ID, 4L));
        var index = index(Map.of(ID, BREAD));
        var granted = CollectionView.summarize(index, history, food -> true, true);
        assertTrue(granted.current(index, history, true));
        assertFalse(granted.current(index, history, false));
        var revoked = CollectionView.summarize(index, history, food -> false, false);
        assertTrue(revoked.current(index, history, false));
        assertFalse(revoked.current(index, history, true));
        assertEquals(new CollectionView.Progress(0, 0), revoked.namespaces().get(""));
        assertFalse(revoked.namespaces().containsKey("bakery"));
        assertEquals(new CollectionView.Progress(1, 1), granted.namespaces().get("bakery"));
        assertEquals(List.of(), CollectionView.ALL.rows(index, history, FoodOptions.Locked.HIDDEN, food -> false));
        assertEquals(List.of(ID), CollectionView.ALL.rows(index, history, FoodOptions.Locked.HIDDEN, food -> true));
    }

    @Test void effectIndexAndStationIndexScaleIndependentlyOfFoodCount() {
        var foods = new LinkedHashMap<String, FoodProfile>();
        for (int i = 0; i < 1200; i++) {
            String id = "market:food_" + i;
            foods.put(id, new FoodProfile(id, null, null, null, "market:food", 1, null, null, null, null,
                    i % 10 == 0 ? List.of(SPEED, SPEED) : List.of(), null, Set.of(),
                    List.of(new JumpTarget("market:oven", "a" + i), new JumpTarget("market:oven", "b" + i)), true, true));
        }
        var index = index(foods);
        assertEquals(120, index.data().byEffect().get(SPEED.id()).size());
        assertEquals(1200, index.data().byStation().get("market:oven").size());
        var unavailable = new TasteHistory.Snapshot(TasteHistory.State.UNAVAILABLE, Map.of());
        var byEffect = CollectionView.parse(new String[]{"effect", SPEED.id()});
        assertEquals(120, byEffect.rows(index, unavailable, FoodOptions.Locked.FULL, food -> true).size());
        assertTrue(CollectionView.parse(new String[]{"uneaten"}).rows(index, unavailable,
                FoodOptions.Locked.FULL, food -> true).isEmpty());
        assertThrows(IllegalStateException.class, () -> unavailable.count(ID));
    }

    @Test void localeFallbackFilesOfferTheSameFoodFieldsAndPotionDescriptions() throws Exception {
        var en = language("en_us");
        var zh = language("zh_cn");
        assertEquals(en.getConfigurationSection("food").getKeys(true), zh.getConfigurationSection("food").getKeys(true));
        for (String name : List.of("speed", "poison", "freezing", "breath_of_the_nautilus")) {
            String key = "food.potion." + name;
            assertTrue(en.isString(key));
            assertNotEquals(en.getString(key), zh.getString(key));
        }
        assertTrue(zh.getString("food.count").contains("{value}"));
        assertTrue(en.getString("food.count").contains("{value}"));
    }

    private YamlConfiguration language(String locale) throws Exception {
        var stream = getClass().getResourceAsStream("/lang/" + locale + ".yml");
        assertNotNull(stream);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            var yaml = new YamlConfiguration();
            yaml.load(reader);
            return yaml;
        }
    }
}
