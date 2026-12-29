package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.ViewableRecipe;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.block.behavior.CookingPotCraftingHandler;
import com.huidu.farmersdelight.gui.PlanCalculator.Part;
import com.huidu.farmersdelight.gui.PlanCalculator.Quantity;
import com.huidu.farmersdelight.gui.PlanCalculator.Role;
import com.huidu.farmersdelight.gui.PlanCalculator.Route;
import com.huidu.farmersdelight.gui.PlanningGoal.Choice;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.util.ItemUtils;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.TYPE_COOKING_POT;
import static com.huidu.farmersdelight.recipe.RecipeDiscoveryManager.TYPE_CUTTING_BOARD;

/**
 * Player-thread boundary. Resolve reverse links, validate discovery and run existing matchers here.
 * Only the integer input graph is passed to the solver. Icons belong to one draw.
 */
final class PlanCapture {
    private static final int MAX_OPTIONS = 12;
    record Preview(UUID id, Role role, ItemStack display, String label, List<Choice> routes,
                   int selected, boolean unavailable) { }
    record Snapshot(PlanCalculator.Input input, ItemStack result, List<Preview> previews,
                    List<ItemStack> products, List<JumpTarget> visible, java.util.function.BooleanSupplier current, boolean limited) {
        boolean permitted(Player player) {
            if (!current.getAsBoolean()) return false;
            for (JumpTarget target : visible) if (!RecipeAccess.canView(player, target)) return false;
            return true;
        }
    }
    record Key(Role role, RecipeIngredient ingredient, List<CuttingBoardRecipe.ToolRequirement> tools,
               ItemStack exactContainer) {
        Key(Role role, RecipeIngredient ingredient) {
            this(role, ingredient, List.of(), null);
        }

        static Key tool(List<CuttingBoardRecipe.ToolRequirement> requirements) {
            // An item-shaped tool selector may still exclude items and tags.
            var options = requirements.stream().map(CuttingBoardRecipe.ToolRequirement::asIngredient).toList();
            var display = options.size() == 1 ? options.getFirst() : new RecipeIngredient.Choice(options);
            return new Key(Role.TOOL, display, List.copyOf(requirements), null);
        }

        static Key container(String id, ItemStack exact) {
            // CE containers match by ID. All others require isSimilar, independent of count.
            // This key lives only on the player thread and does not serialize or rebuild stacks.
            RecipeIngredient item = new RecipeIngredient.Item(net.momirealms.craftengine.core.util.Key.of(id));
            return new Key(Role.CONTAINER, item, List.of(), exact == null ? null : exact.asOne());
        }
    }
    private record Need(Key key, int count, ItemStack display, CuttingBoardRecipe board) { }
    private record Batch(JumpTarget target, List<Need> needs, List<ItemStack> outputs, boolean estimate) { }
    private record Option(Choice choice, Batch batch, ItemStack result) { }

    private final FarmersDelightPlugin plugin;
    private final Player player;
    private final PlanningSettings settings;
    private final PlanningGoal goal;
    private final boolean screen;
    private final boolean explore;
    private final IngredientPolicy policy;
    private final List<ItemStack> storage;
    private final List<Integer> durability;
    private final List<Part> parts = new ArrayList<>();
    private final List<Preview> previews = new ArrayList<>();
    private final Map<Key, Integer> keys = new LinkedHashMap<>();
    private final List<Need> definitions = new ArrayList<>();
    private final Map<JumpTarget, Batch> batches = new HashMap<>();
    private final List<ItemStack> outputs = new ArrayList<>();
    private final Map<JumpTarget, List<Integer>> products = new LinkedHashMap<>();
    private final List<Integer> depths = new ArrayList<>();
    private final long start;
    private int lookups;
    private boolean limited;

    PlanCapture(FarmersDelightPlugin plugin, Player player, PlanningSettings settings,
                PlanningGoal goal, boolean screen, boolean explore, boolean subtract) {
        this.plugin = plugin;
        this.player = player;
        this.settings = settings;
        this.goal = goal;
        this.screen = screen;
        this.explore = explore;
        policy = IngredientPolicy.forPlayer(player);
        storage = subtract ? Arrays.stream(player.getInventory().getStorageContents())
                .filter(item -> item != null && !item.isEmpty()).toList() : List.of();
        durability = new ArrayList<>(Collections.nCopies(storage.size(), 0));
        start = System.nanoTime();
    }

