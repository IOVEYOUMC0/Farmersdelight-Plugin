package com.huidu.farmersdelight.gui.recipebook;

import com.huidu.farmersdelight.api.config.ConfigSectionReader;
import com.huidu.farmersdelight.gui.GuiConfig;
import com.huidu.farmersdelight.gui.GuiLayoutWarnings;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RecipeBookGuiConfig {

    // Slot types whose content is filled dynamically (categories/recipes/inputs/result) or conditionally
    // (page arrows, fill button) — chrome rendering skips these; everything else with an item is static chrome.
    private static final Set<String> DYNAMIC_OR_CONDITIONAL = Set.of(
            "category", "recipe", "ingredient", "result", "prev_page", "next_page", "fill");

    private final ViewConfig menu;
    private final ViewConfig list;
    private final ViewConfig detail;

    public RecipeBookGuiConfig(ViewConfig menu, ViewConfig list, ViewConfig detail) {
        this.menu = menu;
        this.list = list;
        this.detail = detail;
    }

    public ViewConfig menu() {
        return menu;
    }

    public ViewConfig list() {
        return list;
    }

    public ViewConfig detail() {
        return detail;
    }

    /** Resolves every static chrome item once during warmup, not on the first open. */
    public void warmItems() {
        menu.warmItems();
        list.warmItems();
        detail.warmItems();
    }

    public static RecipeBookGuiConfig fromConfig(ConfigurationSection section) {
        ConfigurationSection menuSection = section == null ? null : section.getConfigurationSection("menu");
        ConfigurationSection listSection = section == null ? null : section.getConfigurationSection("list");
        ConfigurationSection detailSection = section == null ? null : section.getConfigurationSection("detail");
        return new RecipeBookGuiConfig(
                ViewConfig.fromConfig(menuSection, defaultMenu()),
                ViewConfig.fromConfig(listSection, defaultList()),
                ViewConfig.fromConfig(detailSection, defaultDetail()));
    }

    public static final class ViewConfig {
        private final String title;
        private final int rows;
        private final List<String> layout;
        private final Map<Character, String> legend;
        private final Map<String, GuiConfig.GuiItem> items;
        // Role to slots, resolved once from the immutable layout and legend. A lazily filled cache here was
        // both a shared-mutable-state hazard (this config is shared by every viewer and, on Folia, read from
        // several region threads) and unnecessary: the whole grid is a few dozen cells.
        private final Map<String, List<Integer>> legendSlots;

        public ViewConfig(String title, int rows, List<String> layout,
                          Map<Character, String> legend, Map<String, GuiConfig.GuiItem> items) {
            this.title = title;
            this.rows = rows;
            this.layout = layout;
            this.legend = legend;
            this.items = items;
            Map<String, List<Integer>> byRole = new HashMap<>();
            // Only cells the inventory actually has are kept: a row longer than nine columns would otherwise map
            // two columns onto one slot, and a layout with more rows than `rows` would address slots past the end.
            // Both made the drawn page and the click handler disagree (or threw out of a setItem).
            int capacity = rows * 9;
            for (int row = 0; row < layout.size(); row++) {
                String line = layout.get(row);
                for (int col = 0; col < line.length() && col < 9; col++) {
                    int slot = row * 9 + col;
                    if (slot >= capacity) {
                        break;
                    }
                    String role = legend.get(line.charAt(col));
                    if (role != null) {
                        byRole.computeIfAbsent(role, key -> new ArrayList<>()).add(slot);
                    }
                }
            }
            byRole.replaceAll((role, slots) -> List.copyOf(slots));
            this.legendSlots = Map.copyOf(byRole);
        }

        public String title() {
            return title;
        }

        public int size() {
            return rows * 9;
        }

        public GuiConfig.GuiItem item(String key) {
            return items.get(key);
        }

        public void warmItems() {
            for (GuiConfig.GuiItem item : items.values()) {
                item.warm();
            }
        }

        /** Slots whose legend role equals the given type; empty when the layout defines no such role. */
        public List<Integer> slotsByType(String type) {
            List<Integer> slots = legendSlots.get(type);
            return slots == null ? List.of() : slots;
        }

        public int firstSlotByType(String type) {
            List<Integer> slots = slotsByType(type);
            return slots.isEmpty() ? -1 : slots.getFirst();
        }

        public void renderChrome(Inventory inventory) {
            renderChrome(inventory, false);
        }

        void renderChrome(Inventory inventory, boolean bedrock) {
            for (int row = 0; row < layout.size(); row++) {
                String line = layout.get(row);
                for (int col = 0; col < line.length(); col++) {
                    int slot = row * 9 + col;
                    if (slot >= inventory.getSize()) {
                        continue;
                    }
                    String type = legend.get(line.charAt(col));
                    if (type == null || DYNAMIC_OR_CONDITIONAL.contains(type)) {
                        continue;
                    }
                    GuiConfig.GuiItem item = items.get(type);
                    if (item != null) {
                        inventory.setItem(slot, item.createDisplayItem(bedrock));
                    }
                }
            }
        }

        static ViewConfig fromConfig(ConfigurationSection section, ViewConfig fallback) {
            if (section == null) {
                return fallback;
            }
            String title = ConfigSectionReader.optionalString(section, "title", fallback.title);
            int rows = GuiLayoutWarnings.clampRows(
                    ConfigSectionReader.optionalInt(section, "rows", fallback.rows),
                    section.getCurrentPath(), "recipe-book-gui");
            List<String> layout = ConfigSectionReader.optionalStringList(section, "layout");
            if (layout.isEmpty()) {
                layout = fallback.layout;
            }
            Map<Character, String> legend = new HashMap<>();
            ConfigurationSection legendSection = section.getConfigurationSection("legend");
            if (legendSection != null) {
                for (String key : legendSection.getKeys(false)) {
                    if (key.length() == 1) {
                        legend.put(key.charAt(0), legendSection.getString(key));
                    }
                }
            }
            if (legend.isEmpty()) {
                legend = fallback.legend;
            }
            Map<String, GuiConfig.GuiItem> items = new HashMap<>();
            ConfigurationSection itemsSection = section.getConfigurationSection("items");
            if (itemsSection != null) {
                for (String key : itemsSection.getKeys(false)) {
                    ConfigurationSection itemSection = itemsSection.getConfigurationSection(key);
                    if (itemSection != null) {
                        items.put(key, GuiConfig.GuiItem.fromConfig(itemSection));
                    }
                }
            }
            if (items.isEmpty()) {
                items = fallback.items;
            }
            return new ViewConfig(title, rows, layout, legend, items);
        }
    }

    private static ViewConfig defaultMenu() {
        Map<Character, String> legend = new HashMap<>();
        legend.put('C', "category");
        legend.put('B', "back");
        legend.put('X', "background");
        Map<String, GuiConfig.GuiItem> items = new HashMap<>();
        items.put("background", new GuiConfig.GuiItem(Material.GRAY_STAINED_GLASS_PANE, null, " ", List.of()));
        items.put("back", new GuiConfig.GuiItem(Material.BARRIER, null, "Close", List.of()));
        List<String> layout = List.of(
                "XXXXXXXXX",
                "XCCCCCCCX",
                "XCCCCCCCX",
                "XCCCCCCCX",
                "XCCCCCCCX",
                "XXXXBXXXX");
        return new ViewConfig("Recipes", 6, layout, legend, items);
    }

    private static ViewConfig defaultList() {
        Map<Character, String> legend = new HashMap<>();
        legend.put('R', "recipe");
        legend.put('P', "prev_page");
        legend.put('N', "next_page");
        legend.put('B', "back");
        legend.put('X', "background");
        Map<String, GuiConfig.GuiItem> items = new HashMap<>();
        items.put("prev_page", new GuiConfig.GuiItem(Material.ARROW, null, "Previous", List.of()));
        items.put("next_page", new GuiConfig.GuiItem(Material.ARROW, null, "Next", List.of()));
        items.put("back", new GuiConfig.GuiItem(Material.BARRIER, null, "Back", List.of()));
        List<String> layout = List.of(
                "RRRRRRRRR",
                "RRRRRRRRR",
                "RRRRRRRRR",
                "RRRRRRRRR",
                "RRRRRRRRR",
                "PXXXBXXXN");
        return new ViewConfig("Recipes", 6, layout, legend, items);
    }

    private static ViewConfig defaultDetail() {
        Map<Character, String> legend = new HashMap<>();
        legend.put('I', "ingredient");
        legend.put('R', "result");
        legend.put('F', "fill");
        legend.put('B', "back");
        legend.put('X', "background");
        Map<String, GuiConfig.GuiItem> items = new HashMap<>();
        items.put("fill", new GuiConfig.GuiItem(Material.HOPPER, null, "Fill ingredients", List.of()));
        items.put("back", new GuiConfig.GuiItem(Material.ARROW, null, "Back", List.of()));
        List<String> layout = List.of(
                "XXXXXXXXX",
                "XIIIIIIRX",
                "XXXXXXXXX",
                "XXXXXXXXX",
                "XXXXXXXXX",
                "XXXXBXXFX");
        return new ViewConfig("Recipes", 6, layout, legend, items);
    }
}
