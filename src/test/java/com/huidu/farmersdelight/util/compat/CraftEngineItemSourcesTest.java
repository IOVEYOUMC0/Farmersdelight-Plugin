package com.huidu.farmersdelight.util.compat;

import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.recipe.RecipeContentEpoch;
import com.huidu.farmersdelight.recipe.RecipeSerializer;
import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.core.item.ItemBuildContext;
import net.momirealms.craftengine.core.item.component.DataComponentKeys;
import net.momirealms.craftengine.core.plugin.compatibility.CompatibilityManager;
import net.momirealms.craftengine.core.plugin.compatibility.ItemSource;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.Tag;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import java.lang.reflect.Field;
import java.util.function.Supplier;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CraftEngineItemSourcesTest {
    @Test
    void bedrockHandshakeIsOptionalAndBelongsToTheCurrentConnection() {
        var type = net.momirealms.craftengine.core.entity.player.Player.class;
        boolean supported = java.util.Arrays.stream(type.getMethods())
                .anyMatch(m -> m.getName().equals("hasBedrockExtension") && m.getReturnType() == boolean.class);
        AtomicBoolean connected = new AtomicBoolean();
        var player = type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (instance, method, arguments) -> {
                    if (method.getName().equals("hasBedrockExtension")) return connected.get();
                    throw new AssertionError(method);
                }));
        assertFalse(CraftEnginePackets.bedrockExtension(null));
        assertFalse(CraftEnginePackets.bedrockExtension(player));
        connected.set(true);
        assertEquals(supported, CraftEnginePackets.bedrockExtension(player));
        connected.set(false);
        assertFalse(CraftEnginePackets.bedrockExtension(player));
    }

    private Field blockType;
    private Object originalBlockType;
    private Object originalCodBlockType;

    @BeforeEach
    void installMaterialFixture() throws Exception {
        blockType = Material.class.getDeclaredField("blockType");
        blockType.setAccessible(true);
        originalBlockType = blockType.get(Material.STONE);
        originalCodBlockType = blockType.get(Material.COD);
        blockType.set(Material.STONE, (Supplier<Object>) () -> null);
        blockType.set(Material.COD, (Supplier<Object>) () -> null);
    }

    @AfterEach
    void restoreMaterialFixture() throws Exception {
        blockType.set(Material.STONE, originalBlockType);
        blockType.set(Material.COD, originalCodBlockType);
    }

    @Test
    void validatesSourceIdsWithoutRejectingOriginalCaseOrNamespaces() {
        assertTrue(CraftEngineItemSources.isValidId("itemsadder:Food:Rice_A"));
        assertTrue(CraftEngineItemSources.isValidId("mmoitems:CUSTOM_SWORD:RICE_KNIFE_A"));
        assertTrue(CraftEngineItemSources.isValidId("minecraft:stone"));
        assertFalse(CraftEngineItemSources.isValidId("itemsadder:"));
        assertFalse(CraftEngineItemSources.isValidId("itemsadder:rice|minecraft:stone"));
        assertFalse(CraftEngineItemSources.isValidId("rice"));
    }

    @Test
    void referencedSourcesRoundTripNamespacedIdsAndKeepIndependentStacks() {
        Fixture fixture = new Fixture();
        Source source = new Source("itemsadder");
        fixture.registered.put("itemsadder", source);
        Stack rice = (Stack) fixture.sources.build("itemsadder:Food:Rice_A");
        Stack flour = (Stack) fixture.sources.build("itemsadder:Food:Flour_A");
        assertEquals("itemsadder:Food:Rice_A", fixture.sources.id(rice));
        assertEquals("itemsadder:Food:Flour_A", fixture.sources.id(flour));
        assertEquals(rice.getType(), flour.getType());
        rice.setAmount(3);
        assertEquals(1, source.template.getAmount());
        assertEquals("original data", rice.data);
        assertEquals(1, fixture.sources.build("itemsadder:Food:Rice_A").getAmount());

        String saved = RecipeSerializer.serializeIngredient(new RecipeIngredient.Item(Key.of(fixture.sources.id(rice))));
        assertEquals("itemsadder:Food:Rice_A", saved);
        assertEquals(saved, fixture.sources.id(fixture.sources.build(saved)));
        assertTrue(CraftEngineItemSources.matchesId(saved, "ItemsAdder:Food:Rice_A"));
        assertFalse(CraftEngineItemSources.matchesId(saved, "itemsadder:food:rice_a"));
        assertFalse(CraftEngineItemSources.matchesId(saved, "minecraft:stone"));
        assertFalse(CraftEngineItemSources.matchesId(saved, fixture.sources.id(flour)));
    }

    @Test
    void missingProvidersAreRetriedAndReloadDropsOldBindings() {
        Fixture fixture = new Fixture();
        fixture.sources.configure(List.of("nexo"));
        Stack held = new Stack("chair", "data");
        assertNull(fixture.sources.id(held));
        assertNull(fixture.sources.build("nexo:chair"));
        Source first = new Source("nexo");
        fixture.registered.put("nexo", first);
        assertEquals("nexo:chair", fixture.sources.id(held));
        fixture.sources.build("nexo:chair");
        fixture.sources.build("nexo:chair");
        assertEquals(1, fixture.nexoLookupsAfterRegistration.get());
        Source second = new Source("nexo");
        second.template.data = "reloaded data";
        fixture.registered.put("nexo", second);
        fixture.sources.clear();
        assertEquals("reloaded data", ((Stack) fixture.sources.build("nexo:chair")).data);
        fixture.sources.configure(List.of());
        assertNull(fixture.sources.id(held));
    }

    @Test
    void unknownIdsNullBuildsAndProviderFailuresNeverCreateVanillaItems() {
        Fixture fixture = new Fixture();
        Source source = new Source("itemsadder");
        fixture.registered.put(source.plugin(), source);
        assertNull(fixture.sources.build("unknown:stone"));
        assertNull(fixture.sources.build("itemsadder:"));
        assertNull(fixture.sources.build("itemsadder:missing"));
        assertNull(fixture.sources.build("itemsadder:broken"));
        fixture.sources.configure(List.of("itemsadder", "nexo"));
        fixture.registered.put("nexo", new Source("nexo"));
        source.failId = true;
        assertEquals("nexo:chair", fixture.sources.id(new Stack("chair", "data")));
    }

    @Test
    void identificationConsultsOnlyConfiguredOrReferencedSourcesInStableOrder() {
        Fixture fixture = new Fixture();
        fixture.registered.put("unused", new Source("unused"));
        fixture.registered.put("nexo", new Source("nexo"));
        fixture.registered.put("itemsadder", new Source("itemsadder"));
        fixture.sources.configure(List.of("NEXO", "itemsadder"));
        for (int i = 0; i < 10; i++) {
            assertEquals("itemsadder:chair", fixture.sources.id(new Stack("chair", "data")));
        }
        assertFalse(fixture.lookups.containsKey("unused"));
        assertEquals(1, fixture.lookups.get("itemsadder"));
        assertEquals(1, fixture.lookups.get("nexo"));
    }

    @Test
    void mmoItemsKeepsLegacyTypeAndIdWithoutSplittingUnderscores() {
        Fixture fixture = new Fixture();
        Source source = new Source("mmoitems");
        source.template.customData = new CompoundTag();
        source.template.customData.putString("MMOITEMS_ITEM_TYPE", "CUSTOM_SWORD");
        source.template.customData.putString("MMOITEMS_ITEM_ID", "RICE_KNIFE_A");
        fixture.registered.put("mmoitems", source);
        ItemStack built = fixture.sources.build("mmoitems:CUSTOM_SWORD:RICE_KNIFE_A");
        assertEquals("CUSTOM_SWORD:RICE_KNIFE_A", source.lastBuilt);
        assertEquals("mmoitems:CUSTOM_SWORD:RICE_KNIFE_A", fixture.sources.id(built));
        assertEquals(0, source.idCalls, "the provider's lossy TYPE_ID form must not become the saved identity");
    }

    @Test
    void customFishingIsOptInAndMatchesOnlyRegisteredCaseSensitiveIdsAcrossSizes() {
        Stack fish = fish("Rainbow_Fish");
        AtomicInteger connections = new AtomicInteger();
        CraftEngineItemSources sources = fishingSources(() -> {
            connections.incrementAndGet();
            return new CustomFishingItems(List.of("Rainbow_Fish", "trout"), () -> true, id -> fish);
        });
        assertNull(sources.id(fish));
        assertNull(sources.build("customfishing:Rainbow_Fish"));
        assertEquals(0, connections.get());

        sources.configure(List.of(" CustomFishing "));
        assertNull(sources.id(fish(null)), "plain cod carries no fishing identity");
        assertEquals(1, connections.get(), "only configuration reads the live map");
        String id = "customfishing:Rainbow_Fish";
        ItemStack built = sources.build(id);
        assertNotSame(fish, built);
        assertEquals(id, sources.id(built));
        assertEquals(id, RecipeSerializer.serializeIngredient(new RecipeIngredient.Item(Key.of(sources.id(built)))));
        fish.customData.getCompound("CustomFishing").putFloat("size", 37.5f);
        assertEquals(id, sources.id(fish));
        assertFalse(CraftEngineItemSources.matchesId(sources.id(fish("trout")), id));
        assertNull(sources.id(fish("rainbow_fish")));
        assertNull(sources.build("customfishing:rainbow_fish"));
        assertNull(sources.build("customfishing:trout"), "the built marker must match the requested fish");
        assertEquals(1, connections.get());
        sources.configure(List.of());
        assertNull(sources.id(fish));
    }

    @Test
    void missingOptionalFishingPluginDoesNotBlockCeSources() {
        Fixture fixture = new Fixture();
        fixture.sources.configure(List.of("customfishing", "itemsadder"));
        assertNull(fixture.sources.build("customfishing:trout"));
        assertNull(fixture.sources.id(fish("trout")));
        assertFalse(fixture.lookups.containsKey("customfishing"));
        fixture.registered.put("itemsadder", new Source("itemsadder"));
        assertEquals("itemsadder:Fish:A", fixture.sources.id(fixture.sources.build("itemsadder:Fish:A")));
    }

    @Test
    void customFishingKeepsTheFullIdAfterTheProviderPrefix() {
        assertEquals("CustomFishing:Trout", CustomFishingItems.providerKey("Trout"));
        assertEquals("CustomFishing:item:river:Trout", CustomFishingItems.providerKey("river:Trout"));
        CraftEngineItemSources sources = fishingSources(() ->
                new CustomFishingItems(List.of("river:Trout"), () -> true, CraftEngineItemSourcesTest::fish));
        sources.configure(List.of("customfishing"));
        String requested = "customfishing:river:Trout";
        assertEquals(requested, sources.id(sources.build(requested)));
        assertNull(sources.build("customfishing:Trout"));
    }

    @Test
    void customFishingRetriesLateRegistrationAndForgetsDisabledOrReloadedProviders() {
        AtomicBoolean enabled = new AtomicBoolean(true);
        AtomicInteger attempts = new AtomicInteger();
        CraftEngineItemSources sources = fishingSources(() -> switch (attempts.incrementAndGet()) {
            case 1 -> throw new NoClassDefFoundError("CustomFishing");
            case 2 -> null;
            case 3 -> new CustomFishingItems(List.of("trout"), enabled::get, CraftEngineItemSourcesTest::fish);
            default -> new CustomFishingItems(List.of("carp"), () -> true, CraftEngineItemSourcesTest::fish);
        });
        sources.configure(List.of("customfishing"));
        assertNull(sources.build("customfishing:trout"));
        assertNull(sources.id(fish("trout")));
        assertEquals(1, attempts.get(), "matching must not query a live registry on the region thread");
        sources.bindPendingFishing();
        assertNull(sources.build("customfishing:trout"));
        sources.bindPendingFishing();
        assertNotNull(sources.build("customfishing:trout"));
        enabled.set(false);
        assertNull(sources.id(fish("trout")));
        assertNull(sources.build("customfishing:trout"));
        sources.refreshFishing();
        assertNull(sources.id(fish("trout")));
        assertEquals("customfishing:carp", sources.id(sources.build("customfishing:carp")));
    }

    @Test
    void staleTaggedFishNeverBecomePlainCodOrExposeAnInventedIdentity() {
        AtomicBoolean enabled = new AtomicBoolean(true);
        CraftEngineItemSources sources = fishingSources(() ->
                new CustomFishingItems(List.of("trout"), enabled::get, CraftEngineItemSourcesTest::fish));
        Stack trout = fish("trout");
        assertTrue(sources.identify(fish(null)).vanilla());
        assertFalse(sources.identify(trout).vanilla());
        assertNull(sources.id(trout));
        sources.configure(List.of("customfishing"));
        assertFalse(sources.identify(fish("unknown")).vanilla());
        assertFalse(sources.identify(fish("")).vanilla());
        assertEquals("customfishing:trout", sources.id(trout));
        enabled.set(false);
        assertFalse(sources.identify(trout).vanilla());
        assertNull(sources.id(trout));
        sources.configure(List.of());
        assertFalse(sources.identify(trout).vanilla());
    }

    @Test
    void selectionAndExclusionsShareOneIdentityWithoutInheritingTheCarrier() {
        CraftEngineItemSources sources = fishingSources(() ->
                new CustomFishingItems(List.of("Trout"), () -> true, CraftEngineItemSourcesTest::fish));
        String cod = "minecraft:cod";
        Stack trout = fish("Trout");
        assertTrue(sources.identify(fish(null)).matches("Minecraft:COD", cod));
        assertFalse(sources.identify(trout).matches(cod, cod));
        sources.configure(List.of("customfishing"));
        var id = sources.identify(trout);
        assertFalse(id.vanilla());
        assertNull(id.craftEngineKey());
        assertTrue(id.matches("CustomFishing:Trout", cod));
        assertFalse(id.matches("customfishing:trout", cod));
        assertFalse(id.matches(cod, cod));
        trout.customId = Key.of("farm:trout");
        var ce = sources.identify(trout);
        assertEquals(trout.customId, ce.craftEngineKey());
        assertTrue(ce.matches("FARM:TROUT", cod));
        assertFalse(ce.matches(cod, cod));
    }

    @Test
    void unavailableFishingProviderCannotEnableMaterialFallbackDuringShutdown() {
        CraftEngineItemSources sources = fishingSources(() ->
                new CustomFishingItems(List.of("trout"), () -> { throw new NoClassDefFoundError(); },
                        CraftEngineItemSourcesTest::fish));
        sources.configure(List.of("customfishing"));
        var match = sources.identify(fish("trout"));
        assertFalse(match.vanilla());
        assertFalse(match.matches("minecraft:cod", "minecraft:cod"));
        assertFalse(match.matches("customfishing:trout", "minecraft:cod"));
    }

    @Test
    void onlyFishingConfigOrRegistryChangesInvalidateParsedTemplates() {
        CraftEngineItemSources sources = fishingSources(() -> null);
        long before = RecipeContentEpoch.current();
        sources.configure(List.of("itemsadder"));
        assertEquals(before, RecipeContentEpoch.current());
        sources.configure(List.of("customfishing"));
        assertEquals(++before, RecipeContentEpoch.current());
        sources.configure(List.of("customfishing"));
        assertEquals(++before, RecipeContentEpoch.current());
        sources.refreshFishing();
        assertEquals(++before, RecipeContentEpoch.current());
        sources.configure(List.of());
        assertEquals(++before, RecipeContentEpoch.current());
        sources.configure(List.of());
        assertEquals(before, RecipeContentEpoch.current());
    }

    @Test
    void customFishingBuildsRejectUntaggedFishAndKeepCeAndMmoItemPriority() {
        Stack fish = fish(null);
        CraftEngineItemSources sources = fishingSources(() ->
                new CustomFishingItems(List.of("trout"), () -> true, id -> fish));
        sources.configure(List.of("customfishing"));
        assertNull(sources.build("customfishing:trout"), "tag:false cannot provide a fish ingredient");
        fish.customData = fish("trout").customData;
        fish.customData.putString("MMOITEMS_ITEM_TYPE", "FOOD");
        fish.customData.putString("MMOITEMS_ITEM_ID", "TROUT");
        assertEquals("mmoitems:FOOD:TROUT", sources.id(fish));
        assertNull(sources.build("customfishing:trout"));
        fish.customId = Key.of("example:trout");
        assertEquals("example:trout", sources.id(fish));
        assertNull(sources.build("customfishing:trout"));
    }

    private static CraftEngineItemSources fishingSources(Supplier<CustomFishingItems> provider) {
        return new CraftEngineItemSources(() -> { throw new AssertionError("CustomFishing is a native source"); },
                stack -> item((Stack) stack), item -> (Stack) item.minecraftItem(), provider);
    }

    private static Stack fish(String id) {
        Stack fish = new Stack(null, "cod");
        if (id != null) {
            fish.customData = new CompoundTag();
            CompoundTag tag = new CompoundTag();
            tag.putString("id", id);
            fish.customData.put("CustomFishing", tag);
        }
        return fish;
    }

    @Test
    void customIdentityWinsBeforeLegacyDataAndExternalProviders() {
        Fixture fixture = new Fixture();
        fixture.sources.configure(List.of("itemsadder"));
        fixture.registered.put("itemsadder", new Source("itemsadder"));
        Stack held = new Stack("Food:Rice_A", "data");
        held.customId = Key.of("farmersdelight:rice");
        held.customData = new CompoundTag();
        held.customData.putString("MMOITEMS_ITEM_TYPE", "FOOD");
        held.customData.putString("MMOITEMS_ITEM_ID", "RICE");
        assertEquals("farmersdelight:rice", fixture.sources.id(held));
        assertEquals(1, fixture.wraps.get());
        assertTrue(fixture.lookups.isEmpty());
        assertEquals("farmersdelight:rice", fixture.sources.id(item(held)));
        assertEquals(1, fixture.wraps.get(), "an existing CE wrapper must not be wrapped again");
    }

    @Test
    void legacyIdentitySurvivesAbsentProvidersAndMutableStackChanges() {
        Fixture fixture = new Fixture();
        Stack held = new Stack("Food:Rice_A", "data");
        held.customData = new CompoundTag();
        held.customData.putString("MMOITEMS_ITEM_TYPE", "CUSTOM_SWORD");
        held.customData.putString("MMOITEMS_ITEM_ID", "RICE_KNIFE_A");
        assertEquals("mmoitems:CUSTOM_SWORD:RICE_KNIFE_A", fixture.sources.id(held));
        held.customData.putString("MMOITEMS_ITEM_ID", "RICE_KNIFE_B");
        assertEquals("mmoitems:CUSTOM_SWORD:RICE_KNIFE_B", fixture.sources.id(held));
        assertEquals(2, fixture.wraps.get());
        assertTrue(fixture.lookups.isEmpty());
    }

    @Test
    void sixInputsAndContainerUseOneWrapperEachAcrossTwoThousandPots() {
        Fixture fixture = new Fixture();
        Source source = new Source("itemsadder");
        fixture.registered.put("itemsadder", source);
        fixture.sources.configure(List.of("itemsadder"));
        Stack input = new Stack("Food:Rice_A", "data");
        Stack vanilla = new Stack(null, "data");
        for (int pot = 0; pot < 2000; pot++) {
            for (int slot = 0; slot < 7; slot++) {
                ItemStack stack = (slot & 1) == 0 ? input : vanilla;
                assertEquals((slot & 1) == 0 ? "itemsadder:Food:Rice_A" : null, fixture.sources.id(stack));
            }
        }
        assertEquals(14000, fixture.wraps.get());
        assertEquals(14000, source.idCalls);
        assertFalse(fixture.lookups.containsKey("mmoitems"));
        assertEquals(1, fixture.lookups.get("itemsadder"));
    }

    @Test
    void wrappingFailureIsNotReportedAsAnUnidentifiedVanillaItem() {
        Fixture fixture = new Fixture();
        CraftEngineItemSources unavailable = new CraftEngineItemSources(() -> fixture.manager,
                stack -> { throw new IllegalStateException("CE wrapper unavailable"); },
                value -> (Stack) value.minecraftItem());
        assertThrows(IllegalStateException.class, () -> unavailable.id(new Stack(null, "data")));
        assertTrue(fixture.lookups.isEmpty());
    }

    @Test
    void unreadableLegacyDataStillAllowsOtherProvidersToIdentifyTheItem() {
        Fixture fixture = new Fixture();
        fixture.sources.configure(List.of("itemsadder"));
        fixture.registered.put("itemsadder", new Source("itemsadder"));
        Stack held = new Stack("Food:Rice_A", "data");
        held.failData = true;
        assertEquals("itemsadder:Food:Rice_A", fixture.sources.id(held));
        assertEquals(1, fixture.wraps.get());
    }

    private static final class Fixture {
        final Map<String, ItemSource> registered = new HashMap<>();
        final Map<String, Integer> lookups = new HashMap<>();
        final AtomicInteger nexoLookupsAfterRegistration = new AtomicInteger();
        final AtomicInteger wraps = new AtomicInteger();
        final CompatibilityManager manager = (CompatibilityManager) Proxy.newProxyInstance(
                CompatibilityManager.class.getClassLoader(), new Class<?>[]{CompatibilityManager.class},
                (proxy, method, args) -> {
                    assertEquals("getItemSource", method.getName(), "no sorted itemSources allocation on matching paths");
                    String plugin = (String) args[0];
                    lookups.merge(plugin, 1, Integer::sum);
                    if (plugin.equals("nexo") && registered.containsKey(plugin)) nexoLookupsAfterRegistration.incrementAndGet();
                    return registered.get(plugin);
                });
        final CraftEngineItemSources sources = new CraftEngineItemSources(() -> manager,
                stack -> {
                    wraps.incrementAndGet();
                    return item((Stack) stack);
                }, value -> (Stack) value.minecraftItem());
    }

    private static final class Source implements ItemSource {
        final String plugin;
        final Stack template = new Stack("template", "original data");
        String lastBuilt;
        boolean failId;
        int idCalls;
        Source(String plugin) { this.plugin = plugin; }
        @Override public String plugin() { return plugin; }
        @Override public Item build(String id, ItemBuildContext context) {
            assertNull(context.player());
            lastBuilt = id;
            if (id.equals("missing")) return null;
            if (id.equals("broken")) throw new IllegalArgumentException("missing template");
            template.id = id;
            return item(template);
        }
        @Override public String id(Item item) {
            idCalls++;
            if (failId) throw new IllegalStateException("integration unavailable");
            return ((Stack) item.minecraftItem()).id;
        }
    }

    private static Item item(Stack stack) {
        return (Item) Proxy.newProxyInstance(Item.class.getClassLoader(), new Class<?>[]{Item.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "minecraftItem" -> stack;
                    case "customId" -> Optional.ofNullable(stack.customId);
                    case "hasComponent" -> {
                        assertEquals(DataComponentKeys.CUSTOM_DATA, args[0]);
                        if (stack.failData) throw new IllegalStateException("custom_data unavailable");
                        yield stack.customData != null;
                    }
                    case "getSparrowTag" -> {
                        Object[] path = (Object[]) args[0];
                        assertTrue(path.length > 0);
                        assertNotEquals(DataComponentKeys.CUSTOM_DATA, path[0]);
                        Tag value = stack.customData;
                        for (Object part : path) {
                            value = value instanceof CompoundTag data ? data.get(part.toString()) : null;
                        }
                        yield value;
                    }
                    case "isEmpty" -> false;
                    default -> throw new AssertionError(method.getName());
                });
    }

    private static final class Stack extends ItemStack {
        String id;
        String data;
        CompoundTag customData;
        Key customId;
        boolean failData;
        int amount = 1;
        Stack(String id, String data) { this.id = id; this.data = data; }
        @Override public Material getType() { return "cod".equals(data) ? Material.COD : Material.STONE; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public Stack clone() {
            Stack copy = new Stack(id, data);
            copy.amount = amount;
            copy.customId = customId;
            copy.failData = failData;
            copy.customData = customData == null ? null : customData.copy();
            return copy;
        }
    }
}
