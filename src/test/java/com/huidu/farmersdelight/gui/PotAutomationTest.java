package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.recipe.IngredientProtection;
import com.huidu.farmersdelight.block.behavior.CookingPotLayout;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.recipe.SimulatedCookingPotRecipes;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.huidu.farmersdelight.gui.IngredientPolicy.Choice;
import static com.huidu.farmersdelight.gui.IngredientPolicy.Mode;
import static com.huidu.farmersdelight.gui.PotFillPlan.Mode.ALL;
import static com.huidu.farmersdelight.gui.PotFillPlan.Mode.ONE;
import static com.huidu.farmersdelight.gui.PotFillPlan.Mode.PARTIAL;
import static com.huidu.farmersdelight.recipe.SimulatedCookingPotRecipes.GROUP;
import static org.junit.jupiter.api.Assertions.*;

class PotAutomationTest {
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final YamlConfiguration config = new YamlConfiguration();
    private final RecipeIngredient vegetables = new RecipeIngredient.Tag(Key.of("c:vegetables"));
    private final RecipeIngredient carrot = new RecipeIngredient.Item(Key.of("minecraft:carrot"));
    private final RecipeIngredient potato = new RecipeIngredient.Item(Key.of("minecraft:potato"));
    private final RecipeIngredient choice = new RecipeIngredient.Choice(List.of(carrot, potato));

    @BeforeEach
    void enable() {
        config.set("ingredient-preference.enabled", true);
        config.set("ingredient-protection.enabled", true);
        config.set("ingredient-protection.pdc-keys", List.of("pack:valuable"));
        IngredientPolicy.reload(config);
    }

    @AfterEach
    void disable() {
        IngredientPolicy.shutdown();
    }

    @Test
    void disabledFeaturesDoNotResolveOrReadMetadataAndDropOnlySessionState() {
        assertTrue(IngredientPolicy.choose(first, vegetables, new Choice(Mode.PREFER, "minecraft:potato")));
        var guard = policy().validity();
        IngredientPolicy.reload(new YamlConfiguration());
        assertFalse(guard.getAsBoolean());
        assertTrue(IngredientPolicy.repeatEnabled());
        var disabled = new IngredientPolicy(first, ignored -> fail("No ID lookup"));
        assertTrue(disabled.accepts(new Stack(Material.CARROT, 1, "named"), vegetables));
        assertFalse(disabled.hasPreferences());
        assertFalse(IngredientPolicy.choose(first, vegetables, new Choice(Mode.VANILLA, "")));
        IngredientPolicy.reload(config);
        assertFalse(policy().hasPreferences());
    }

    @Test
    void explicitProtectionRecognizesMarkersAndCustomNamesButIgnoresOrdinaryCeData() {
        config.set("ingredient-protection.namespaces", List.of("relic"));
        config.set("ingredient-protection.items", List.of("minecraft:potato"));
        IngredientPolicy.reload(config);
        var rules = policy();
        assertTrue(rules.allowed(new Stack(Material.CARROT, 1, "ce")));
        for (String trait : List.of("named", "enchanted", "marked", "relic")) {
            assertFalse(rules.allowed(new Stack(Material.CARROT, 1, trait)), trait);
        }
        assertFalse(rules.allowed(new Stack(Material.POTATO)));
    }

    @Test
    void ownersCanShareAnIdAndAChangeInvalidatesTheSnapshot() {
        var a = owner(true);
        var b = owner(true);
        assertFalse(IngredientProtection.register(owner(false), "pack:food"));
        assertFalse(IngredientProtection.register(a, "../invalid"));
        assertTrue(IngredientProtection.register(a, "pack:food"));
        assertFalse(IngredientProtection.register(a, "pack:food"));
        assertTrue(IngredientProtection.register(b, "pack:food"));
        var policy = policy();
        var food = new Stack(Material.CARROT, 1, "ce");
        assertFalse(policy.allowed(food));
        assertEquals(1, IngredientProtection.unregister(a));
        assertFalse(policy().allowed(food));
        assertEquals(1, IngredientProtection.unregister(b));
        assertFalse(policy.isCurrent());
        assertTrue(policy().allowed(food));
        assertTrue(IngredientProtection.register(a, "pack:food"));
        assertEquals(Set.of("pack:food"), IngredientProtection.ids());
        assertThrows(UnsupportedOperationException.class, () -> IngredientProtection.ids().clear());
    }

