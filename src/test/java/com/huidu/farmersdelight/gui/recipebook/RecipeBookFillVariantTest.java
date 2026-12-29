package com.huidu.farmersdelight.gui.recipebook;

import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.recipe.FillOutcome;
import com.huidu.farmersdelight.api.recipe.RecipeType;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.config.RecipeModules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared book reports a fill attempt on the fill button. A book that configures a button per
 * outcome gets that button; a book that does not gets the status appended as a lore line on the fill
 * button, which is how the book behaved before the per-outcome buttons existed.
 */
class RecipeBookFillVariantTest {

    private static final Path RECIPE_BOOK_GUI = Path.of("src/main/java/com/huidu/farmersdelight/gui/recipebook/RecipeBookGui.java");

    @Test
    void backHistoryIsBoundedAndCannotCallUnloadedOrReplacementRecipeTypes() throws Exception {
        String id = "fdtest:history";
        var retired = new AtomicBoolean();
        RecipeType original = recipeType(id, retired);
        RecipeType replacement = recipeType(id, new AtomicBoolean());
        var closed = new AtomicInteger();
        var player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isOnline" -> true;
                    case "closeInventory" -> { closed.incrementAndGet(); yield null; }
                    default -> throw new AssertionError(method.getName());
                });
        var api = FarmersDelightApi.get();
        try {
            api.registerRecipeType(original);
            var book = new RecipeBookGui();
            var registration = new RecipeBookGui.Registration(original);
            assertSame(original, registration.resolve());
            var viewer = RecipeBookGui.class.getDeclaredField("viewer");
            viewer.setAccessible(true);
            viewer.set(book, player);
            var current = RecipeBookGui.class.getDeclaredField("registration");
            current.setAccessible(true);
            current.set(book, registration);
            var view = RecipeBookGui.class.getDeclaredField("view");
            view.setAccessible(true);
            var remember = RecipeBookGui.class.getDeclaredMethod("remember");
            remember.setAccessible(true);
            for (int i = 0; i < 96; i++) {
                view.set(book, i % 2 == 0 ? RecipeBookGui.View.LIST : RecipeBookGui.View.DETAIL);
                remember.invoke(book);
            }
            var history = RecipeBookGui.class.getDeclaredField("history");
            history.setAccessible(true);
            assertEquals(64, ((Deque<?>) history.get(book)).size());

            var back = RecipeBookGui.class.getDeclaredMethod("back", Player.class, RecipeType.class);
            back.setAccessible(true);
            api.unregisterRecipeType(id);
            retired.set(true);
            assertNull(registration.resolve());
            back.invoke(book, player, null);
            assertEquals(1, closed.get());

            api.registerRecipeType(replacement);
            assertNull(registration.resolve());
            assertSame(replacement, new RecipeBookGui.Registration(replacement).resolve());
            back.invoke(book, player, replacement);
            assertEquals(2, closed.get());
        } finally {
            api.unregisterRecipeType(id);
        }
    }

    private static RecipeType recipeType(String id, AtomicBoolean retired) {
        return (RecipeType) Proxy.newProxyInstance(RecipeType.class.getClassLoader(), new Class<?>[]{RecipeType.class},
                (proxy, method, args) -> {
                    if (retired.get()) throw new AssertionError("Retired callback " + method.getName());
                    return switch (method.getName()) {
                        case "id" -> id;
                        case "recipes" -> List.of();
                        default -> throw new AssertionError(method.getName());
                    };
                });
    }

    @Test
    void addonSearchStopsFilteringAfterDisableAndDoesNotResumeAnOldQuery() throws Exception {
        var config = new YamlConfiguration();
        config.set("recipe-search.enabled", true);
        var book = new RecipeBookGui();
        var query = RecipeBookGui.class.getDeclaredField("query");
        query.setAccessible(true);
        var visible = RecipeBookGui.class.getDeclaredMethod("visibleRecipes", RecipeType.class);
        visible.setAccessible(true);
        record Entry(String id) implements ViewableRecipe {
            public ItemStack result() { return null; }
            public List<ItemStack> inputs() { return List.of(); }
        }
        var entries = List.of(new Entry("soup"), new Entry("sauce"));
        var type = (RecipeType) Proxy.newProxyInstance(RecipeType.class.getClassLoader(),
                new Class<?>[]{RecipeType.class}, (proxy, method, args) -> {
                    if (method.getName().equals("recipes")) return entries;
                    throw new UnsupportedOperationException(method.getName());
                });
        try {
            RecipeModules.reload(config);
            query.set(book, "soup");
            assertEquals(List.of(entries.getFirst()), visible.invoke(book, type));
            RecipeModules.reset();
            assertEquals(entries, visible.invoke(book, type));
            assertEquals("", query.get(book));
            RecipeModules.reload(config);
            assertEquals(entries, visible.invoke(book, type));
        } finally {
            RecipeModules.reset();
        }
    }

    @Test
    void everyOutcomeResolvesToItsOwnButtonOrToTheStatusLine() {
        assertEquals("fill-success", RecipeBookGui.fillVariantKey(FillOutcome.FILLED));
        assertEquals("fill-missing", RecipeBookGui.fillVariantKey(FillOutcome.MISSING_INGREDIENTS));
        assertEquals("fill-inventory-full", RecipeBookGui.fillVariantKey(FillOutcome.INVENTORY_FULL));
        assertNull(RecipeBookGui.fillVariantKey(FillOutcome.NOTHING), "nothing happened, so no button changes");

        assertNull(RecipeBookGui.fillStatusKey(FillOutcome.FILLED), "the filler reopens the station instead");
        assertEquals("gui.recipe.missing_ingredients", RecipeBookGui.fillStatusKey(FillOutcome.MISSING_INGREDIENTS));
        assertEquals("gui.recipe.inventory_full", RecipeBookGui.fillStatusKey(FillOutcome.INVENTORY_FULL));
        assertNull(RecipeBookGui.fillStatusKey(FillOutcome.NOTHING));
    }

    @Test
    void bothShippedLocalesCarryEveryFillText() throws IOException {
        for (String locale : List.of("en_us", "zh_cn")) {
            String json = Files.readString(Path.of("src/main/resources/craftengine/farmersdelight/resourcepack/assets/farmersdelight/lang/" + locale + ".json"));
            for (String key : List.of("gui.recipe.fill", "gui.recipe.fill_hint", "gui.recipe.fill_hint_shift",
                    "gui.recipe.fill_success", "gui.recipe.fill_missing", "gui.recipe.fill_inventory_full")) {
                assertTrue(json.contains("\"" + key + "\""), locale + " is missing " + key);
            }
        }
    }

    @Test
    void theBookLooksUpTheOutcomeButtonBeforeFallingBackToTheStatusLine() throws IOException {
        String source = Files.readString(RECIPE_BOOK_GUI);
        int variantLookup = source.indexOf("cfg.button(variantKey)");
        int loreFallback = source.indexOf("Text.deserialize(I18n.get(statusKey, player))");
        assertTrue(variantLookup > 0, "the book must look up the outcome's own button");
        assertTrue(source.contains("if (variant != null)"), "a configured variant wins over the lore fallback");
        assertTrue(loreFallback > variantLookup, "the lore fallback has to come after the variant lookup");
        assertTrue(source.contains("cfg.button(\"fill\")"), "an unconfigured book keeps the base fill button");
    }
}