    private static int uses(ItemStack item) {
        if (item.getType().getMaxDurability() <= 0 && !item.hasItemMeta()) return Integer.MAX_VALUE;
        if (!(item.getItemMeta() instanceof Damageable meta) || meta.isUnbreakable()) return Integer.MAX_VALUE;
        int max = meta.hasMaxDamage() ? meta.getMaxDamage() : item.getType().getMaxDurability();
        return max <= 0 ? Integer.MAX_VALUE : Math.max(1, max - Math.max(0, meta.getDamage()));
    }

    Snapshot build() {
        Batch root = resolve(goal.target());
        if (root == null) return null;
        ItemStack main = root.outputs.getFirst();
        Route first = route(root, main, 0);
        // Breadth first: a shared expression first receives its shallowest expansion depth.
        for (int i = 0; i < definitions.size(); i++) {
            Need need = definitions.get(i);
            int depth = depths.get(i);
            if (depth > 0 && exhausted()) throw new ArithmeticException("Plan capture budget exceeded");
            buildRow(need, depth);
        }
        var input = new PlanCalculator.Input(first, goal.amount(), root.estimate, parts,
                storage.stream().map(ItemStack::getAmount).toList(), durability, settings.depth(), settings.nodes());
        return new Snapshot(input, main, List.copyOf(previews), List.copyOf(outputs),
                List.copyOf(batches.keySet()), policy.validity(), limited);
    }

    private boolean exhausted() {
        return lookups >= settings.nodes() || System.nanoTime() - start >= settings.millis() * 1_000_000L;
    }

    private Route route(Batch batch, ItemStack selected, int depth) {
        List<Quantity> inputs = new ArrayList<>();
        for (Need need : batch.needs) {
            int index = keys.computeIfAbsent(need.key, ignored -> {
                if (definitions.size() >= settings.nodes()) throw new ArithmeticException("Too many ingredients");
                definitions.add(need);
                depths.add(depth);
                return definitions.size() - 1;
            });
            inputs.add(new Quantity(index, need.count));
        }
        // Prefer exact expressions when the total stock cannot satisfy every demand.
        inputs.sort(Comparator.comparing(q -> !(definitions.get(q.index()).key.ingredient instanceof RecipeIngredient.Item)));
        List<Quantity> produced = new ArrayList<>();
        int product = -1;
        for (ItemStack item : batch.outputs) {
            int id = product(batch.target, item);
            if (item == selected) product = id;
            produced.add(new Quantity(id, item.getAmount()));
        }
        return new Route(batch.target, product, produced, inputs);
    }

    private int product(JumpTarget target, ItemStack item) {
        List<Integer> ids = products.computeIfAbsent(target, ignored -> new ArrayList<>());
        for (int index : ids) if (item.isSimilar(outputs.get(index))) return index;
        ids.add(outputs.size());
        outputs.add(item);
        return outputs.size() - 1;
    }