    @Test
    void protectedSourcesAndServingBowlsAreNeverDebitedEvenInBulk() {
        var recipe = recipe("carrot", vegetables);
        var named = new Stack(Material.CARROT, 5, "named");
        var bowl = new Stack(Material.BOWL, 1, "marked");
        var pot = new ItemStack[9];
        var bag = new ItemStack[]{named, new Stack(Material.POTATO, 2, ""), bowl};
        var plan = checked(recipe, ALL, pot, bag);
        assertEquals(PotFillPlan.Status.READY, plan.status());
        assertEquals(2, plan.batches());
        assertSame(named, plan.storage()[0]);
        assertSame(bowl, plan.storage()[2]);
        assertNull(plan.storage()[1]);
        assertNull(plan.pot()[7]);
        assertEquals(2, plan.pot()[0].getAmount());
        assertEquals(Material.POTATO, plan.pot()[0].getType());
        assertEquals(2, bag[1].getAmount());
        for (int slot : List.of(0, 7)) {
            var shared = pot.clone();
            shared[slot] = named;
            var rejected = checked(recipe, ONE, shared, bag);
            assertEquals(PotFillPlan.Status.PROTECTED, rejected.status());
            assertNull(rejected.storage());
            assertNull(rejected.pot());
            assertSame(named, shared[slot]);
        }
    }

    @Test
    void preferredChoiceCanYieldItsOnlyCarrotToAnExactRequirement() {
        assertTrue(IngredientPolicy.choose(first, choice, new Choice(Mode.PREFER, "minecraft:carrot")));
        var bag = new ItemStack[]{new Stack(Material.POTATO), new Stack(Material.CARROT)};
        var single = checked(recipe("choice", choice), ONE, new ItemStack[9], bag);
        assertSame(bag[0], single.storage()[0]);
        assertNull(single.storage()[1]);
        var overlap = checked(recipe("both", choice, carrot), ONE, new ItemStack[9], bag);
        assertEquals(PotFillPlan.Status.READY, overlap.status());
        assertEquals(Material.POTATO, overlap.pot()[0].getType());
        assertEquals(Material.CARROT, overlap.pot()[1].getType());
        assertNull(overlap.storage()[0]);
        assertNull(overlap.storage()[1]);
        var noDoubleSpend = checked(recipe("both", choice, carrot), ONE, new ItemStack[9], bag[1]);
        assertEquals(PotFillPlan.Status.MISSING, noDoubleSpend.status());
    }

    @Test
    void strictChoiceFailsClosedOnPartialAndDoesNotMutateTheInputArray() {
        assertTrue(IngredientPolicy.choose(first, vegetables, new Choice(Mode.STRICT, "minecraft:carrot")));
        var bag = new ItemStack[]{new Stack(Material.POTATO, 6, "")};
        var pot = new ItemStack[9];
        var dish = recipe("both", vegetables, potato);
        for (var mode : List.of(ONE, PARTIAL, ALL)) {
            var rejected = checked(dish, mode, pot, bag);
            assertEquals(PotFillPlan.Status.MISSING, rejected.status());
            assertNull(rejected.pot());
            assertNull(rejected.storage());
            assertEquals(6, bag[0].getAmount());
            assertNull(pot[0]);
        }
        var accepted = checked(dish, ALL, pot, bag[0], new Stack(Material.CARROT, 2, ""));
        assertEquals(2, accepted.batches());
        assertEquals(4, accepted.storage()[0].getAmount());
        assertNull(accepted.storage()[1]);
    }

    @Test
    void strictChoiceAlsoChecksWhichItemsTheLiveCookerWillActuallyConsume() {
        assertTrue(IngredientPolicy.choose(first, vegetables, new Choice(Mode.STRICT, "minecraft:carrot")));
        var pot = new ItemStack[9];
        pot[0] = new Stack(Material.POTATO);
        pot[1] = new Stack(Material.POTATO);
        // The live cooker would spend both potatoes before looking at a newly inserted carrot.
        // A successful assignment on its own would be a false positive.
        assertNull(checked(recipe("stew", vegetables, choice), ONE, pot, new Stack(Material.CARROT)));
        assertEquals(1, pot[0].getAmount());
        assertNull(pot[2]);
    }

