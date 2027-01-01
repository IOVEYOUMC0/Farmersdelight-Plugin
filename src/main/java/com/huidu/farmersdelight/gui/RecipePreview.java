package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.food.FoodInformationService;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Per-viewer, read-only recipes. A replacement model must never become a navigation or ingredient ID. */
final class RecipePreview {
    private static final Pattern GRAPHICS = Pattern.compile("(?i)<(?:shift|image):[^>]+>");
    private final Map<Integer, ItemStack> originals = new HashMap<>();
    private final Player player;
    private final FoodInformationService food;
    boolean bedrock;
    private boolean fallback;

    RecipePreview(Player player, FoodInformationService food) {
        this.player = player;
        this.food = food;
        beginFrame();
    }

    boolean fallback() {
        return fallback;
    }

    static String plainTitle(String title) {
        return GRAPHICS.matcher(title).replaceAll("");
    }

    Component title(Component title) {
        return food.localizedPreview(title, player);
    }

    // Sample once per redraw, including a handshake completed after this view was constructed.
    void beginFrame() {
        originals.clear();
        bedrock = player != null && food != null && food.usesBedrockIcons(player);
        fallback = !bedrock && player != null && food != null && !food.usesPack(player);
    }

    ItemStack source(Inventory inventory, int slot) {
        var actual = originals.get(slot);
        if (actual != null) return actual;
        ItemStack item = inventory.getItem(slot);
        return bedrock && GuiConfig.GuiItem.isDisplayOnly(item) ? null : item;
    }

    void render(Inventory inventory, RecipeViewGuiConfig.BaseConfig layout) {
        if (!fallback() || layout == null) return;
        for (int i = 0; i < inventory.getSize(); i++) {
            String kind = layout.getSlotType(i);
            if (kind != null && !kind.equals("background")) {
                replace(inventory, i, inventory.getItem(i), kind);
            }
        }
    }

    void rotate(Inventory inventory, int slot, ItemStack item) {
        if (!fallback() || !replace(inventory, slot, item, "ingredient")) {
            originals.remove(slot);
            inventory.setItem(slot, item);
        }
    }

    private boolean replace(Inventory inventory, int slot, ItemStack item, String kind) {
        if (item == null || item.isEmpty() || !item.hasItemMeta()) return false;
        var meta = item.getItemMeta();
        if (meta == null || meta.isHideTooltip()) return false;
        Material material = switch (kind) {
            case "back", "prev_page", "next_page" -> Material.ARROW;
            case "close" -> Material.BARRIER;
            case "arrow", "progress" -> Material.CLOCK;
            case "fill" -> Material.HOPPER;
            case "cooking_pot" -> Material.CAULDRON;
            case "cutting_board" -> Material.OAK_SLAB;
            case "special_recipes" -> Material.GRASS_BLOCK;
            default -> item.getType();
        };
        var display = decoration(item, meta, material);
        originals.put(slot, item.clone());
        inventory.setItem(slot, display);
        return true;
    }

    /** Display only. A pot uses this without registering a display replacement as a recipe source. */
    ItemStack decoration(ItemStack item, ItemMeta meta, Material material) {
        var display = food.preview(player, item, material);
        var displayMeta = display.getItemMeta();
        if (displayMeta == null || meta == null) return display;
        if (displayMeta.hasItemModel() && Material.AIR.getKey().equals(displayMeta.getItemModel())) {
            displayMeta.setItemModel(null);
        }
        if (meta.hasDisplayName()) displayMeta.displayName(food.localizedPreview(meta.displayName(), player));
        if (meta.hasLore()) displayMeta.lore(meta.lore().stream().map(line -> food.localizedPreview(line, player)).toList());
        if (meta.isHideTooltip()) displayMeta.setHideTooltip(true);
        display.setItemMeta(displayMeta);
        return display;
    }
}