    private void buildRow(Need need, int depth) {
        List<Integer> accepted = new ArrayList<>();
        RecipeIngredient ingredient = need.key.ingredient;
        for (int i = 0; i < storage.size(); i++) {
            if (matches(need, storage.get(i))) accepted.add(i);
        }
        if (need.key.role == Role.TOOL) {
            for (int slot : accepted) {
                if (durability.get(slot) == 0) durability.set(slot, uses(storage.get(slot)));
            }
            accepted.sort(Comparator.comparingInt(durability::get).reversed());
        } else if (policy.hasPreferences()) {
            accepted.sort(Comparator.comparingInt(i -> policy.rank(storage.get(i), ingredient)));
        }
        if (!screen && !explore) {
            parts.add(new Part(need.key.role, accepted, null));
            return;
        }

        UUID id = UUID.nameUUIDFromBytes((need.key.role + ":" + ingredient.stableKey()).getBytes(StandardCharsets.UTF_8));
        Choice preference = goal.choices().get(id);
        boolean canExpand = explore && need.key.role == Role.MATERIAL && depth < settings.depth();
        if (!screen && (!canExpand || (preference == null ? !goal.expand() : preference.target() == null))) {
            if (!canExpand) unavailable(preference, -1, false, false);
            parts.add(new Part(need.key.role, accepted, null));
            return;
        }
        List<ItemStack> items = new ArrayList<>();
        if (need.display != null) items.add(need.display);
        else {
            var chosen = policy.choice(ingredient);
            if (chosen.mode() == IngredientPolicy.Mode.STRICT || chosen.mode() == IngredientPolicy.Mode.PREFER) {
                ItemStack preferred = ItemUtils.createItem(chosen.id());
                if (usable(preferred) && matches(need, preferred)) items.add(preferred);
            }
            candidates(ingredient, items);
        }
        List<Option> routes = canExpand ? alternatives(need, items) : List.of();
        int selected = -1;
        if (preference == null && goal.expand() && !routes.isEmpty()) selected = 0;
        if (preference != null) {
            for (int i = 0; i < routes.size(); i++) {
                if (routes.get(i).choice.equals(preference)) selected = i;
            }
        }
        boolean unavailable = unavailable(preference, selected, screen, limited);
        Option active = selected < 0 ? null : routes.get(selected);
        Route route = active == null ? null : route(active.batch, active.result, depth + 1);
        parts.add(new Part(need.key.role, accepted, route));
        if (screen) {
            ItemStack display = active == null ? null : active.result;
            if (display == null && !items.isEmpty()) display = items.getFirst();
            if (display == null && !accepted.isEmpty()) display = storage.get(accepted.getFirst()).clone();
            String label = switch (ingredient) {
                case RecipeIngredient.Item item -> item.key().toString();
                case RecipeIngredient.Tag tag -> "#" + tag.key();
                case RecipeIngredient.Choice ignored -> "";
            };
            previews.add(new Preview(id, need.key.role, display, label, routes.stream().map(Option::choice).toList(),
                    selected, unavailable));
        }
    }

    static boolean unavailable(Choice choice, int selected, boolean screen, boolean limited) {
        if (choice == null || choice.target() == null || selected >= 0) return false;
        if (screen) return true;
        if (limited) throw new ArithmeticException("Plan capture budget exceeded");
        // An inaccessible explicit route cannot be substituted or retried as a timeout.
        throw new IllegalStateException("Selected route unavailable");
    }

    private static void candidates(RecipeIngredient ingredient, List<ItemStack> items) {
        if (items.size() >= MAX_OPTIONS) return;
        switch (ingredient) {
            case RecipeIngredient.Item item -> {
                ItemStack display = item.nbt() == null ? RecipeIngredientIcons.createItemFromKey(item.key()) : item.createStack();
                if (usable(display) && display.getType() != Material.BARRIER) items.add(display);
            }
            case RecipeIngredient.Tag tag -> items.addAll(
                    RecipeIngredientIcons.resolveTagIngredientOptionsPreview(tag, MAX_OPTIONS - items.size()));
            case RecipeIngredient.Choice choice -> {
                for (RecipeIngredient option : choice.options()) {
                    if (items.size() >= MAX_OPTIONS) break;
                    candidates(option, items);
                }
            }
        }
    }

    private boolean matches(Need need, ItemStack item) {
        RecipeIngredient ingredient = need.key.ingredient;
        return switch (need.key.role) {
            case TOOL -> plugin.getCuttingBoardRecipes().acceptsTool(need.board, item);
            case CONTAINER -> policy.allowed(item) && CookingPotBlockEntity.isSameContainer(need.display, item);
            case MATERIAL -> policy.accepts(item, ingredient)
                    && plugin.getCookingPotRecipes().matchesIngredient(item, ingredient);
        };
    }

    private List<Option> alternatives(Need need, List<ItemStack> items) {
        Map<Choice, Option> options = new LinkedHashMap<>();
        outer: for (ItemStack item : items) {
            if (exhausted()) { limited = true; break; }
            if (!matches(need, item)) continue;
            lookups++;
            for (JumpTarget target : FarmersDelightApi.get().findRecipesProducing(item)) {
                if (exhausted()) { limited = true; break outer; }
                lookups++;
                if (target.equals(goal.target())) continue;
                Batch batch = resolve(target);
                if (batch == null || batch.estimate) continue;
                for (ItemStack candidate : batch.outputs) {
                    if (!ItemUtils.isSameItem(candidate, item) || !matches(need, candidate)) continue;
                    String product = ItemUtils.resolveItemId(candidate);
                    if (!RecipeAccess.valid(product)) continue;
                    Choice key = new Choice(target, product);
                    options.putIfAbsent(key, new Option(key, batch, candidate));
                    if (options.size() >= MAX_OPTIONS || !screen && goal.expand() && goal.choices().isEmpty()) break outer;
                }
            }
        }
        return List.copyOf(options.values());
    }

