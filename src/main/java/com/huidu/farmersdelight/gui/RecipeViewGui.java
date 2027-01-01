package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.util.PerformanceProbe;
import com.huidu.farmersdelight.FarmersDelightPlugin;
import com.huidu.farmersdelight.gui.editor.RecipeEditorListener;
import com.huidu.farmersdelight.gui.editor.RecipeEditorView;
import com.huidu.farmersdelight.api.FarmersDelightApi;
import com.huidu.farmersdelight.api.recipe.JumpTarget;
import com.huidu.farmersdelight.api.recipe.SpecialRecipeInfo;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntity;
import com.huidu.farmersdelight.config.RecipeModules;
import com.huidu.farmersdelight.gui.recipebook.RecipeBookGui;
import com.huidu.farmersdelight.i18n.I18n;
import com.huidu.farmersdelight.recipe.CookingPotRecipe;
import com.huidu.farmersdelight.recipe.CuttingBoardRecipe;
import com.huidu.farmersdelight.recipe.RecipeDiscoveryManager;
import com.huidu.farmersdelight.recipe.RecipeIngredient;
import com.huidu.farmersdelight.recipe.SpecialRecipeRegistry;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class RecipeViewGui extends AbstractInventoryGui {

    private static final Map<UUID, RecipeViewGui> activeGuis = new ConcurrentHashMap<>();
    // The parsed config, built list display items and warn-once sets live in RecipeViewCache, so what is
    // cached and when it is dropped read as one thing.
    // Ingredient option caches live in RecipeIngredientIcons; tool preview options live in ToolPreviewRenderer.
    static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private static final class Background {
        private static final ItemStack ITEM = create();
        private static ItemStack create() {
            ItemStack item = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text(" "));
            item.setItemMeta(meta);
            return item;
        }
    }

    public enum GuiState {
        MAIN_MENU,
        COOKING_POT_LIST,
        CUTTING_BOARD_LIST,
        RECIPE_DETAIL,
        INGREDIENT_OPTIONS,
        SPECIAL_RECIPE_LIST,
        SPECIAL_RECIPE_DETAIL
    }

    final RecipeViewGuiConfig config;
    final RecipePreview preview;
    private RecipeViewGuiConfig.BaseConfig currentLayout;
    private GuiState state = GuiState.MAIN_MENU;
    final RecipePager pager = new RecipePager();
    private volatile String selectedRecipeId = null;
    private volatile String selectedSpecialRecipeId = null;
    private boolean cookingPotMode = true;
    private boolean craftableOnly = false;
    private GuiState recipeBackState = GuiState.COOKING_POT_LIST;
    volatile int currentToolIndex = 0;
    volatile int currentToolPreviewIndex = 0;
    // Auto-cycle drivers for the detail slots that rotate through candidates (cutting-board tool preview,
    // special-recipe catalyst items). The shared CyclicSlot keeps the per-tick advancing in one place.
    private final CyclicSlot toolCycle = new CyclicSlot(INGREDIENT_SWITCH_CALLBACKS);
    private final CyclicSlot catalystCycle = new CyclicSlot(INGREDIENT_SWITCH_CALLBACKS);
    private final SpecialRecipeRenderer specialRecipeRenderer;
    // session instead of on every click on an ingredient.
    final RecipeIngredientDisplay ingredientDisplay;
    final ToolPreviewRenderer toolPreviewRenderer;
    // Expanded catalyst options for the currently shown special recipe (tag references expand into
    // their member items); rebuilt each time the detail page is drawn.
    private volatile List<ItemStack> specialCatalystOptions = List.of();
    private List<ItemStack> expandedIngredientOptions = List.of();
    private RecipeIngredient expandedIngredient;
    private PotRepeat repeatButton;
    private int expandedIngredientPage;
    private DetailState ingredientOptionsOrigin;
    final RecipeDetailRenderer detailRenderer = new RecipeDetailRenderer(this);
    final RecipeListRenderer listRenderer = new RecipeListRenderer(this);
    final RecipeViewTitles titles = new RecipeViewTitles(this);
    // Ingredient/tool preview rotation: this many GUI tick callbacks, and each callback is
    // GuiTickManager.TICK_INTERVAL (4) game ticks, so the preview switches every 80 ticks (4s).
    static final int INGREDIENT_SWITCH_CALLBACKS = 20;
    
    private final boolean fromCookingPot;
    private final Location cookingPotLocation;
    private final CookingPotBlockEntity originPot;
    private CookingPotRecipe displayedPotRecipe;
    private boolean filling;
    private boolean backButtonCommandsEnabled = false;
    private Runnable onExit;
    private boolean editMode = false;
    private static final RecipeBookmarks POT_BOOKMARKS = new RecipeBookmarks(true);
    private static final RecipeBookmarks BOARD_BOOKMARKS = new RecipeBookmarks(false);
    private RecipeBookmarks.View bookmarkView = RecipeBookmarks.View.ALL;
    private RecipeModules listModules = RecipeModules.current();
    private boolean missingOne;
    private final RecipePage displayed = new RecipePage();
    private int renderedRecipeCount;
    private String query = "";
    private ItemStack heldIngredient;
    // Resolve only once (lazily, during the first open, when the viewer is at the pot = same Folia region) and memoize the result,
    // so the per-tick / redraw flow never repeats a cross-region block read.
    private boolean recipeGroupResolved;
    private String cachedRecipeGroupId;
    private boolean ignoreNextClose = false;
    private String renderedListTitle;
    private Component fillNotice;
    private CookingPotFiller.FillButtonState fillButtonState = CookingPotFiller.FillButtonState.READY;
    private CookingPotFiller cookingPotFiller;
    private RecipeCraftability craftability;
    // Detail-to-detail navigation history: clicking a linked recipe (an ingredient/result that is itself
    // another recipe's output) pushes the detail it left, so "back" returns to that recipe instead of always
    // dropping to the original list. Reset when a detail is opened fresh from a list; empty history returns to
    // recipeBackState. Touched only inside the click handler (single-threaded per viewer).
    private final Deque<DetailState> detailHistory = new ArrayDeque<>();

    // Chain node for the detail-to-detail back stack. Records whichever detail page was left so "back"
    // can restore it exactly: either a normal (pot/board) recipe detail, a special-recipe detail, or
    // the expanded ingredient view (stored in recipeBackState as its return-state marker).
    private record DetailState(
            boolean specialDetail,
            boolean cookingPotMode,
            String selectedRecipeId,
            String selectedSpecialRecipeId,
            GuiState recipeBackState) {
    }

    public RecipeViewGui(FarmersDelightPlugin plugin, Player player) {
        this(plugin, player, false, null);
    }

    public RecipeViewGui(FarmersDelightPlugin plugin, Player player, boolean fromCookingPot) {
        this(plugin, player, fromCookingPot, null);
    }

    public RecipeViewGui(FarmersDelightPlugin plugin, Player player, boolean fromCookingPot, Location cookingPotLocation) {
        super(plugin, player);
        this.preview = new RecipePreview(player, plugin.foodInformation());
        this.fromCookingPot = fromCookingPot;
        this.cookingPotLocation = cookingPotLocation == null ? null : cookingPotLocation.clone();
        this.originPot = fromCookingPot && cookingPotLocation != null
                && plugin.scheduler().isOwnedByCurrentRegion(cookingPotLocation)
                ? CookingPotBlockBehavior.getBlockEntity(cookingPotLocation) : null;
        this.config = getOrCreateConfig();
        this.specialRecipeRenderer = new SpecialRecipeRenderer(this, plugin);
        this.ingredientDisplay = new RecipeIngredientDisplay(this);
        this.toolPreviewRenderer = new ToolPreviewRenderer(this, plugin);
        
        if (fromCookingPot) {
            this.state = GuiState.COOKING_POT_LIST;
        }
        
        String initialTitle;
        if (fromCookingPot) {
            initialTitle = titles.menuTitle(
                    "recipe-list",
                    config.getRecipeList().getTitle(),
                    Map.of("page", "1", "total", "1")
            );
        } else {
            initialTitle = titles.menuTitle("main-menu", config.getMainMenu().getTitle(), Map.of());
        }
        this.inventory = Bukkit.createInventory(this, 54, coloredComponent(initialTitle));
    }

    @Override
    protected void onTick() {
        if (closed) {
            return;
        }
        if ((state == GuiState.COOKING_POT_LIST || state == GuiState.CUTTING_BOARD_LIST)
                && !listModules.equals(RecipeModules.current())
                && PerformanceProbe.holder(player.getOpenInventory().getTopInventory()) == this) {
            refreshContentsInPlace(player);
        } else if (state == GuiState.RECIPE_DETAIL) {
            if (!cookingPotMode) {
                tickToolSwitch();
            }
            tickIngredientSwitch();
        } else if (state == GuiState.SPECIAL_RECIPE_DETAIL) {
            tickCatalystSwitch();
        }
    }

    private RecipeViewGuiConfig getOrCreateConfig() {
        return RecipeViewCache.config(() -> loadConfig(plugin));
    }

    static RecipeViewGuiConfig loadConfig(FarmersDelightPlugin plugin) {
        var section = plugin != null ? plugin.getRecipeViewGuiSection() : null;
        return section != null ? RecipeViewGuiConfig.fromConfig(section) : createDefaultConfig();
    }

    /** Parses the config and resolves static items during startup warmup. */
    public static void warmUp(FarmersDelightPlugin plugin) {
        if (plugin == null) {
            return;
        }
        RecipeViewCache.config(() -> loadConfig(plugin)).warmItems();
    }

    public static void clearConfigCache() {
        RecipeViewCache.clearConfig();
        // Built display items cache resolved names/lore (from the language files), so clear them too; otherwise
        // stale item names would linger in the recipe GUI after /fd reload lang/gui.
        RecipeIngredientIcons.clearCaches();
        RecipeViewCache.clearDisplay();
        ToolPreviewRenderer.clearToolPreviewCache();
        RecipeDetailRenderer.clearProcessBarFrameCache();
    }

    public static void clearRecipeDisplayCache() {
        RecipeViewCache.clearDisplay();
        ToolPreviewRenderer.clearToolPreviewCache();
    }

    private static RecipeViewGuiConfig createDefaultConfig() {
        RecipeViewGuiConfig.MainMenuConfig mainMenu = RecipeViewGuiConfig.MainMenuConfig.fromConfig(null);
        RecipeViewGuiConfig.RecipeListConfig recipeList = RecipeViewGuiConfig.RecipeListConfig.fromConfig(null);
        RecipeViewGuiConfig.RecipeDetailConfig cookingPotDetail = RecipeViewGuiConfig.RecipeDetailConfig.createCookingPotDefault();
        RecipeViewGuiConfig.RecipeDetailConfig cuttingBoardDetail = RecipeViewGuiConfig.RecipeDetailConfig.createCuttingBoardDefault();
        return new RecipeViewGuiConfig(mainMenu, recipeList, cookingPotDetail,
                Map.<String, RecipeViewGuiConfig.RecipeDetailConfig>of(), cuttingBoardDetail,
                null, null, null, true, false, 4);
    }

    public void open(Player player) {
        doOpen(() -> refresh(player));
    }

    public static boolean openLinkedRecipe(Player player, JumpTarget target, Runnable onExit) {
        FarmersDelightPlugin plugin = FarmersDelightPlugin.getInstance();
        if (plugin == null || player == null || target == null) {
            return false;
        }
        RecipeViewGui gui = new RecipeViewGui(plugin, player);
        gui.onExit = onExit;
        if (RecipeDiscoveryManager.TYPE_COOKING_POT.equals(target.typeId())) {
            CookingPotRecipe recipe = plugin.getCookingPotRecipes().getRecipe(target.recipeId());
            if (recipe == null) {
                return false;
            }
            if (gui.isRecipeLocked(recipe, true, player)) {
                return true;
            }
            gui.cookingPotMode = true;
            gui.selectedRecipeId = target.recipeId();
            gui.recipeBackState = GuiState.COOKING_POT_LIST;
            gui.state = GuiState.RECIPE_DETAIL;
        } else if (RecipeDiscoveryManager.TYPE_CUTTING_BOARD.equals(target.typeId())) {
            CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipe(target.recipeId());
            if (recipe == null) {
                return false;
            }
            if (gui.isRecipeLocked(recipe, false, player)) {
                return true;
            }
            gui.cookingPotMode = false;
            gui.selectedRecipeId = target.recipeId();
            gui.recipeBackState = GuiState.CUTTING_BOARD_LIST;
            gui.state = GuiState.RECIPE_DETAIL;
        } else if (SpecialRecipeRegistry.TYPE_ID.equals(target.typeId())) {
            SpecialRecipeInfo info = plugin.getSpecialRecipeRegistry() == null
                    ? null : plugin.getSpecialRecipeRegistry().get(target.recipeId());
            if (info == null) {
                return false;
            }
            gui.selectedSpecialRecipeId = target.recipeId();
            if (gui.specialRecipeRenderer.isListOnlySpecial(info)) {
                int index = plugin.getSpecialRecipeRegistry().getAll().indexOf(info);
                int pageSize = Math.max(1, gui.config.getSpecialRecipeList().getRecipeSlots().size());
                gui.pager.set(index / pageSize);
                gui.state = GuiState.SPECIAL_RECIPE_LIST;
            } else {
                gui.state = GuiState.SPECIAL_RECIPE_DETAIL;
            }
        } else {
            return false;
        }
        gui.open(player);
        return true;
    }

    public void openBookmarks(Player player, boolean pot, boolean recent) {
        if (!RecipeModules.current().favorites()) return;
        bookmarkView = recent ? RecipeBookmarks.View.RECENT : RecipeBookmarks.View.FAVORITES;
        query = "";
        heldIngredient = null;
        openStationList(player, pot);
    }

    public void openSearch(Player player, boolean pot, String text, ItemStack ingredient) {
        if (!RecipeModules.current().search()) return;
        query = normalizeQuery(text);
        heldIngredient = ingredient == null ? null : ingredient.clone();
        openStationList(player, pot);
    }

    private void openStationList(Player player, boolean pot) {
        if (pot) openCookingPotRecipes(player);
        else openCuttingBoardRecipes(player);
    }

    public static String normalizeQuery(String value) {
        String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        return normalized.codePointCount(0, normalized.length()) > 64
                ? normalized.substring(0, normalized.offsetByCodePoints(0, 64)) : normalized;
    }

    public void openCookingPotRecipes(Player player) {
        backButtonCommandsEnabled = true;
        state = GuiState.COOKING_POT_LIST;
        cookingPotMode = true;
        recipeBackState = GuiState.COOKING_POT_LIST;
        pager.reset();
        open(player);
    }

    public void openCuttingBoardRecipes(Player player) {
        backButtonCommandsEnabled = true;
        state = GuiState.CUTTING_BOARD_LIST;
        cookingPotMode = false;
        recipeBackState = GuiState.CUTTING_BOARD_LIST;
        pager.reset();
        open(player);
    }

    public void openSpecialRecipes(Player player) {
        backButtonCommandsEnabled = true;
        state = GuiState.SPECIAL_RECIPE_LIST;
        pager.reset();
        open(player);
    }

    public void openCookingPotRecipesForEdit(Player player) {
        editMode = true;
        openCookingPotRecipes(player);
    }

    public void openCuttingBoardRecipesForEdit(Player player) {
        editMode = true;
        openCuttingBoardRecipes(player);
    }

    private void tickToolSwitch() {
        if (player == null || !player.isOnline()) {
            return;
        }
        CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipe(selectedRecipeId);
        if (recipe == null || recipe.getTools() == null || recipe.getTools().isEmpty()) {
            return;
        }

        List<CuttingBoardRecipe.ToolRequirement> tools = recipe.getTools();
        int safeToolIndex = currentToolIndex % tools.size();
        int previewCount = resolveToolPreviewOptionsSize(tools.get(safeToolIndex));
        if (previewCount <= 1 && tools.size() <= 1) {
            return;
        }
        // The generic cycle timer decides when to advance, keeping the tick cadence in one place.
        if (!toolCycle.tick()) {
            return;
        }

        if (previewCount > 1) {
            currentToolPreviewIndex++;
            if (currentToolPreviewIndex >= previewCount) {
                currentToolPreviewIndex = 0;
                if (tools.size() > 1) {
                    currentToolIndex = (currentToolIndex + 1) % tools.size();
                }
            }
        } else if (tools.size() > 1) {
            currentToolIndex = (currentToolIndex + 1) % tools.size();
            currentToolPreviewIndex = 0;
        }

        updateToolDisplay();
    }

    /** Cycles the special-recipe catalyst items on the detail page's catalyst_item slot(s). */
    private void tickCatalystSwitch() {
        if (player == null || !player.isOnline() || selectedSpecialRecipeId == null) {
            return;
        }
        SpecialRecipeInfo info = plugin.getSpecialRecipeRegistry() != null
                ? plugin.getSpecialRecipeRegistry().get(selectedSpecialRecipeId) : null;
        if (info == null) {
            return;
        }
        RecipeViewGuiConfig.SpecialRecipeDetailConfig detailConfig = specialRecipeRenderer.specialDetailFor(info);
        List<Integer> slots = detailConfig.getCatalystItemSlots();
        List<ItemStack> options = specialCatalystOptions;
        if (slots.isEmpty() || options.size() <= 1) {
            return;
        }
        if (!catalystCycle.tick()) {
            return;
        }
        int displayIndex = catalystCycle.current(options.size());
        for (int i = 0; i < slots.size(); i++) {
            int optionIndex = (displayIndex + i) % options.size();
            // Rebuild slot 0 with the full catalyst list so auto-cycle never wipes it (see createSpecialCycleDisplay).
            boolean showFullList = info.hasCatalystInfo() && i == 0;
            preview.rotate(inventory, slots.get(i),
                    specialRecipeRenderer.createSpecialCycleDisplay(options.get(optionIndex), optionIndex, options.size(),
                            showFullList, options, player));
        }
    }

    private void updateToolDisplay() {
        if (state != GuiState.RECIPE_DETAIL || cookingPotMode) return;
        
        RecipeViewGuiConfig.RecipeDetailConfig detailConfig = getActiveDetailConfig();
        if (detailConfig.getToolSlot() < 0) return;
        
        CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipe(selectedRecipeId);
        if (recipe == null || recipe.getTools() == null || recipe.getTools().isEmpty()) return;
        
        int safeIndex = currentToolIndex % recipe.getTools().size();
        CuttingBoardRecipe.ToolRequirement currentTool = recipe.getTools().get(safeIndex);
        
        if (player == null || !player.isOnline()) return;
        
        ItemStack toolItem = createToolDisplayItem(currentTool, recipe.getTools().size(), safeIndex, player);
        preview.rotate(inventory, detailConfig.getToolSlot(), toolItem);
    }

    private void tickIngredientSwitch() {
        ingredientDisplay.tickIngredientSwitch();
    }

    private void resetDetailAnimations() {
        ingredientDisplay.resetAnimations();
    }

    private void refresh(Player player) {
        refresh(player, true);
    }

    private void refresh(Player player, boolean resetDetailAnimations) {
        try (PerformanceProbe.Sample ignored = PerformanceProbe.begin(PerformanceProbe.Operation.GUI_REFRESH)) {
            preview.beginFrame();
            currentLayout = null;
            switch (state) {
                case MAIN_MENU -> drawMainMenu(player);
                case COOKING_POT_LIST -> drawCookingPotList(player);
                case CUTTING_BOARD_LIST -> drawCuttingBoardList(player);
                case RECIPE_DETAIL -> drawRecipeDetail(player, resetDetailAnimations);
                case INGREDIENT_OPTIONS -> drawIngredientOptions(player);
                case SPECIAL_RECIPE_LIST -> drawSpecialRecipeList(player);
                case SPECIAL_RECIPE_DETAIL -> drawSpecialRecipeDetail(player);
            }
            preview.render(inventory, currentLayout);
        }
    }

    private final RecipeActions actions = new RecipeActions();

    private void drawMainMenu(Player player) {
        RecipeViewGuiConfig.MainMenuConfig menuConfig = config.getMainMenu();
        inventory = Bukkit.createInventory(this, menuConfig.getSize(),
                coloredComponent(titles.menuTitle("main-menu", menuConfig.getTitle(), Map.of())));

        fillBackground(menuConfig);

        setGuiItem(menuConfig, "cooking_pot", menuConfig.getCookingPotSlot());
        setGuiItem(menuConfig, "cutting_board", menuConfig.getCuttingBoardSlot());
        // Addon recipe-book button: only shown when an addon has registered a recipe type.
        if (menuConfig.getRecipeBookSlot() >= 0
                && !FarmersDelightApi.get().recipeTypes().isEmpty()) {
            setGuiItem(menuConfig, "recipe_book", menuConfig.getRecipeBookSlot());
        }
        // Special recipe button: only shown when special recipes are registered.
        if (menuConfig.getSpecialRecipesSlot() >= 0
                && plugin.getSpecialRecipeRegistry() != null
                && !plugin.getSpecialRecipeRegistry().isEmpty()) {
            setGuiItem(menuConfig, "special_recipes", menuConfig.getSpecialRecipesSlot());
        }
        setGuiItem(menuConfig, "back", menuConfig.getBackSlot());
        actions.draw(plugin, player, inventory, slot -> "background".equals(menuConfig.getSlotType(slot)), null);
    }

    private boolean beginRecipeList(Player player) {
        listModules = RecipeModules.current();
        if (!listModules.search()) {
            query = "";
            heldIngredient = null;
        }
        if (!listModules.favorites()) bookmarkView = RecipeBookmarks.View.ALL;
        if (editMode) {
            displayed.clear();
            return true;
        }
        return displayed.begin(plugin, player, this, () -> {
            if (state == GuiState.COOKING_POT_LIST || state == GuiState.CUTTING_BOARD_LIST) {
                refreshContentsInPlace(player);
            }
        });
    }

    private void drawCookingPotList(Player player) {
        cookingPotMode = true;
        boolean ready = beginRecipeList(player);
        drawRecipeList(player, config.getRecipeList(), ready ? visiblePotRecipes(player) : List.of(), true, ready);
    }

    private void drawCuttingBoardList(Player player) {
        cookingPotMode = false;
        boolean ready = beginRecipeList(player);
        drawRecipeList(player, config.getRecipeList(), ready ? visibleBoardRecipes(player) : List.of(), false, ready);
    }

    private List<CookingPotRecipe> visiblePotRecipes(Player player) {
        var recipes = plugin.getCookingPotRecipes().getSortedRecipes(getActiveCookingPotRecipeGroup());
        if (craftableOnly || missingOne) {
            recipes = craftability().filterCraftableCookingPotRecipes(recipes, player, missingOne);
        }
        return listVisibleTo(player, recipes, true);
    }

    private List<CuttingBoardRecipe> visibleBoardRecipes(Player player) {
        var recipes = plugin.getCuttingBoardRecipes().getSortedRecipes();
        if (craftableOnly) recipes = craftability().filterCraftableCuttingBoardRecipes(recipes, player);
        return listVisibleTo(player, recipes, false);
    }

    /**
     * The list the viewer actually sees, in the order the slots are laid out in.
     */
    private <T> List<T> listVisibleTo(Player player, List<T> recipes, boolean isCookingPot) {
        if (!editMode) {
            recipes = applyDiscoveryFilter(recipes, isCookingPot, player);
        }
        if (bookmarkView != RecipeBookmarks.View.ALL && !editMode) {
            Map<String, T> visible = new HashMap<>();
            for (T recipe : recipes) {
                if (!isRecipeLocked(recipe, isCookingPot, player)) visible.put(recipeIdOf(recipe), recipe);
            }
            recipes = (isCookingPot ? POT_BOOKMARKS : BOARD_BOOKMARKS).read(player, bookmarkView).stream()
                    .map(visible::get).filter(Objects::nonNull).toList();
        }
        boolean searching = !query.isEmpty() || heldIngredient != null;
        if (!searching && !(missingOne && isCookingPot)) return recipes;
        RecipeSearch search = searching ? RecipeSearch.forViewer(plugin, player, query, heldIngredient, isCookingPot) : null;
        List<T> matched = new ArrayList<>(recipes.size());
        for (T recipe : recipes) {
            if ((editMode || !isRecipeLocked(recipe, isCookingPot, player))
                    && (search == null || search.matches(recipe))) {
                matched.add(recipe);
            }
        }
        return matched;
    }

    // Edit mode gives the filter slot to the recipe search: the craftable filter means nothing while picking a
    // recipe to edit, and reusing the slot keeps older gui.yml layouts working. The name/lore are server-side
    // text, so no pack locale has to carry edit-mode-only keys.
    private void drawEditorSearchButton(Player player, RecipeViewGuiConfig.RecipeListConfig listConfig) {
        int slot = listConfig.getFilterSlot();
        if (slot < 0) {
            return;
        }
        boolean active = !query.isEmpty();
        ItemStack item = new ItemStack(active ? Material.ENDER_EYE : Material.SPYGLASS);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(I18n.getComponent(active ? "gui.recipe.search_active" : "gui.recipe.search", player));
            List<Component> lore = new ArrayList<>();
            if (active) {
                lore.add(Component.text(I18n.get("gui.recipe.search_query", player) + ": " + query));
                lore.add(I18n.getComponent("gui.recipe.search_clear_hint", player));
            } else {
                lore.add(I18n.getComponent("gui.recipe.search_hint", player));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }
        inventory.setItem(slot, item);
    }

    private void promptSearch(Player player) {
        if (!listModules.search()) return;
        RecipeEditorListener.ensureRegistered(plugin);
        RecipeEditorListener.promptSearch(player, value -> {
            if (!player.isOnline() || !player.hasPermission("farmersdelight.command.recipe")
                    || (editMode && !player.hasPermission("farmersdelight.admin"))) return;
            String input = normalizeQuery(value);
            if (input.equals("cancel")) {
                // The chat line closed the list; reopen it unchanged so the player is not stranded.
                open(player);
                return;
            }
            heldIngredient = null;
            query = input;
            pager.reset();
            open(player);
        });
    }

    private void clearSearch(Player player) {
        query = "";
        heldIngredient = null;
        bookmarkView = RecipeBookmarks.View.ALL;
        pager.reset();
        refreshContentsInPlace(player);
    }

    private <T> void drawRecipeList(Player player, RecipeViewGuiConfig.RecipeListConfig listConfig,
                                    List<T> recipes, boolean isCookingPot, boolean ready) {
        List<Integer> recipeSlots = listConfig.getRecipeSlots();
        if (!editMode && ready && recipes.isEmpty() && (!query.isEmpty() || heldIngredient != null
                || bookmarkView != RecipeBookmarks.View.ALL || missingOne)) {
            player.sendMessage(I18n.getComponent("gui.recipe.no_matches", player));
        }
        renderedRecipeCount = recipes.size();
        int totalPages = beginListPage(listConfig, recipeSlots, renderedRecipeCount, "recipe-list");
        int startIndex = pager.start(recipeSlots.size());

        String locale = player == null ? "default" : player.locale().toString().toLowerCase(Locale.ROOT);
        String prefix = (isCookingPot ? "pot|" + getActiveCookingPotRecipeGroup() : "board")
                + '|' + config.getRecipeListMaxPreviewIngredients() + '|' + locale + '|';
        boolean showFavorites = !editMode && listModules.favorites();
        List<String> favorites = !showFavorites ? List.of() : (isCookingPot ? POT_BOOKMARKS : BOARD_BOOKMARKS)
                .read(player, RecipeBookmarks.View.FAVORITES);
        ItemStack lockedIcon = null;
        for (int i = 0; i < recipeSlots.size() && startIndex + i < recipes.size(); i++) {
            Object recipe = recipes.get(startIndex + i);
            int slot = recipeSlots.get(i);
            if (isRecipeLocked(recipe, isCookingPot, player)) {
                if (lockedIcon == null) lockedIcon = plugin.getRecipeDiscoveryManager().lockedPlaceholder(player);
                inventory.setItem(slot, lockedIcon.clone());
                continue;
            }
            String id = recipeIdOf(recipe);
            var hint = RecipeListRenderer.Hint.forViewer(editMode, favorites.contains(id), listModules);
            // Only the three stable hint variants are shared. Queries and player IDs never enter the key.
            ItemStack icon = RecipeViewCache.displayItem(prefix + hint + '|' + id,
                    () -> isCookingPot
                            ? listRenderer.createCookingPotRecipeDisplayItem((CookingPotRecipe) recipe, player, hint)
                            : listRenderer.createCuttingBoardRecipeDisplayItem((CuttingBoardRecipe) recipe, player, hint));
            displayed.bind(slot, id);
            inventory.setItem(slot, icon.clone());
        }

        drawListNavigation(listConfig, totalPages);
    }

    private <T> List<T> applyDiscoveryFilter(List<T> recipes, boolean isCookingPot, Player player) {
        RecipeDiscoveryManager discovery = plugin.getRecipeDiscoveryManager();
        if (discovery == null || !discovery.isEnabled() || !discovery.hidesLocked() || player == null) {
            return recipes;
        }
        List<T> shown = new ArrayList<>(recipes.size());
        for (T recipe : recipes) {
            if (!isRecipeLocked(recipe, isCookingPot, player)) {
                shown.add(recipe);
            }
        }
        return shown;
    }

    private static String recipeIdOf(Object recipe) {
        return recipe instanceof CookingPotRecipe pot ? pot.getId() : ((CuttingBoardRecipe) recipe).getId();
    }

    private boolean isRecipeLocked(Object recipe, boolean isCookingPot, Player player) {
        RecipeDiscoveryManager discovery = plugin.getRecipeDiscoveryManager();
        if (editMode || discovery == null || !discovery.isEnabled() || player == null) {
            return false;
        }
        String typeId = isCookingPot
                ? RecipeDiscoveryManager.TYPE_COOKING_POT
                : RecipeDiscoveryManager.TYPE_CUTTING_BOARD;
        String id = isCookingPot
                ? ((CookingPotRecipe) recipe).getId()
                : ((CuttingBoardRecipe) recipe).getId();
        return !discovery.isUnlocked(player.getUniqueId(), typeId, id);
    }

    // Shared pagination skeleton for the plain and special recipe lists: computes the page bounds,
    // creates the titled inventory (with {page}/{total} resolved) and fills the background. Returns
    // the total page count; the caller derives the start index from the current page.
    private int beginListPage(RecipeViewGuiConfig.BaseConfig listConfig, List<Integer> recipeSlots,
                              int totalItems, String guiPath) {
        int totalPages = pager.totalPages(totalItems, recipeSlots.size());
        pager.clamp(totalPages);

        Map<String, String> titlePlaceholders = new HashMap<>();
        titlePlaceholders.put("page", String.valueOf(pager.page() + 1));
        titlePlaceholders.put("total", String.valueOf(totalPages));
        renderedListTitle = titles.menuTitle(guiPath, listConfig.getTitle(), titlePlaceholders);
        inventory = Bukkit.createInventory(this, listConfig.getSize(), coloredComponent(renderedListTitle));

        fillBackground(listConfig);
        return totalPages;
    }

    // Draws the shared prev/next page affordances; only renders a button when its page exists.
    private void drawPageButtons(RecipeViewGuiConfig.BaseConfig listConfig, int prevSlot, int nextSlot, int totalPages) {
        if (pager.page() > 0) {
            setGuiItem(listConfig, "prev_page", prevSlot);
        }
        if (pager.page() < totalPages - 1) {
            setGuiItem(listConfig, "next_page", nextSlot);
        }
    }

    private void drawListNavigation(RecipeViewGuiConfig.RecipeListConfig listConfig, int totalPages) {
        drawPageButtons(listConfig, listConfig.getPrevPageSlot(), listConfig.getNextPageSlot(), totalPages);

        drawListBackOrCloseButton(listConfig);
        if (editMode) {
            if (listModules.search()) drawEditorSearchButton(player, listConfig);
        } else {
            setFilterToggleItem(listConfig, player);
            int slot = listConfig.getFilterSlot();
            ItemStack toggle = slot < 0 ? null : inventory.getItem(slot);
            if (toggle != null && !toggle.getType().isAir()) {
                List<Component> existing = toggle.lore();
                List<Component> lore = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
                if (listModules.search()) lore.add(I18n.getComponent("gui.recipe.player_search", player));
                if (cookingPotMode) lore.add(I18n.getComponent(missingOne
                        ? "gui.recipe.missing_one_active" : "gui.recipe.missing_one", player));
                if (bookmarkView != RecipeBookmarks.View.ALL) {
                    lore.add(I18n.getComponent(bookmarkView == RecipeBookmarks.View.RECENT
                            ? "gui.recipe.recent" : "gui.recipe.favorites", player));
                }
                if (!query.isEmpty() || heldIngredient != null) {
                    Component value = heldIngredient == null ? Component.text(query)
                            : ItemUtils.getTranslatableDisplayComponent(heldIngredient);
                    lore.add(I18n.getComponent("gui.recipe.search_query", player).appendSpace().append(value));
                }
                if (!query.isEmpty() || heldIngredient != null || bookmarkView != RecipeBookmarks.View.ALL) {
                    String clear = !listModules.search() ? "gui.recipe.clear_bookmarks"
                            : !listModules.favorites() ? "gui.recipe.clear_search" : "gui.recipe.clear_query";
                    lore.add(I18n.getComponent(clear, player));
                }
                toggle.lore(lore);
                inventory.setItem(slot, toggle);
            }
        }

        if (listConfig.getInfoSlot() >= 0) {
            GuiConfig.GuiItem infoItem = listConfig.getItem("info");
            if (infoItem != null) {
                Map<String, String> placeholders = new HashMap<>();
                placeholders.put("page", String.valueOf(pager.page() + 1));
                placeholders.put("total", String.valueOf(totalPages));
                inventory.setItem(listConfig.getInfoSlot(), infoItem.createDisplayItem(preview.bedrock, placeholders));
            }
        }
    }

    private void drawListBackOrCloseButton(RecipeViewGuiConfig.RecipeListConfig listConfig) {
        int backSlot = listConfig.getBackSlot();
        if (backSlot < 0) {
            return;
        }
        GuiConfig.GuiItem backItem = listConfig.getItem("back");
        boolean closesOnBack = backButtonCommandsEnabled && !fromCookingPot
                && (backItem == null || backItem.hasNoCommands());
        if (closesOnBack) {
            GuiConfig.GuiItem closeItem = listConfig.getItem("close");
            GuiConfig.GuiItem rendered = closeItem != null ? closeItem : backItem;
            if (rendered != null) {
                inventory.setItem(backSlot, rendered.createDisplayItem(preview.bedrock));
            }
            return;
        }
        if (backItem != null) {
            inventory.setItem(backSlot, backItem.createDisplayItem(preview.bedrock));
        }
    }

    private void drawRecipeDetail(Player player, boolean resetAnimations) {
        RecipeViewGuiConfig.RecipeDetailConfig detailConfig = getActiveDetailConfig();
        Map<String, String> titlePlaceholders = new HashMap<>();
        if (selectedRecipeId != null) {
            titlePlaceholders.put("recipe_id", selectedRecipeId);
        } else {
            titlePlaceholders.put("recipe_id", "");
        }
        String menuKey = "recipe-detail-cutting-board";
        if (cookingPotMode) {
            menuKey = "recipe-detail-cooking-pot";
        }
        String title = titles.menuTitle(menuKey, detailConfig.getTitle(), titlePlaceholders);
        inventory = Bukkit.createInventory(this, detailConfig.getSize(), coloredComponent(title));
        if (resetAnimations) {
            resetDetailAnimations();
            currentToolPreviewIndex = 0;
            currentToolIndex = 0;
            toolCycle.reset();
        }

        fillBackground(detailConfig);
        // Material expansion opens from the folded ingredient slot; deprecated material slots remain background.
        if (detailConfig.getMaterialsSlot() >= 0) {
            inventory.setItem(detailConfig.getMaterialsSlot(), createBackgroundItem(detailConfig));
        }

        if (cookingPotMode) {
            CookingPotRecipe recipe = plugin.getCookingPotRecipes().getRecipe(getActiveCookingPotRecipeGroup(), selectedRecipeId);
            displayedPotRecipe = recipe;
            if (recipe != null) {
                detailRenderer.drawCookingPotDetail(recipe, detailConfig, player);
            }
        } else {
            CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipe(selectedRecipeId);
            if (recipe != null) {
                detailRenderer.drawCuttingBoardDetail(recipe, detailConfig, player);
            }
        }

        setGuiItem(detailConfig, "back", detailConfig.getBackSlot());
        if (cookingPotMode) {
            drawCookingPotDetailActions(detailConfig, player);
        }
        if (!editMode) {
            boolean grouped = cookingPotMode && displayedPotRecipe != plugin.getCookingPotRecipes().getRecipe(selectedRecipeId);
            actions.draw(plugin, player, inventory, slot -> !grouped
                    && (!cookingPotMode || repeatButton == null || repeatButton.slot() != slot)
                    && "background".equals(detailConfig.getSlotType(slot)),
                    new JumpTarget(cookingPotMode ? RecipeDiscoveryManager.TYPE_COOKING_POT
                            : RecipeDiscoveryManager.TYPE_CUTTING_BOARD, selectedRecipeId));
        }
    }

    private void setFilterToggleItem(RecipeViewGuiConfig.RecipeListConfig listConfig, Player player) {
        int slot = listConfig.getFilterSlot();
        if (slot < 0) {
            return;
        }
        GuiConfig.GuiItem configured = listConfig.getItem(craftableOnly ? "filter-on" : "filter-off");
        if (configured != null) {
            inventory.setItem(slot, configured.createDisplayItem(preview.bedrock));
            return;
        }
        ItemStack item = new ItemStack(craftableOnly ? Material.LIME_DYE : Material.GRAY_DYE);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(craftableOnly
                ? tr("gui.recipe.filter_craftable_on", NamedTextColor.GREEN)
                : tr("gui.recipe.filter_craftable_off", NamedTextColor.GRAY));
        meta.lore(List.of(tr("gui.recipe.click_to_toggle", NamedTextColor.YELLOW)));
        item.setItemMeta(meta);
        inventory.setItem(slot, item);
    }

    private void drawCookingPotDetailActions(RecipeViewGuiConfig.RecipeDetailConfig detailConfig, Player player) {
        clearDetailActionSlot(detailConfig, detailConfig.getFilterSlot());
        int repeatSlot = PotRepeat.slot(detailConfig.getFirstSlotByType("repeat"), 6, detailConfig.getSlotType(6));
        if (repeatSlot >= 0 && "repeat".equals(detailConfig.getSlotType(repeatSlot))) {
            clearDetailActionSlot(detailConfig, repeatSlot);
        }
        repeatButton = fromCookingPot && !editMode && displayedPotRecipe != null
                ? cookingPotFiller().drawRepeat(player, inventory, repeatSlot, detailConfig.getItem("repeat")) : null;
        if (fromCookingPot) {
            setFillButton(detailConfig, player);
        } else {
            // The background pass already painted the layout's fill slot, so without this the button stays
            // visible when the view was opened by command and there is no pot to fill.
            clearDetailActionSlot(detailConfig, detailConfig.getFillSlot());
        }
    }

    private void setFillButton(RecipeViewGuiConfig.RecipeDetailConfig detailConfig, Player player) {
        int slot = detailConfig.getFillSlot();
        if (slot < 0) {
            return;
        }
        GuiConfig.GuiItem configured = detailConfig.getItem(fillButtonState.itemKey());
        if (configured == null) {
            configured = detailConfig.getItem("fill");
        }
        if (configured == null) {
            return;
        }
        ItemStack button = configured.createDisplayItem(preview.bedrock, fillButtonState.placeholders(player));
        if (button != null) {
            List<Component> lore = new ArrayList<>();
            if (fillNotice != null && fillButtonState != CookingPotFiller.FillButtonState.READY) {
                lore.add(fillNotice.decoration(TextDecoration.ITALIC, false));
            } else {
                List<Component> custom = button.lore();
                if (custom != null) custom.stream().filter(line -> !defaultFillHint(line)).forEach(lore::add);
            }
            for (String key : List.of("gui.recipe.fill_controls", "gui.recipe.fill_partial", "gui.recipe.fill_refund")) {
                lore.add(I18n.getComponent(key, player).decoration(TextDecoration.ITALIC, false));
            }
            button.lore(lore);
        }
        inventory.setItem(slot, button);
    }

    // Older gui.yml files share their Shift-click hint with addon workstations.
    private static boolean defaultFillHint(Component line) {
        if (line instanceof net.kyori.adventure.text.TranslatableComponent translated
                && (translated.key().equals("gui.recipe.fill_hint")
                || translated.key().equals("gui.recipe.fill_hint_shift"))) return true;
        return line.children().stream().anyMatch(RecipeViewGui::defaultFillHint);
    }

    private void clearDetailActionSlot(RecipeViewGuiConfig.RecipeDetailConfig detailConfig, int slot) {
        if (slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        inventory.setItem(slot, createBackgroundItem(detailConfig));
    }

    private void drawIngredientOptions(Player player) {
        RecipeViewGuiConfig.RecipeListConfig listConfig = config.getRecipeList();
        List<Integer> slots = listConfig.getRecipeSlots();
        int pageSize = Math.max(1, slots.size());
        int totalPages = pager.totalPages(expandedIngredientOptions.size(), pageSize);
        expandedIngredientPage = GuiPaging.clampPage(expandedIngredientPage, totalPages);
        Map<String, String> placeholders = Map.of(
                "page", String.valueOf(expandedIngredientPage + 1),
                "total", String.valueOf(totalPages));
        String title = titles.menuTitle("recipe-list", listConfig.getTitle(), placeholders);
        inventory = Bukkit.createInventory(this, listConfig.getSize(), coloredComponent(title));
        fillBackground(listConfig);
        if (listConfig.getFilterSlot() >= 0) {
            inventory.setItem(listConfig.getFilterSlot(), createBackgroundItem(listConfig));
        }

        var policy = IngredientPolicy.forPlayer(player);
        int start = expandedIngredientPage * pageSize;
        for (int i = 0; i < slots.size() && start + i < expandedIngredientOptions.size(); i++) {
            ItemStack original = expandedIngredientOptions.get(start + i);
            ItemStack display = createExpandedIngredientDisplay(original);
            if (!editMode) IngredientPreferenceMenu.decorate(player, expandedIngredient, original, display, policy);
            inventory.setItem(slots.get(i), display);
        }
        drawPageButtons(listConfig, listConfig.getPrevPageSlot(), listConfig.getNextPageSlot(), totalPages);
        setGuiItem(listConfig, "back", listConfig.getBackSlot());
    }

    private ItemStack createExpandedIngredientDisplay(ItemStack source) {
        ItemStack item = source.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        List<Component> originalLore = meta.lore();
        List<Component> lore = originalLore == null ? new ArrayList<>() : new ArrayList<>(originalLore);
        lore.add(Component.empty());
        lore.add(tr("gui.recipe.ingredient", NamedTextColor.GRAY));
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private List<ItemStack> collectExpandedIngredientOptions(RecipeIngredient ingredient) {
        if (ingredient == null) {
            return List.of();
        }
        Map<String, ItemStack> unique = new LinkedHashMap<>();
        for (ItemStack option : RecipeIngredientIcons.resolveIngredientOptions(ingredient)) {
            if (isDisplayableItem(option)) {
                unique.putIfAbsent(RecipeIngredientIcons.buildIngredientDisplayKey(option), option);
            }
        }
        return RecipeIngredientIcons.sortIngredientDisplayItems(unique.values());
    }

    private boolean openIngredientOptions(Player player, RecipeIngredient ingredient) {
        List<ItemStack> options = collectExpandedIngredientOptions(ingredient);
        if (options.isEmpty() || options.size() == 1 && (!IngredientPolicy.preferencesEnabled()
                || ingredient instanceof RecipeIngredient.Item)) {
            return false;
        }
        ingredientOptionsOrigin = new DetailState(false, cookingPotMode, selectedRecipeId, null, recipeBackState);
        expandedIngredientOptions = options;
        expandedIngredient = ingredient;
        expandedIngredientPage = 0;
        navigateToState(player, GuiState.INGREDIENT_OPTIONS, false);
        return true;
    }

    private RecipeIngredient ingredientAtDetailSlot(RecipeViewGuiConfig.RecipeDetailConfig detailConfig, int slot) {
        if (cookingPotMode) {
            int index = detailConfig.getIngredientSlots().indexOf(slot);
            if (index < 0) {
                return null;
            }
            CookingPotRecipe recipe = plugin.getCookingPotRecipes().getRecipe(
                    getActiveCookingPotRecipeGroup(), selectedRecipeId);
            return recipe != null && index < recipe.getIngredients().size()
                    ? recipe.getIngredients().get(index) : null;
        }
        if (slot != detailConfig.getInputSlot()) {
            return null;
        }
        CuttingBoardRecipe recipe = plugin.getCuttingBoardRecipes().getRecipe(selectedRecipeId);
        return recipe == null ? null : recipe.getInput();
    }

    // ---- Special recipe rendering ----

    private void drawSpecialRecipeList(Player player) {
        RecipeViewGuiConfig.SpecialRecipeListConfig listConfig = config.getSpecialRecipeList();
        List<SpecialRecipeInfo> recipes = plugin.getSpecialRecipeRegistry() != null
                ? plugin.getSpecialRecipeRegistry().getAll() : List.of();
        List<Integer> recipeSlots = listConfig.getRecipeSlots();
        int totalPages = beginListPage(listConfig, recipeSlots, recipes.size(), "special-recipe-list");
        int startIndex = pager.start(recipeSlots.size());

        for (int i = 0; i < recipeSlots.size(); i++) {
            int recipeIndex = startIndex + i;
            if (recipeIndex < recipes.size()) {
                SpecialRecipeInfo info = recipes.get(recipeIndex);
                ItemStack display = specialRecipeRenderer.createSpecialRecipeListDisplayItem(info, player);
                inventory.setItem(recipeSlots.get(i), display);
            }
        }

        drawPageButtons(listConfig, listConfig.getPrevPageSlot(), listConfig.getNextPageSlot(), totalPages);
        setGuiItem(listConfig, "back", listConfig.getBackSlot());
    }

    private void drawSpecialRecipeDetail(Player player) {
        if (selectedSpecialRecipeId == null) return;
        SpecialRecipeInfo info = plugin.getSpecialRecipeRegistry() != null
                ? plugin.getSpecialRecipeRegistry().get(selectedSpecialRecipeId) : null;
        if (info == null) return;

        // Start the catalyst auto-cycle from its first item each time this detail page is (re)drawn.
        catalystCycle.reset();

        RecipeViewGuiConfig.SpecialRecipeDetailConfig detailConfig = specialRecipeRenderer.specialDetailFor(info);
        String title = titles.specialDetailTitle(detailConfig.guiKey(), detailConfig.getTitle(),
                Map.of("recipe_id", info.id()), info);
        inventory = Bukkit.createInventory(this, detailConfig.getSize(), coloredComponent(title));

        fillBackground(detailConfig);

        // Description — combined into single slot with all lines as lore
        List<Integer> descSlots = detailConfig.getDescriptionSlots();
        if (!descSlots.isEmpty() && !info.descriptionKeys().isEmpty()) {
            inventory.setItem(descSlots.get(0), specialRecipeRenderer.createCombinedDescriptionItem(info.descriptionKeys(), player));
        }

        // Input slots
        List<Integer> inputSlots = detailConfig.getInputSlots();
        List<SpecialRecipeInfo.SlotEntry> inputs = info.inputSlots();
        for (int i = 0; i < inputSlots.size(); i++) {
            if (i < inputs.size()) {
                inventory.setItem(inputSlots.get(i), specialRecipeRenderer.createSlotEntryItem(inputs.get(i), player, NamedTextColor.AQUA));
            } else {
                inventory.setItem(inputSlots.get(i), createBackgroundItem(detailConfig));
            }
        }

        // Output slots
        List<Integer> outputSlots = detailConfig.getOutputSlots();
        List<SpecialRecipeInfo.SlotEntry> outputs = info.outputSlots();
        for (int i = 0; i < outputSlots.size(); i++) {
            if (i < outputs.size()) {
                inventory.setItem(outputSlots.get(i), specialRecipeRenderer.createSlotEntryItem(outputs.get(i), player, NamedTextColor.GREEN));
            } else {
                inventory.setItem(outputSlots.get(i), createBackgroundItem(detailConfig));
            }
        }

        // Condition slots (D sunlight / E water / F catalyst_info). The icon itself can either be drawn by
        // the title (title-layout craftengine <image>, "title draws the look") with the slot carrying only
        // the hover text, or by the slot item itself (items.sunlight / items.water / items.catalyst_info in
        // gui.yml, falling back to torch / water bucket / paper). When the recipe lacks the condition, the
        // slot clears to plain background so the fillBackground copy and its tooltip do not linger.
        specialRecipeRenderer.setConditionSlot(detailConfig, "sunlight", detailConfig.getSunlightSlot(), info.hasSunlight(),
                specialRecipeRenderer.hasTitleConditionImage(detailConfig.guiKey(), "sunlight"),
                "minecraft:torch", "gui.condition.sunlight", "gui.condition.sunlight_lore", NamedTextColor.YELLOW);
        specialRecipeRenderer.setConditionSlot(detailConfig, "water", detailConfig.getWaterSlot(), info.hasWater(),
                specialRecipeRenderer.hasTitleConditionImage(detailConfig.guiKey(), "water"),
                "minecraft:water_bucket", "gui.condition.water", "gui.condition.water_lore", NamedTextColor.BLUE);
        // Resolve the catalyst blocks once; they feed the switching catalyst item slots (G) and their lore.
        List<ItemStack> catalystOptions = specialRecipeRenderer.expandSpecialEntries(info.catalystSlots());

        specialRecipeRenderer.setConditionSlot(detailConfig, "catalyst_info", detailConfig.getCatalystInfoSlot(), info.hasCatalystInfo(),
                specialRecipeRenderer.hasTitleConditionImage(detailConfig.guiKey(), "catalyst_info"),
                "minecraft:paper", "gui.condition.catalyst_info", "gui.condition.catalyst_info_lore", NamedTextColor.GOLD);

        // Catalyst item slots (G) — the auto-cycle timer rotates through the resolved items. The full
        // Catalyst list rides on slot 0's lore and is copied to every candidate so auto-cycle switching keeps it.
        List<Integer> catalystItemSlots = detailConfig.getCatalystItemSlots();
        this.specialCatalystOptions = catalystOptions;
        for (int i = 0; i < catalystItemSlots.size(); i++) {
            if (!catalystOptions.isEmpty()) {
                int optionIndex = (catalystCycle.current(catalystOptions.size()) + i) % catalystOptions.size();
                inventory.setItem(catalystItemSlots.get(i),
                        specialRecipeRenderer.createSpecialCycleDisplay(catalystOptions.get(optionIndex), optionIndex, catalystOptions.size(),
                                info.hasCatalystInfo() && i == 0, catalystOptions, player));
            } else {
                inventory.setItem(catalystItemSlots.get(i), createBackgroundItem(detailConfig));
            }
        }

        setGuiItem(detailConfig, "back", detailConfig.getBackSlot());
    }

    private void handleSpecialRecipeListClick(Player player, int slot) {
        RecipeViewGuiConfig.SpecialRecipeListConfig listConfig = config.getSpecialRecipeList();
        List<SpecialRecipeInfo> recipes = plugin.getSpecialRecipeRegistry() != null
                ? plugin.getSpecialRecipeRegistry().getAll() : List.of();
        List<Integer> recipeSlots = listConfig.getRecipeSlots();
        int itemsPerPage = recipeSlots.size();
        int totalPages = pager.totalPages(recipes.size(), itemsPerPage);

        if (handlePageClick(player, slot, listConfig.getPrevPageSlot(), listConfig.getNextPageSlot(), totalPages)) {
            return;
        }
        if (slot == listConfig.getBackSlot()) {
            if (runBackButtonCommands(player, listConfig.getItem("back"))) {
                return;
            }
            if (!detailHistory.isEmpty()) {
                restoreDetailState(player, detailHistory.pop());
                return;
            }
            if (returnToLinkedSource()) {
                return;
            }
            navigateToState(player, GuiState.MAIN_MENU, false);
        } else if (recipeSlots.contains(slot)) {
            int slotIndex = recipeSlots.indexOf(slot);
            int recipeIndex = pager.start(itemsPerPage) + slotIndex;
            if (recipeIndex < recipes.size()) {
                SpecialRecipeInfo info = recipes.get(recipeIndex);
                if (specialRecipeRenderer.isListOnlySpecial(info)) {
                    return;
                }
                selectedSpecialRecipeId = info.id();
                navigateToState(player, GuiState.SPECIAL_RECIPE_DETAIL, false);
            }
        }
    }

    private void handleIngredientOptionsClick(Player player, int slot, InventoryClickEvent event) {
        RecipeViewGuiConfig.RecipeListConfig listConfig = config.getRecipeList();
        int pageSize = Math.max(1, listConfig.getRecipeSlots().size());
        int totalPages = Math.max(1, (expandedIngredientOptions.size() + pageSize - 1) / pageSize);
        if (slot == listConfig.getPrevPageSlot() && expandedIngredientPage > 0) {
            expandedIngredientPage--;
            refreshAndReopen(player);
            return;
        }
        if (slot == listConfig.getNextPageSlot() && expandedIngredientPage < totalPages - 1) {
            expandedIngredientPage++;
            refreshAndReopen(player);
            return;
        }
        if (slot == listConfig.getBackSlot()) {
            DetailState origin = ingredientOptionsOrigin;
            ingredientOptionsOrigin = null;
            if (origin != null) {
                cookingPotMode = origin.cookingPotMode();
                selectedRecipeId = origin.selectedRecipeId();
                recipeBackState = origin.recipeBackState();
                navigateToState(player, GuiState.RECIPE_DETAIL, false);
            } else {
                navigateToState(player, recipeBackState, true);
            }
            return;
        }
        int slotIndex = listConfig.getRecipeSlots().indexOf(slot);
        if (slotIndex < 0) {
            return;
        }
        int index = expandedIngredientPage * pageSize + slotIndex;
        if (index < 0 || index >= expandedIngredientOptions.size()) {
            return;
        }
        if (event == null || event.getView().getTopInventory() != inventory || player != this.player) return;
        if (!editMode && IngredientPreferenceMenu.choose(player, expandedIngredient,
                expandedIngredientOptions.get(index), event.getClick())) {
            refreshContentsInPlace(player);
            return;
        }
        ItemStack clickedItem = preview.source(inventory, slot);
        if (clickedItem == null || clickedItem.getType().isAir()) {
            return;
        }
        if (navigateToLinkedRecipe(player, clickedItem, false)) {
            return;
        }
        String specialId = craftability().findSpecialRecipe(clickedItem);
        if (specialId != null) {
            if (navigateToSpecialRecipeList(player, specialId)) {
                return;
            }
            DetailState origin = ingredientOptionsOrigin;
            if (origin != null) {
                detailHistory.push(origin);
            }
            selectedSpecialRecipeId = specialId;
            navigateToState(player, GuiState.SPECIAL_RECIPE_DETAIL, false);
            return;
        }
        navigateToAddonRecipe(player, clickedItem);
    }

    private void handleSpecialRecipeDetailClick(Player player, int slot) {
        SpecialRecipeInfo info = plugin.getSpecialRecipeRegistry() != null
                ? plugin.getSpecialRecipeRegistry().get(selectedSpecialRecipeId) : null;
        RecipeViewGuiConfig.SpecialRecipeDetailConfig detailConfig = specialRecipeRenderer.specialDetailFor(info);
        if (slot == detailConfig.getBackSlot()) {
            if (runBackButtonCommands(player, detailConfig.getItem("back"))) {
                return;
            }
            if (!detailHistory.isEmpty()) {
                restoreDetailState(player, detailHistory.pop());
                return;
            }
            if (returnToLinkedSource()) {
                return;
            }
            navigateToState(player, GuiState.SPECIAL_RECIPE_LIST, true);
            return;
        }

        // Linked-recipe jump: clicking a shown item opens the pot/board recipe that produces it, if any.
        ItemStack clickedItem = preview.source(inventory, slot);
        if (clickedItem == null || clickedItem.getType().isAir()) {
            return;
        }
        if (navigateToLinkedRecipe(player, clickedItem, true)) {
            return;
        }
        String specialId = craftability().findSpecialRecipe(clickedItem);
        if (specialId != null && !specialId.equals(selectedSpecialRecipeId)) {
            if (navigateToSpecialRecipeList(player, specialId)) {
                return;
            }
            detailHistory.push(new DetailState(true, cookingPotMode, selectedRecipeId, selectedSpecialRecipeId,
                    GuiState.SPECIAL_RECIPE_LIST));
            selectedSpecialRecipeId = specialId;
            navigateToState(player, GuiState.SPECIAL_RECIPE_DETAIL, false);
            return;
        }
        navigateToAddonRecipe(player, clickedItem);
    }

    // Linked jump fallback when no FD pot/board recipe produces the clicked item: hand off to the addon
    // RecipeBook at the workstation recipe that does (keg, BBQ station, ...). The workstation view is a
    // separate GUI, so fully backing out of it re-opens this FD recipe view EXACTLY at the page it left
    // (not dropped onto the main menu), preserving the special/pot/board detail the user jumped from.
    private void navigateToAddonRecipe(Player player, ItemStack clickedItem) {
        if (recipeNavigationBlocked()) {
            return;
        }
        RecipeCraftability.LinkedAddonRecipe addon = craftability().findLinkedAddonRecipe(clickedItem);
        if (addon == null) {
            return;
        }
        RecipeViewGui source = this;
        plugin.scheduler().runLaterForEntity(player, () -> {
            if (player.isOnline()) {
                RecipeBookGui.openRecipe(player, addon.type(),
                        addon.recipeId(), () -> source.open(player));
            }
        }, 1L);
    }

    int cookTimeSeconds(CookingPotRecipe recipe) {        if (recipe == null || recipe.getCookTime() <= 0) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(recipe.getCookTime() / 20.0D));
    }

    ItemStack createToolDisplayItem(CuttingBoardRecipe.ToolRequirement tool, int totalTools,
                                    int currentIndex, Player player) {
        return toolPreviewRenderer.createToolDisplayItem(tool, totalTools, currentIndex, player);
    }

    private int resolveToolPreviewOptionsSize(CuttingBoardRecipe.ToolRequirement tool) {
        return toolPreviewRenderer.resolveToolPreviewOptionsSize(tool);
    }

    private List<ItemStack> resolveToolPreviewOptions(CuttingBoardRecipe.ToolRequirement tool) {
        return toolPreviewRenderer.resolveToolPreviewOptions(tool);
    }

    boolean isDisplayableItem(ItemStack item) {
        return item != null && item.getType() != Material.BARRIER && !item.getType().isAir();
    }

    private void setGuiItem(RecipeViewGuiConfig.BaseConfig guiConfig, String itemKey, int slot) {
        if (slot < 0) return;
        GuiConfig.GuiItem item = guiConfig.getItem(itemKey);
        if (item != null) {
            inventory.setItem(slot, item.createDisplayItem(preview.bedrock));
        }
    }

    private void fillBackground(RecipeViewGuiConfig.BaseConfig guiConfig) {
        currentLayout = guiConfig;
        if (!config.isBackgroundItemsEnabled()) {
            return;
        }
        for (int i = 0; i < guiConfig.getSize(); i++) {
            if (inventory.getItem(i) == null) {
                String slotType = guiConfig.getSlotType(i);
                GuiConfig.GuiItem slotItem = slotType == null ? null : guiConfig.getItem(slotType);
                if (slotItem != null) {
                    inventory.setItem(i, slotItem.createDisplayItem(preview.bedrock));
                } else if (slotType != null) {
                    inventory.setItem(i, createBackgroundItem(guiConfig));
                }
            }
        }
    }

    ItemStack createBackgroundItem(RecipeViewGuiConfig.BaseConfig guiConfig) {
        GuiConfig.GuiItem background = guiConfig == null ? null : guiConfig.getItem("background");
        return background == null ? Background.ITEM.clone() : background.createDisplayItem(preview.bedrock);
    }

    ItemStack createIngredientDisplay(RecipeIngredient ingredient, Player player, int slot) {
        return ingredientDisplay.createIngredientDisplay(ingredient, player, slot);
    }

    Component itemNameComponent(ItemStack item, Player player) {
        return ItemUtils.getDisplayComponent(item, player)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    String i18nOrDefault(Player player) {
        String value = I18n.get("gui.recipe.seconds_suffix", player);
        if ("gui.recipe.seconds_suffix".equals(value)) {
            return "s";
        }
        return value;
    }

    Component tr(String key, NamedTextColor color) {
        return Component.translatable(key)
                .color(color)
                .decoration(TextDecoration.ITALIC, false);
    }

    Component tr(String key, Object... args) {
        Component[] components = new Component[args.length];
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            components[i] = a instanceof Component c ? c : Component.text(String.valueOf(a));
        }
        return Component.translatable(key, components)
                .color(NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);
    }

    Component colored(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        // \u652F\u6301 MiniMessage \u6807\u7B7E\u4EE5\u53CA\u65E7\u7248 &/\u00A7 \u989C\u8272\u4EE3\u7801\uFF1B\u5F3A\u5236\u5173\u95ED\u659C\u4F53\uFF08\u7269\u54C1 lore/\u540D\u79F0\u9ED8\u8BA4\u4F1A\u4EE5\u659C\u4F53
        // \u6E32\u67D3\uFF09\uFF0C\u8FD9\u6837\u5F00\u5934\u7684\u989C\u8272\u7247\u6BB5\u4EE5\u53CA\u6BCF\u4E2A\u8FFD\u52A0\u7684\u5B50\u8282\u70B9\u90FD\u662F\u76F4\u7ACB\u7684\uFF0C\u9664\u975E\u6587\u672C\u660E\u786E\u8981\u6C42\u4F7F\u7528\u659C\u4F53\u3002
        return Text.deserialize(text).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private Component coloredComponent(String text) {
        String resolved = "";
        if (text != null) {
            resolved = text;
        }
        if (resolved.contains("<") && resolved.contains(">")) {
            if (preview.fallback()) return preview.title(MINI_MESSAGE.deserialize(RecipePreview.plainTitle(resolved)));
            return MINI_MESSAGE.deserialize(resolved);
        }
        String normalized = resolved.replaceAll("&(?=[0-9a-fk-orA-FK-OR])", "\u00A7");
        return LEGACY.deserialize(normalized);
    }

    void onClick(InventoryClickEvent event) {
        if (PerformanceProbe.holder(event.getView().getTopInventory()) != this) return;
        boolean cancelled = event.isCancelled();
        event.setCancelled(true);

        if (closed || filling || event.getView().getTopInventory() != inventory
                || !(event.getWhoClicked() instanceof Player player) || player != this.player
                || activeGuis.get(playerId) != this) return;

        int slot = event.getRawSlot();
        if (slot < 0 || slot >= inventory.getSize()) return;

        if (!cancelled && !editMode && (state == GuiState.MAIN_MENU || state == GuiState.RECIPE_DETAIL)
                && event.getClick() == org.bukkit.event.inventory.ClickType.LEFT
                && actions.click(plugin, player, inventory, slot)) return;

        boolean list = state == GuiState.COOKING_POT_LIST || state == GuiState.CUTTING_BOARD_LIST;
        if (list && !listModules.equals(RecipeModules.current())) {
            refreshContentsInPlace(player);
            return;
        }
        if (!editMode && list && slot == config.getRecipeList().getFilterSlot() && event.isRightClick()) {
            if (!event.isShiftClick()) promptSearch(player);
            else if (!query.isEmpty() || heldIngredient != null || bookmarkView != RecipeBookmarks.View.ALL) {
                clearSearch(player);
            }
            return;
        }

        if (!editMode && state == GuiState.COOKING_POT_LIST && event.isLeftClick() && event.isShiftClick()
                && slot == config.getRecipeList().getFilterSlot()) {
            missingOne = !missingOne;
            craftableOnly = false;
            pager.reset();
            refreshContentsInPlace(player);
            return;
        }
        switch (state) {
            case MAIN_MENU -> handleMainMenuClick(player, slot);
            case COOKING_POT_LIST -> handleRecipeListClick(player, slot, true, event.isRightClick());
            case CUTTING_BOARD_LIST -> handleRecipeListClick(player, slot, false, event.isRightClick());
            case RECIPE_DETAIL -> handleRecipeDetailClick(player, slot, cancelled ? null : event);
            case INGREDIENT_OPTIONS -> handleIngredientOptionsClick(player, slot, cancelled ? null : event);
            case SPECIAL_RECIPE_LIST -> handleSpecialRecipeListClick(player, slot);
            case SPECIAL_RECIPE_DETAIL -> handleSpecialRecipeDetailClick(player, slot);
        }
    }

    private void handleMainMenuClick(Player player, int slot) {
        RecipeViewGuiConfig.MainMenuConfig menuConfig = config.getMainMenu();

        if (slot == menuConfig.getCookingPotSlot()) {
            backButtonCommandsEnabled = false;
            navigateToState(player, GuiState.COOKING_POT_LIST, false);
        } else if (slot == menuConfig.getCuttingBoardSlot()) {
            backButtonCommandsEnabled = false;
            navigateToState(player, GuiState.CUTTING_BOARD_LIST, false);
        } else if (slot == menuConfig.getRecipeBookSlot()
                && !FarmersDelightApi.get().recipeTypes().isEmpty()) {
            // Hand off to the generic addon recipe book (deferred a tick, like the editor handoff).
            plugin.scheduler().runLaterForEntity(player, () -> {
                if (player.isOnline()) {
                    // Backing out of the addon book returns to this recipe menu (where the player came from)
                    // instead of closing, which would strand them.
                    RecipeBookGui.openMenu(player, null,
                            () -> new RecipeViewGui(plugin, player).open(player));
                }
            }, 1L);
        } else if (slot == menuConfig.getSpecialRecipesSlot()) {
            navigateToState(player, GuiState.SPECIAL_RECIPE_LIST, false);
        } else if (slot == menuConfig.getBackSlot()) {
            if (runBackButtonCommands(player, menuConfig.getItem("back"))) {
                return;
            }
            closeGui(player);
        }
    }

    static int drawnRecipeIndex(RecipePager pager, List<Integer> slots, int slot, int renderedCount) {
        int offset = slots.indexOf(slot);
        if (offset < 0) return -1;
        int index = pager.start(slots.size()) + offset;
        return index < renderedCount ? index : -1;
    }

    private void handleRecipeListClick(Player player, int slot, boolean isCookingPot, boolean favorite) {
        var listConfig = config.getRecipeList();
        List<Integer> recipeSlots = listConfig.getRecipeSlots();
        // Navigate the page that was drawn. The redraw clamps the page against the current results.
        int totalPages = pager.totalPages(renderedRecipeCount, recipeSlots.size());

        if (handlePageClick(player, slot, listConfig.getPrevPageSlot(), listConfig.getNextPageSlot(), totalPages)) {
            return;
        }
        if (editMode && slot == listConfig.getFilterSlot()) {
            if (!listModules.search()) return;
            // The filter slot is the recipe search while editing: left click types a query, sneak-click clears it.
            if (player.isSneaking()) {
                clearSearch(player);
            } else {
                promptSearch(player);
            }
            return;
        }
        if (!editMode && slot == listConfig.getFilterSlot()) {
            missingOne = false;
            craftableOnly = !craftableOnly;
            pager.reset();
            refreshContentsInPlace(player);
        } else if (slot == listConfig.getBackSlot()) {
            if (runBackButtonCommands(player, listConfig.getItem("back"))) {
                return;
            }
            if (fromCookingPot && isCookingPot) {
                returnToCookingPot(player);
            } else if (backButtonCommandsEnabled && !fromCookingPot) {
                // A command-opened top-level list has no menu above it, so back closes instead of dropping the
                // player into a MAIN_MENU they never opened (which would strand them with only a close button).
                closeGui(player);
            } else {
                navigateToState(player, GuiState.MAIN_MENU, false);
            }
        } else {
            int recipeIndex = drawnRecipeIndex(pager, recipeSlots, slot, renderedRecipeCount);
            if (recipeIndex < 0) return;
            // Only a populated recipe slot needs a fresh search and inventory/discovery checks.
            List<?> recipes = isCookingPot ? visiblePotRecipes(player) : visibleBoardRecipes(player);
            if (recipeIndex >= recipes.size() || !displayed.matches(slot, recipeIdOf(recipes.get(recipeIndex)))) {
                refreshContentsInPlace(player);
                return;
            }
            Object clickedRecipe = recipes.get(recipeIndex);
            if (isRecipeLocked(clickedRecipe, isCookingPot, player)) {
                return;
            }
            String recipeId = recipeIdOf(clickedRecipe);
            if (editMode) {
                openEditorForRecipe(player, recipeId, isCookingPot);
                return;
            }
            RecipeBookmarks bookmarks = isCookingPot ? POT_BOOKMARKS : BOARD_BOOKMARKS;
            if (listModules.favorites() && favorite) {
                if (!bookmarks.toggle(player, recipeId)) {
                    player.sendMessage(I18n.getComponent(isCookingPot
                            ? "gui.recipe.favorite_full" : "gui.recipe.favorite_full_board", player));
                }
                refreshContentsInPlace(player);
                return;
            }
            if (listModules.favorites()) bookmarks.remember(player, recipeId);
            selectedRecipeId = recipeId;
            cookingPotMode = isCookingPot;
            fillButtonState = CookingPotFiller.FillButtonState.READY;
            recipeBackState = isCookingPot ? GuiState.COOKING_POT_LIST : GuiState.CUTTING_BOARD_LIST;
            // Fresh detail opened from a list: this is a new navigation root, so drop any prior jump chain.
            detailHistory.clear();
            navigateToState(player, GuiState.RECIPE_DETAIL, false);
        }
    }

    private CookingPotFiller cookingPotFiller() {
        if (cookingPotFiller == null) {
            cookingPotFiller = new CookingPotFiller(plugin, cookingPotLocation, getActiveCookingPotRecipeGroup(), originPot);
        }
        return cookingPotFiller;
    }

    private RecipeCraftability craftability() {
        if (craftability == null) {
            craftability = new RecipeCraftability(plugin, cookingPotLocation, getActiveCookingPotRecipeGroup());
        }
        return craftability;
    }

    private boolean isCurrentDetail(Player viewer, Inventory top, CookingPotRecipe recipe) {
        return !closed && viewer == player && activeGuis.get(playerId) == this && state == GuiState.RECIPE_DETAIL
                && cookingPotMode && fromCookingPot && !editMode && displayedPotRecipe == recipe && recipe != null
                && recipe.getId().equals(selectedRecipeId) && inventory == top
                && viewer.getOpenInventory().getTopInventory() == top;
    }

    private void handleRecipeDetailClick(Player player, int slot, InventoryClickEvent event) {
        RecipeViewGuiConfig.RecipeDetailConfig detailConfig = getActiveDetailConfig();
        
        if (slot == detailConfig.getBackSlot()) {
            if (runBackButtonCommands(player, detailConfig.getItem("back"))) {
                return;
            }
            if (!detailHistory.isEmpty()) {
                // Came here via a linked-recipe jump: return to the recipe it was opened from.
                restoreDetailState(player, detailHistory.pop());
                return;
            }
            if (returnToLinkedSource()) {
                return;
            }
            navigateToState(player, recipeBackState, true);
            return;
        }

        boolean repeat = repeatButton != null && slot == repeatButton.slot();
        if (fromCookingPot && cookingPotMode && (slot == detailConfig.getFillSlot() || repeat)) {
            if (event == null || (event.getCursor() != null && !event.getCursor().isEmpty())) return;
            var mode = repeat ? PotRepeat.mode(event.getClick()) : PotFillPlan.Mode.fromClick(event.getClick());
            Inventory top = event.getView().getTopInventory();
            CookingPotRecipe recipe = displayedPotRecipe;
            if (mode == null || !isCurrentDetail(player, top, recipe)) return;
            filling = true;
            boolean returning = false;
            try {
                var result = repeat
                        ? cookingPotFiller().repeat(player, repeatButton, mode, () -> isCurrentDetail(player, top, recipe))
                        : cookingPotFiller().fillFromInventory(player, mode, recipe, () -> isCurrentDetail(player, top, recipe));
                if (!isCurrentDetail(player, top, recipe)) return;
                if (result.returnToPot()) {
                    returnToCookingPot(player);
                    returning = true;
                } else {
                    fillButtonState = result.buttonState();
                    fillNotice = result.notice();
                    refreshContentsInPlace(player);
                }
            } finally {
                if (!returning) filling = false;
            }
            return;
        }

        RecipeIngredient clickedIngredient = ingredientAtDetailSlot(detailConfig, slot);
        if (!editMode && event != null && clickedIngredient != null && event.isShiftClick() && event.isRightClick()
                && IngredientPreferenceMenu.reset(player, clickedIngredient)) {
            refreshContentsInPlace(player);
            return;
        }
        if (clickedIngredient != null && openIngredientOptions(player, clickedIngredient)) {
            return;
        }
        if (slot == detailConfig.getMaterialsSlot()) {
            return;
        }

        if (slot == detailConfig.getArrowSlot()) {
            return;
        }

        ItemStack clickedItem = preview.source(inventory, slot);
        if (clickedItem == null || clickedItem.getType().isAir()) {
            return;
        }

        if (navigateToLinkedRecipe(player, clickedItem, false)) {
            return;
        }
        String specialId = craftability().findSpecialRecipe(clickedItem);
        if (specialId != null && !specialId.equals(selectedSpecialRecipeId)) {
            if (navigateToSpecialRecipeList(player, specialId)) {
                return;
            }
            detailHistory.push(new DetailState(false, cookingPotMode, selectedRecipeId, null, recipeBackState));
            selectedSpecialRecipeId = specialId;
            navigateToState(player, GuiState.SPECIAL_RECIPE_DETAIL, false);
            return;
        }
        navigateToAddonRecipe(player, clickedItem);
    }

    private boolean navigateToSpecialRecipeList(Player player, String specialId) {
        if (recipeNavigationBlocked()) {
            return true;
        }
        if (specialId == null || plugin.getSpecialRecipeRegistry() == null) {
            return false;
        }
        List<SpecialRecipeInfo> recipes = plugin.getSpecialRecipeRegistry().getAll();
        int index = -1;
        for (int i = 0; i < recipes.size(); i++) {
            SpecialRecipeInfo info = recipes.get(i);
            if (specialId.equals(info.id())) {
                if (!specialRecipeRenderer.isListOnlySpecial(info)) {
                    return false;
                }
                index = i;
                break;
            }
        }
        if (index < 0) {
            return false;
        }
        DetailState origin = switch (state) {
            case RECIPE_DETAIL -> new DetailState(false, cookingPotMode, selectedRecipeId, null, recipeBackState);
            case SPECIAL_RECIPE_DETAIL -> new DetailState(true, cookingPotMode, selectedRecipeId,
                    selectedSpecialRecipeId, GuiState.SPECIAL_RECIPE_LIST);
            case INGREDIENT_OPTIONS -> ingredientOptionsOrigin;
            default -> null;
        };
        if (origin != null) {
            detailHistory.push(origin);
        }
        int pageSize = Math.max(1, config.getSpecialRecipeList().getRecipeSlots().size());
        pager.set(index / pageSize);
        navigateToState(player, GuiState.SPECIAL_RECIPE_LIST, true);
        return true;
    }

    private void restoreDetailState(Player player, DetailState previous) {
        if (previous.specialDetail()) {
            selectedSpecialRecipeId = previous.selectedSpecialRecipeId();
            navigateToState(player, GuiState.SPECIAL_RECIPE_DETAIL, false);
            return;
        }
        cookingPotMode = previous.cookingPotMode();
        selectedRecipeId = previous.selectedRecipeId();
        currentToolIndex = 0;
        fillButtonState = CookingPotFiller.FillButtonState.READY;
        if (previous.recipeBackState() == GuiState.INGREDIENT_OPTIONS && ingredientOptionsOrigin != null) {
            // A linked recipe was opened from the expanded ingredient list. Keep that list as the return view.
            recipeBackState = ingredientOptionsOrigin.recipeBackState();
            navigateToState(player, GuiState.INGREDIENT_OPTIONS, false);
            return;
        }
        recipeBackState = previous.recipeBackState();
        navigateToState(player, GuiState.RECIPE_DETAIL, false);
    }

    /** Returns true when recipe-navigation.jumps is switched off, so the jump must not happen. */
    private boolean recipeNavigationBlocked() {
        return !plugin.getConfigBoolean(true, "recipe-navigation.jumps");
    }

    private boolean navigateToLinkedRecipe(Player player, ItemStack clickedItem, boolean fromSpecial) {
        if (recipeNavigationBlocked()) {
            return true;
        }
        RecipeCraftability.LinkedRecipe linkedRecipe = craftability().findLinkedRecipe(clickedItem, cookingPotMode);
        if (linkedRecipe == null) {
            return false;
        }
        if (!fromSpecial && linkedRecipe.cookingPot() == cookingPotMode
                && Objects.equals(linkedRecipe.recipeId(), selectedRecipeId)) {
            return true;
        }
        Object linkedTarget = linkedRecipe.cookingPot()
                ? plugin.getCookingPotRecipes().getRecipe(getActiveCookingPotRecipeGroup(), linkedRecipe.recipeId())
                : plugin.getCuttingBoardRecipes().getRecipe(linkedRecipe.recipeId());
        if (linkedTarget != null && isRecipeLocked(linkedTarget, linkedRecipe.cookingPot(), player)) {
            return true;
        }
        detailHistory.push(new DetailState(fromSpecial, cookingPotMode, selectedRecipeId,
                fromSpecial ? selectedSpecialRecipeId : null,
                state == GuiState.INGREDIENT_OPTIONS
                        ? GuiState.INGREDIENT_OPTIONS
                        : (fromSpecial ? GuiState.SPECIAL_RECIPE_LIST : recipeBackState)));
        selectedRecipeId = linkedRecipe.recipeId();
        cookingPotMode = linkedRecipe.cookingPot();
        currentToolIndex = 0;
        fillButtonState = CookingPotFiller.FillButtonState.READY;
        navigateToState(player, GuiState.RECIPE_DETAIL, false);
        return true;
    }

    private RecipeViewGuiConfig.RecipeDetailConfig getActiveDetailConfig() {
        if (cookingPotMode) {
            return getActiveCookingPotDetailConfig();
        }
        return config.getCuttingBoardDetail();
    }

    private RecipeViewGuiConfig.RecipeDetailConfig getActiveCookingPotDetailConfig() {
        String customId = getActiveCookingPotRecipeGroup();
        if (customId != null && !customId.isBlank() && !config.hasCustomCookingPotDetail(customId)
                && RecipeViewCache.warnMissingCustomDetailOnce(customId)) {
            plugin.getLogger().warning(I18n.formatNamedArgs("console.gui.missing_custom_recipe_detail",
                    "id", customId));
        }
        RecipeViewGuiConfig.RecipeDetailConfig detailConfig = config.getCookingPotDetail(customId);
        warnIfCookingPotDetailTooSmall(customId, detailConfig);
        return detailConfig;
    }

    private void warnIfCookingPotDetailTooSmall(String customId, RecipeViewGuiConfig.RecipeDetailConfig detailConfig) {
        String warningKey = customId == null || customId.isBlank() ? "default" : customId;
        if (!RecipeViewCache.warnCapacityOnce(warningKey)) {
            return;
        }
        int visibleIngredients = detailConfig.getIngredientSlots().size();
        int maxIngredients = 0;
        String maxRecipeId = null;
        for (CookingPotRecipe recipe : plugin.getCookingPotRecipes().getRecipes(customId).values()) {
            int ingredients = recipe.getIngredients().size();
            if (ingredients > maxIngredients) {
                maxIngredients = ingredients;
                maxRecipeId = recipe.getId();
            }
        }
        if (maxIngredients > visibleIngredients) {
            plugin.getLogger().warning(I18n.formatNamedArgs("console.gui.recipe_detail_capacity",
                    "id", warningKey,
                    "recipe", maxRecipeId,
                    "ingredients", maxIngredients,
                    "slots", visibleIngredients));
        }
    }

    private void openEditorForRecipe(Player player, String recipeId, boolean isCookingPot) {
        RecipeEditorView.openFromViewerLater(plugin, player, recipeId, isCookingPot);
    }

    private String getActiveCookingPotRecipeGroup() {
        if (!fromCookingPot || cookingPotLocation == null) {
            return null;
        }
        if (!recipeGroupResolved) {
            if (!plugin.scheduler().isOwnedByCurrentRegion(cookingPotLocation)) return null;
            CookingPotBlockBehavior behavior = CookingPotBlockBehavior.getBlockBehavior(cookingPotLocation);
            cachedRecipeGroupId = behavior == null ? null : behavior.getCustomRecipeGroupId();
            recipeGroupResolved = true;
        }
        return cachedRecipeGroupId;
    }

    private void navigateToState(Player player, GuiState newState, boolean preservePage) {
        // Entering a list from the main menu starts a fresh browse; returning from a detail view keeps the page.
        if (!preservePage
                && (newState == GuiState.MAIN_MENU || newState == GuiState.COOKING_POT_LIST || newState == GuiState.CUTTING_BOARD_LIST)) {
            pager.reset();
        }
        if (newState == GuiState.RECIPE_DETAIL) {
            currentToolIndex = 0;
            currentToolPreviewIndex = 0;
            toolCycle.reset();
        }
        state = newState;
        refresh(player);
        reopenInventory(player);
    }

    private void refreshAndReopen(Player player) {
        refresh(player);
        reopenInventory(player);
    }

    private void refreshContentsInPlace(Player player) {
        Inventory visibleInventory = inventory;
        String visibleTitle = renderedListTitle;
        refresh(player, false);
        Inventory renderedInventory = inventory;
        if (visibleInventory == null || renderedInventory == null
                || !Objects.equals(visibleTitle, renderedListTitle)
                || visibleInventory.getSize() != renderedInventory.getSize()
                || PerformanceProbe.holder(player.getOpenInventory().getTopInventory()) != this) {
            reopenInventory(player);
            return;
        }

        for (int slot = 0; slot < visibleInventory.getSize(); slot++) {
            visibleInventory.setItem(slot, renderedInventory.getItem(slot));
        }
        inventory = visibleInventory;
        player.updateInventory();
    }

    private void changePage(Player player, int delta) {
        pager.set(pager.page() + delta);
        refreshAndReopen(player);
    }

    // Returns true and flips the page when slot is a usable prev/next button; false otherwise, so callers
    // can fall through to their other slot handlers.
    private boolean handlePageClick(Player player, int slot, int prevSlot, int nextSlot, int totalPages) {
        if (slot == prevSlot && pager.page() > 0) {
            changePage(player, -1);
            return true;
        }
        if (slot == nextSlot && pager.page() < totalPages - 1) {
            changePage(player, 1);
            return true;
        }
        return false;
    }

    private void reopenInventory(Player player) {
        if (player == null) {
            return;
        }
        ignoreNextClose = true;
        try {
            doOpen(null);
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        } finally {
            ignoreNextClose = false;
        }
    }

    private void closeGui(Player player) {
        close();
        if (player.getOpenInventory().getTopInventory() == inventory) player.closeInventory();
    }

    private boolean returnToLinkedSource() {
        if (onExit == null) {
            return false;
        }
        close();
        removeFromActiveGuis(playerId);
        onExit.run();
        return true;
    }

    private boolean runBackButtonCommands(Player player, GuiConfig.GuiItem backItem) {
        if (!backButtonCommandsEnabled || player == null || backItem == null || backItem.hasNoCommands()) {
            return false;
        }

        List<String> commands = backItem.getCommands();
        closeGui(player);
        plugin.scheduler().runLaterForEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            for (String command : commands) {
                GuiCommandDispatcher.dispatch(player, command);
            }
        }, 1L);
        return true;
    }

    @Override
    public void onClose(InventoryCloseEvent event) {
        if (event.getPlayer() != player || PerformanceProbe.holder(event.getView().getTopInventory()) != this) return;
        if (closed) return;
        if (ignoreNextClose || event.getView().getTopInventory() != inventory) return;
        super.onClose(event);
    }

    private void returnToCookingPot(Player player) {
        if (cookingPotLocation == null) {
            closeGuiOnPlayerThread(player);
            return;
        }

        // Opening an inventory is a write on the viewer, so the whole hand-off runs on the player's own
        // entity scheduler. A player standing in the pot's region then reads the pot, re-checks access and
        // opens the GUI on that region's thread; a player whose current region does not own the pot cannot
        // keep a pot GUI open there anyway (its tick closes itself on a foreign region), so the recipe view
        // is closed instead of opening a GUI that would immediately disappear.
        plugin.scheduler().runLaterForEntity(player, () -> {
            if (!player.isOnline() || closed) {
                return;
            }
            World world;
            try {
                world = cookingPotLocation.getWorld();
            } catch (RuntimeException unloaded) {
                // Bukkit throws "World unloaded" once the location's weakly held world has been collected.
                closeGui(player);
                return;
            }
            if (world == null || !plugin.scheduler().isOwnedByCurrentRegion(cookingPotLocation)) {
                closeGui(player);
                return;
            }

            var blockEntity = CookingPotBlockBehavior.getBlockEntity(cookingPotLocation);
            var blockBehavior = blockEntity == null
                    ? null : CookingPotBlockBehavior.getBlockBehavior(cookingPotLocation);

            // Re-check permission + land protection before re-opening: this is a fresh GUI open just like a
            // direct interaction, and access may have changed since the pot was first opened.
            if (blockEntity != originPot || blockBehavior == null || blockEntity.isInventoryLocked() || player.getWorld() != world
                    || player.getLocation().distanceSquared(cookingPotLocation) > 64
                    || !blockBehavior.canPlayerOpen(player, cookingPotLocation.getBlock())) {
                closeGui(player);
                return;
            }

            new CookingPotGui(plugin, blockEntity, blockBehavior, world, cookingPotLocation).open(player);
        }, 1L);
    }

    // This view stays open until the next screen replaces it, so a failed handoff closes it here; closing
    // another player's inventory is an entity write on Folia, so it runs on that player's own scheduler.
    private void closeGuiOnPlayerThread(Player player) {
        plugin.scheduler().runForEntity(player, () -> closeGui(player));
    }

    public static void cleanupAll() {
        for (RecipeViewGui gui : activeGuis.values()) {
            if (!gui.closed) {
                gui.close();
            }
        }
        activeGuis.clear();
        RecipeViewCache.clearConfig();
        RecipeIngredientIcons.clearItemCache();
        // Soft re-enable must register a new dispatcher after disable removes the listener.
        GuiListenerRegistrar.reset(RecipeViewEventDispatcher.class);
    }

    public static void closeAllOpenGuis() {
        for (Map.Entry<UUID, RecipeViewGui> entry : new ArrayList<>(activeGuis.entrySet())) {
            RecipeViewGui gui = entry.getValue();
            Player player = Bukkit.getPlayer(entry.getKey());
            if (gui != null && !gui.closed) {
                gui.close();
            }
            activeGuis.remove(entry.getKey(), gui);
            if (player != null && player.isOnline()) {
                closeViewerInventory(player, gui.inventory);
            }
        }
    }

    @Override
    protected AbstractInventoryGui findExistingGui(UUID playerId) {
        return activeGuis.get(playerId);
    }

    @Override
    protected void putActiveGui(UUID playerId, AbstractInventoryGui gui) {
        activeGuis.put(playerId, (RecipeViewGui) gui);
    }

    @Override
    protected void removeFromActiveGuis(UUID playerId) {
        activeGuis.remove(playerId, this);
    }

    @Override
    protected void ensureListenerRegistered() {
        GuiListenerRegistrar.ensureRegistered(RecipeViewEventDispatcher.class,
                RecipeViewEventDispatcher::new, plugin);
    }

    static RecipeViewGui removeActiveGui(UUID playerId) {
        return activeGuis.remove(playerId);
    }

}
