package com.huidu.farmersdelight.command;

import com.huidu.farmersdelight.api.config.ConfigFileUpdater;
import com.huidu.farmersdelight.api.config.ConfigUpdatePolicy;
import com.huidu.farmersdelight.gui.RecipeAccess;
import com.huidu.farmersdelight.recipe.SpecialRecipeRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class GameplayLinksTest {
    private static YamlConfiguration read(String name) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString(Files.readString(Path.of("src/main/resources", name + ".yml")));
        return config;
    }

    @Test
    void concurrentSharesConsumeOneWindowAndCannotExtendItByRetrying() {
        var limiter = new RecipeLinks.Cooldown();
        var first = UUID.randomUUID();
        assertEquals(1, IntStream.range(0, 128).parallel().filter(i -> limiter.accept(first, 50, 10)).count());
        assertFalse(limiter.accept(first, 59, 10));
        assertTrue(limiter.accept(UUID.randomUUID(), 59, 10));
        assertTrue(limiter.accept(first, 60, 10));
        limiter.clear();
        assertTrue(limiter.accept(first, 60, 10));
    }

    @Test
    void privatePreviewDoesNotSpendOrResetTheNamedDeliveryCooldown() {
        var sender = UUID.randomUUID();
        var outgoing = new RecipeLinks.Cooldown();
        assertTrue(outgoing.allowShare(sender, null, 0, 5));
        assertTrue(outgoing.allowShare(sender, "Alex", 0, 5));
        assertTrue(outgoing.allowShare(sender, null, 1, 5));
        assertFalse(outgoing.allowShare(sender, "Steve", TimeUnit.SECONDS.toNanos(5) - 1, 5));
        assertTrue(outgoing.allowShare(sender, "Steve", TimeUnit.SECONDS.toNanos(5), 5));
    }

    @Test
    void senderAndRecipientBothRequireCurrentShareAndRecipePermissions() {
        var allowed = new HashSet<>(List.of("farmersdelight.command", "farmersdelight.command.recipe",
                "farmersdelight.command.recipe.view", "farmersdelight.command.recipe.share"));
        Player player = playerWith(allowed);
        assertTrue(RecipeLinks.mayShare(player, true));
        assertFalse(RecipeLinks.mayShare(player, false));
        for (String permission : List.copyOf(allowed)) {
            allowed.remove(permission);
            assertFalse(RecipeLinks.mayShare(player, true), permission);
            allowed.add(permission);
        }
        assertTrue(RecipeLinks.mayShare(player, true));
    }

    @Test
    void saveSuggestionsAndActionsOnlyAcceptBookmarkableStations() {
        for (String station : List.of("board", "pot", "farmersdelight:cooking_pot", "farmersdelight:cutting_board")) {
            assertTrue(RecipeAccess.supportsType("save", RecipeAccess.typeId(station)), station);
        }
        assertFalse(RecipeAccess.supportsType("save", RecipeAccess.typeId("addon:oven")));
        assertTrue(RecipeAccess.supportsType("view", RecipeAccess.typeId("addon:oven")));
        assertFalse(RecipeAccess.supportsType("save", null));
    }

    @Test
    void specialEntriesRemainShareableButDoNotOfferMaterialActions() {
        String special = SpecialRecipeRegistry.TYPE_ID;
        assertTrue(RecipeAccess.supportsType("view", special));
        assertTrue(RecipeAccess.supportsType("share", special));
        for (String action : List.of("plan", "track")) {
            assertFalse(RecipeAccess.supportsType(action, special));
            assertTrue(RecipeAccess.supportsType(action, "addon:oven"));
            assertTrue(RecipeAccess.supportsType(action, RecipeAccess.typeId("pot")));
        }
    }

    @Test
    void shareNamesKeepTranslationsButStripInteractionsFromChildrenAndArguments() {
        var decorated = Component.text("<yellow>Soup", NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/example")).hoverEvent(Component.text("private")).insertion("insert");
        var name = Component.translatable("addon.meal", decorated).append(decorated)
                .clickEvent(ClickEvent.suggestCommand("/suggest")).insertion("insert");
        var clean = assertInstanceOf(TranslatableComponent.class, RecipeLinks.cardName(name, 0));
        assertEquals("addon.meal", clean.key());
        assertNull(clean.clickEvent());
        assertNull(clean.insertion());
        for (var nested : List.of(clean.children().getFirst(), (Component) clean.arguments().getFirst().value())) {
            assertEquals("<yellow>Soup", CommandSupport.plain(nested));
            assertEquals(NamedTextColor.GREEN, nested.color());
            assertNull(nested.clickEvent());
            assertNull(nested.hoverEvent());
            assertNull(nested.insertion());
        }
        assertNotNull(decorated.clickEvent());
    }

    private static Player playerWith(Set<String> allowed) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("hasPermission")) return allowed.contains(args[0]);
                    throw new AssertionError(method.getName());
                });
    }

    @Test
    void disabledOrUnauthorizedTrackingIsAbsentFromHelpAndCompletion() {
        var enabled = new AtomicBoolean(false);
        var command = new GameplayCommand(null, "track", enabled::get);
        var allowed = new HashSet<>(List.of("farmersdelight.command", "farmersdelight.command.track",
                "farmersdelight.command.recipe", "farmersdelight.command.recipe.view"));
        var player = playerWith(allowed);
        assertFalse(command.canUse(player));
        enabled.set(true);
        assertTrue(command.canUse(player));
        for (String permission : List.copyOf(allowed)) {
            allowed.remove(permission);
            assertFalse(command.canUse(player), permission);
            if (!permission.endsWith(".track")) assertFalse(RecipeAccess.permitted(player));
            allowed.add(permission);
        }
    }

    @Test
    void addingOptionsAndGuiActionsPreservesCustomValuesAndIsIdempotent() throws Exception {
        var config = new YamlConfiguration();
        config.set("config-version", 1);
        config.set("recipe-sharing.enabled", false);
        config.set("recipe-tracking.max-amount", 12);
        config.set("food-information.overrides", List.of("operator"));
        var defaults = read("config");
        var policy = ConfigUpdatePolicy.builder().build();
        ConfigFileUpdater.applyTo(defaults, config, policy);
        assertFalse(config.getBoolean("recipe-sharing.enabled"));
        assertEquals(12, config.getInt("recipe-tracking.max-amount"));
        assertEquals(List.of("operator"), config.getStringList("food-information.overrides"));
        for (String key : List.of("food-information", "food-effects-browser", "station-inspection", "recipe-repeat")) {
            assertEquals(true, config.get(key + ".enabled"), key);
        }
        for (String key : List.of("recipe-planner", "recipe-tracking", "food-collection", "ingredient-preference",
                "ingredient-protection", "station-effects", "crop-inspection")) {
            assertEquals(false, config.get(key + ".enabled"), key);
        }
        assertEquals(0, ConfigFileUpdater.applyTo(defaults, config, policy).addedKeys());
        var gui = new YamlConfiguration();
        gui.set("recipe-view-gui.main-menu.layout", List.of("CUSTOM"));
        gui.set("recipe-view-gui.actions.share", -1);
        var template = read("gui");
        ConfigFileUpdater.copyMissingKeys(template, gui, List.of());
        assertEquals(List.of("CUSTOM"), gui.getStringList("recipe-view-gui.main-menu.layout"));
        assertEquals(-1, gui.getInt("recipe-view-gui.actions.share"));
        assertEquals(2, gui.getInt("recipe-view-gui.actions.track"));
        assertEquals(0, ConfigFileUpdater.copyMissingKeys(template, gui, List.of()));
    }

    @Test
    void permissionsAndBothHelpLocalesCoverAllActions() throws Exception {
        var descriptor = read("paper-plugin");
        for (String suffix : List.of("command.info", "command.effects", "command.collection", "command.track",
                "command.recipe.share", "command.recipe.view", "command.recipe.plan", "use.crop_inspection")) {
            assertEquals(true, descriptor.get("permissions.farmersdelight." + suffix + ".default"), suffix);
        }
        for (String lang : List.of("en_us", "zh_cn")) {
            var messages = read("lang/" + lang);
            for (String action : RecipeLinks.ACTIONS) {
                assertTrue(messages.getString("links.usage_" + action, "").contains("/fd recipe " + action));
            }
            for (String entry : List.of("info", "collection", "effects", "track")) {
                assertTrue(messages.getString("command.help_" + entry + "_usage", "").contains("/fd " + entry));
            }
            assertTrue(messages.getString("console.food.invalid", "").contains("{path}"));
        }
    }
}