    private Batch resolve(JumpTarget target) {
        if (!RecipeAccess.canView(player, target)) return null;
        Batch existing = batches.get(target);
        if (existing != null) return existing;
        List<Need> needs = new ArrayList<>();
        List<ItemStack> guaranteed = new ArrayList<>();
        boolean estimate = false;
        if (TYPE_COOKING_POT.equals(target.typeId())) {
            var recipe = plugin.getCookingPotRecipes().getRecipe(target.recipeId());
            if (recipe == null || recipe.ingredients().size() > settings.nodes()) return null;
            ItemStack result = recipe.result();
            if (!usable(result)) return null;
            guaranteed.add(result);
            for (RecipeIngredient item : recipe.ingredients()) {
                needs.add(new Need(new Key(Role.MATERIAL, item), 1, null, null));
                if ((screen || explore) && item instanceof RecipeIngredient.Item concrete) {
                    ItemStack stack = concrete.nbt() == null ? RecipeIngredientIcons.createItemFromKey(concrete.key())
                            : concrete.createStack();
                    if (!usable(stack) || stack.getType() == Material.BARRIER) continue;
                    var remainder = CookingPotCraftingHandler.getCraftingRemainder(stack, recipe);
                    if (usable(remainder)) guaranteed.add(remainder);
                }
            }
            if (recipe.needsContainer()) {
                ItemStack container = recipe.container();
                if (!usable(container)) return null;
                String custom = ItemUtils.getCustomItemId(container);
                Key key = custom == null ? Key.container(ItemUtils.resolveItemId(container), container)
                        : Key.container(custom, null);
                needs.add(new Need(key, result.getAmount(), container, null));
            }
        } else if (TYPE_CUTTING_BOARD.equals(target.typeId())) {
            var board = plugin.getCuttingBoardRecipes().getRecipe(target.recipeId());
            if (board == null || board.tools().isEmpty() || board.results().size() > settings.nodes()) return null;
            needs.add(new Need(new Key(Role.MATERIAL, board.input()), 1, null, null));
            needs.add(new Need(Key.tool(board.tools()), 1, null, board));
            for (var output : board.results()) {
                if (guaranteed(output.chance())) {
                    ItemStack result = output.item();
                    if (usable(result)) guaranteed.add(result);
                }
            }
        } else {
            ViewableRecipe view = plugin.getRecipeDiscoveryManager().planningRecipe(target);
            if (view == null) return null;
            estimate = !view.deterministicPlanning();
            if (estimate && !goal.target().equals(target)) return null;
            List<ItemStack> inputs = view.inputs();
            ItemStack result = view.result();
            if (!usable(result) || inputs == null || inputs.size() > settings.nodes()) return null;
            guaranteed.add(result.clone());
            for (ItemStack item : inputs) {
                if (!usable(item)) {
                    estimate = true;
                    continue;
                }
                // Legacy book icons often have extra role lore. Keep estimates identity-based.
                var exact = estimate
                        ? new RecipeIngredient.Item(net.momirealms.craftengine.core.util.Key.of(ItemUtils.resolveItemId(item)))
                        : RecipeIngredient.Item.fromStack(item);
                needs.add(new Need(new Key(Role.MATERIAL, exact), item.getAmount(), item.clone(), null));
            }
        }
        if (guaranteed.isEmpty() || needs.isEmpty()) return null;
        var batch = new Batch(target, needs, guaranteed, estimate);
        batches.put(target, batch);
        return batch;
    }

    private static boolean usable(ItemStack item) {
        return item != null && !item.isEmpty() && item.getAmount() > 0;
    }

    static boolean guaranteed(double chance) {
        return chance >= 1.0d && Double.isFinite(chance);
    }
}