    @Test
    void tagChoicesArePerPlayerAndTheListPreviewKeepsTheSharedTemplateUntouched() {
        var carrot = new Stack(Material.CARROT);
        var potato = new Stack(Material.POTATO);
        var original = List.<ItemStack>of(carrot, potato);
        var previous = policy().validity();
        assertTrue(IngredientPolicy.choose(first, vegetables, new Choice(Mode.STRICT, "minecraft:potato")));
        assertFalse(previous.getAsBoolean());
        var preview = IngredientPreferenceMenu.preview(policy(), vegetables, original);
        assertEquals(1, preview.size());
        assertSame(potato, preview.getFirst());
        assertEquals(2, original.size());
        assertTrue(new IngredientPolicy(second, PotAutomationTest::identify).accepts(carrot, vegetables));
        IngredientPolicy.forget(first);
        assertTrue(policy().accepts(carrot, vegetables));
    }

    @Test
    void modeCycleDoesNotOverridePreciseIngredientMatching() {
        Choice selected = Choice.AUTO;
        for (var mode : List.of(Mode.VANILLA, Mode.POT, Mode.AUTO)) {
            selected = IngredientPreferenceMenu.next(selected, ClickType.SHIFT_LEFT, "farmersdelight:rice");
            assertEquals(mode, selected.mode());
            assertTrue(IngredientPolicy.choose(first, choice, selected));
            var ce = new Stack(Material.CARROT, 1, "ce");
            var vanilla = new Stack(Material.POTATO);
            var prefer = policy().priority(List.of(ce));
            if (mode == Mode.AUTO) assertNull(prefer);
            else {
                assertEquals(mode == Mode.POT, prefer.test(ce, choice));
                assertEquals(mode == Mode.VANILLA, prefer.test(vanilla, choice));
            }
        }
        assertFalse(IngredientPolicy.choose(first, carrot, new Choice(Mode.PREFER, "minecraft:potato")));
        var specific = IngredientPreferenceMenu.next(Choice.AUTO, ClickType.RIGHT, "minecraft:carrot");
        assertEquals(Choice.AUTO, IngredientPreferenceMenu.next(specific, ClickType.RIGHT, "minecraft:carrot"));
        assertNull(IngredientPreferenceMenu.next(Choice.AUTO, ClickType.NUMBER_KEY, "minecraft:carrot"));
    }

    @Test
    void servingRefreshesTheShownRepeatOnceAndDoesNotRelaxTheClickGuard() {
        var soup = recipe("soup", carrot);
        var recipes = new SimulatedCookingPotRecipes(List.of(soup), List.of());
        PotRepeat.remember(first, null, soup, recipes, checked(soup, ONE, new ItemStack[9], new Stack(Material.CARROT)));
        long generation = recipes.recipeGeneration();
        var original = new PotRepeat(PotRepeat.last(first), generation, 41, 18);
        var refreshed = original.refreshed(first, generation, 42, () ->
                new PotRepeat(PotRepeat.last(first), generation, 42, 18));
        assertNotSame(original, refreshed);
        assertFalse(original.current(first, generation, 42));
        assertTrue(refreshed.current(first, generation, 42));
        assertSame(refreshed, refreshed.refreshed(first, generation, 42, () -> fail("unchanged inventory")));
        assertNull(refreshed.refreshed(first, generation + 1, 42, () -> null));
        PotRepeat.forget(first);
        assertNull(refreshed.refreshed(first, generation, 42, () -> null));
    }

    @Test
    void repeatRemembersOnlyCompleteTransfersAndRejectsStaleOrRemovedCustomTargets() {
        var custom = recipe("soup", choice);
        var fallback = recipe("soup", potato);
        var recipes = new SimulatedCookingPotRecipes(List.of(fallback), List.of(custom));
        var completed = checked(custom, ONE, new ItemStack[9], new Stack(Material.CARROT));
        PotRepeat.remember(first, GROUP, custom, recipes, completed);
        var target = PotRepeat.last(first);
        assertSame(custom, target.resolve(recipes, GROUP));
        assertNull(target.resolve(recipes, null));
        assertNull(target.resolve(new SimulatedCookingPotRecipes(List.of(fallback), List.of()), GROUP));
        assertNull(PotRepeat.last(second));
        var button = new PotRepeat(target, recipes.recipeGeneration(), 42, 18);
        assertTrue(button.current(first, recipes.recipeGeneration(), 42));
        assertFalse(button.current(first, recipes.recipeGeneration(), 43));
        assertFalse(button.current(first, recipes.recipeGeneration() + 1, 42));
        assertFalse(button.current(second, recipes.recipeGeneration(), 42));
        var incomplete = recipe("another", carrot, potato);
        var different = new SimulatedCookingPotRecipes(List.of(incomplete), List.of());
        for (var mode : List.of(PARTIAL, ONE)) {
            var plan = checked(incomplete, mode, new ItemStack[9], new Stack(Material.CARROT));
            PotRepeat.remember(first, null, incomplete, different, plan);
            assertSame(target, PotRepeat.last(first));
        }
        PotRepeat.remember(second, GROUP, custom, recipes, completed);
        IngredientPolicy.forget(first);
        assertNull(PotRepeat.last(first));
        assertSame(custom, PotRepeat.last(second).resolve(recipes, GROUP));
        config.set("recipe-repeat.enabled", false);
        IngredientPolicy.reload(config);
        assertNull(PotRepeat.last(second));
        assertNull(PotRepeat.mode(ClickType.SHIFT_RIGHT));
        assertNull(PotRepeat.mode(ClickType.NUMBER_KEY));
        assertEquals(ONE, PotRepeat.mode(ClickType.LEFT));
        assertEquals(ALL, PotRepeat.mode(ClickType.SHIFT_LEFT));
        assertEquals(-1, PotRepeat.slot(-1, 18, "ingredient"));
        assertEquals(18, PotRepeat.slot(-1, 18, "background"));
        assertEquals(11, PotRepeat.slot(11, 18, "container"));
    }

    private PotFillPlan<RecipeIngredient> checked(CookingPotRecipe selected, PotFillPlan.Mode mode,
                                                   ItemStack[] pot, ItemStack... storage) {
        var manager = new SimulatedCookingPotRecipes(List.of(selected), List.of());
        return PotFillValidation.planFill(manager, manager.recipeGeneration(), null, selected, mode,
                CookingPotLayout.DEFAULT, pot, storage, 64, stack -> stack.getType() == Material.BOWL, policy()).plan();
    }

    private static CookingPotRecipe recipe(String id, RecipeIngredient... ingredients) {
        return new CookingPotRecipe(id, List.of(ingredients), null, false, null, 0, 100, null, 0);
    }

    private IngredientPolicy policy() {
        return new IngredientPolicy(first, PotAutomationTest::identify);
    }

    private static String identify(ItemStack item) {
        return switch (((Stack) item).trait) {
            case "ce" -> "pack:food";
            case "relic" -> "relic:food";
            default -> "minecraft:" + item.getType().name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static Plugin owner(boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> "isEnabled".equals(method.getName()) ? enabled : null);
    }

    private static final class Stack extends ItemStack {
        private final Material material;
        private int amount;
        private final String trait;

        Stack(Material material) { this(material, 1, ""); }

        Stack(Material material, int amount, String trait) {
            this.material = material;
            this.amount = amount;
            this.trait = trait;
        }

        @Override public Material getType() { return material; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public boolean isEmpty() { return amount <= 0; }
        @Override public int getMaxStackSize() { return 64; }
        @Override public boolean isSimilar(ItemStack other) {
            return other instanceof Stack s && s.material == material && s.trait.equals(trait);
        }
        @Override public ItemStack clone() { return new Stack(material, amount, trait); }
        @Override public boolean hasItemMeta() { return !trait.isEmpty(); }
        @Override public ItemMeta getItemMeta() {
            var pdc = Proxy.newProxyInstance(PersistentDataContainer.class.getClassLoader(),
                    new Class<?>[]{PersistentDataContainer.class}, (proxy, method, args) ->
                            method.getName().equals("has") && trait.equals("marked")
                                    && NamespacedKey.fromString("pack:valuable").equals(args[0]));
            return (ItemMeta) Proxy.newProxyInstance(ItemMeta.class.getClassLoader(), new Class<?>[]{ItemMeta.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hasDisplayName" -> trait.equals("named");
                        case "hasEnchants" -> trait.equals("enchanted");
                        case "getPersistentDataContainer" -> pdc;
                        default -> null;
                    });
        }
    }
}
