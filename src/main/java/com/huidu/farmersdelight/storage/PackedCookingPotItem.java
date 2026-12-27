package com.huidu.farmersdelight.storage;

import com.huidu.farmersdelight.api.compat.ce.CeItemInterop;
import com.huidu.farmersdelight.api.compat.ce.TooltipUtils;
import com.huidu.farmersdelight.api.text.FarmersDelightText;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockBehavior;
import com.huidu.farmersdelight.block.behavior.CookingPotBlockEntityController;
import com.huidu.farmersdelight.util.Constants;
import com.huidu.farmersdelight.util.CustomBlockUtils;
import com.huidu.farmersdelight.util.ItemUtils;
import com.huidu.farmersdelight.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks;
import net.momirealms.craftengine.bukkit.item.BukkitItemManager;
import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.core.item.component.DataComponentKeys;
import net.momirealms.craftengine.core.util.Key;
import net.momirealms.craftengine.libraries.nbt.CompoundTag;
import net.momirealms.craftengine.libraries.nbt.ListTag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

public final class PackedCookingPotItem {

    private static final Key POT_ID = Key.of(Constants.BLOCK_COOKING_POT);
    private static final String SINGLE_SERVING = "farmersdelight.tooltip.cooking_pot.single_serving";
    private static final String MANY_SERVINGS = "farmersdelight.tooltip.cooking_pot.many_servings";

    private PackedCookingPotItem() {
    }

    public static Item pack(ItemStack item, String dataKey, CompoundTag data, ItemStack meal) {
        if (!empty(meal)) updateLore(item, null, meal);
        Item wrapped = BukkitItemManager.instance().wrap(item);
        PackedCarrierCodec.write(wrapped, DataComponentKeys.CUSTOM_DATA, dataKey, data);
        if (!empty(meal)) updateBar(wrapped, meal);
        return wrapped;
    }

    /** Finds a meal that still owes its serving container. Finished output slots are already served. */
    public static Serving serving(ItemStack pot, ItemStack container) {
        if (empty(pot) || pot.getAmount() != 1 || empty(container)) return null;
        if (!POT_ID.toString().equals(ItemUtils.getCustomItemId(pot))) return null;
        var definition = CraftEngineBlocks.byId(POT_ID);
        if (definition == null) return null;
        var behavior = CustomBlockUtils.getBehavior(definition.defaultState(), CookingPotBlockBehavior.class);
        if (behavior == null) return null;

        Item wrapped = BukkitItemManager.instance().wrap(pot);
        String key = behavior.getCustomDataKey();
        CompoundTag data = PackedCarrierCodec.read(wrapped, DataComponentKeys.CUSTOM_DATA, key);
        if (data == null || data.getList("items") == null) return null;
        var layout = CookingPotBlockEntityController.readLayout(data, behavior.getLayout());
        if (layout == null) return null;
        int version = data.getInt("data_version", -1);
        ItemStack required = ItemUtils.parseStoredItem(data.get("meal_container"), version);
        if (empty(required) || !ItemUtils.isSameItem(required, container)) return null;

        ListTag items = data.getList("items");
        int[] pending = layout.pendingOutputSlots();
        for (int slot : pending) {
            for (int index = 0; index < items.size(); index++) {
                CompoundTag entry = items.getCompound(index);
                if (entry == null || entry.getInt("slot", -1) != slot) continue;
                ItemStack meal = ItemUtils.parseStoredItem(entry, version);
                if (!empty(meal)) {
                    return new Serving(pot, key, data, index, meal, pending, layout.outputSlots());
                }
            }
        }
        return null;
    }

    public static final class Serving {
        private final ItemStack pot;
        private final String dataKey;
        private final CompoundTag data;
        private final int index;
        private final ItemStack meal;
        private final int[] pending;
        private final int[] output;

        private Serving(ItemStack pot, String dataKey, CompoundTag data, int index, ItemStack meal,
                        int[] pending, int[] output) {
            this.pot = pot;
            this.dataKey = dataKey;
            this.data = data;
            this.index = index;
            this.meal = meal;
            this.pending = pending;
            this.output = output;
        }

        public int count() {
            return meal.getAmount();
        }

        public ItemStack result() {
            return meal.asOne();
        }

        public ItemStack remainingPot(int servings) {
            if (servings < 1 || servings > count()) return null;
            CompoundTag updated = data.copy();
            ListTag items = updated.getList("items");
            if (servings == count()) {
                items.remove(index);
            } else {
                CompoundTag originalSlot = items.getCompound(index);
                CompoundTag slot = ItemUtils.saveBukkitItemAsTag(meal.asQuantity(count() - servings));
                if (slot == null) return null;
                slot.putInt("slot", originalSlot.getInt("slot"));
                items.set(index, slot);
            }
            ItemStack displayed = nextDisplay(items, updated.getInt("data_version", -1), pending);
            if (displayed == null) displayed = nextDisplay(items, updated.getInt("data_version", -1), output);
            ItemStack copy = pot.clone();
            updateLore(copy, meal, displayed);
            Item wrapped = BukkitItemManager.instance().wrap(copy);
            PackedCarrierCodec.write(wrapped, DataComponentKeys.CUSTOM_DATA, dataKey, updated);
            updateBar(wrapped, displayed);
            return CeItemInterop.asBukkitStack(wrapped);
        }
    }

    private static ItemStack nextDisplay(ListTag items, int version, int[] slots) {
        for (int slot : slots) {
            for (int index = 0; index < items.size(); index++) {
                CompoundTag entry = items.getCompound(index);
                if (entry == null || entry.getInt("slot", -1) != slot) continue;
                ItemStack stack = ItemUtils.parseStoredItem(entry, version);
                if (!empty(stack)) return stack;
            }
        }
        return null;
    }

    private static void updateBar(Item wrapped, ItemStack meal) {
        if (empty(meal)) {
            wrapped.removeComponent(DataComponentKeys.DAMAGE);
            wrapped.removeComponent(DataComponentKeys.MAX_DAMAGE);
            return;
        }
        wrapped.maxDamage(64);
        wrapped.damage(Math.max(1, 64 - Math.min(64, meal.getAmount())));
        TooltipUtils.hideDurabilityLine(wrapped);
    }

    private static void updateLore(ItemStack pot, ItemStack previous, ItemStack next) {
        ItemMeta meta = pot.getItemMeta();
        if (meta == null) return;
        List<Component> current = meta.lore();
        List<Component> lore = current == null ? new ArrayList<>() : new ArrayList<>(current);
        if (!empty(previous)) {
            List<Component> old = mealLore(previous);
            for (int index = 0; index + old.size() <= lore.size(); index++) {
                if (lore.get(index) instanceof TranslatableComponent line
                        && (SINGLE_SERVING.equals(line.key()) || MANY_SERVINGS.equals(line.key()))
                        && lore.subList(index, index + old.size()).equals(old)) {
                    lore.subList(index, index + old.size()).clear();
                    break;
                }
            }
        }
        if (!empty(next)) lore.addAll(mealLore(next));
        meta.lore(lore.isEmpty() ? null : lore);
        pot.setItemMeta(meta);
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.isEmpty();
    }

    private static List<Component> mealLore(ItemStack meal) {
        int servings = meal.getAmount();
        List<Component> lore = new ArrayList<>(3);
        // Display the serving count, meal icon and name with a readable server fallback.
        Component servingsLine = FarmersDelightText.translatable(
                servings == 1
                        ? SINGLE_SERVING
                        : MANY_SERVINGS,
                servings
        ).color(NamedTextColor.GRAY);
        lore.add(servingsLine.decoration(TextDecoration.ITALIC, false));

        // Name line: the meal name (white), prefixed with the meal's inline icon glyph when its pack registers
        // one (configuration/meal_icons.yml). Built from an empty root so the name keeps the normal font instead
        // of inheriting the glyph font, which would render the letters as boxes.
        Component name = ItemUtils.getTranslatableDisplayComponentNoAnvil(meal).colorIfAbsent(NamedTextColor.WHITE);
        String glyphId = mealGlyphId(ItemUtils.getCustomItemId(meal), ItemUtils.getVanillaMaterialItemId(meal));
        if (glyphId == null) {
            lore.add(name.decoration(TextDecoration.ITALIC, false));
        } else {
            // The <image:...> tag stays in the lore instead of being resolved to the glyph character here:
            // characters are allocated while the pack is generated and move when an icon set changes, whereas
            // CraftEngine replaces this tag inside the item-lore packet with the current allocation. A pot filled
            // before an icon update therefore keeps rendering the icon its own pack declares.
            lore.add(Component.empty()
                    .append(Text.deserialize("<image:" + glyphId + ">").color(NamedTextColor.WHITE))
                    .append(Component.space())
                    .append(name)
                    .decoration(TextDecoration.ITALIC, false));
            // The icon is a 16px glyph inside a 9px tooltip line: it is drawn from 8px above the baseline down
            // to 8px below it, so the empty line after it is what keeps its lower half (and the tooltip box)
            // inside the tooltip. Dropping it clips the icon against the line below.
            lore.add(Component.empty());
        }
        return lore;
    }

    /**
     * The inline icon a meal's own pack registers for it: <namespace>:meal_<item>, with the namespace
     * taken from the meal's CraftEngine id, so addon packs ship icons for their own meals and this plugin only
     * resolves them. Vanilla meals have no CraftEngine id and cannot own a pack, so they use
     * farmersdelight:meal_<material> — this plugin owns the pot tooltip and ships those icons itself
     * (their textures are referenced from the client's own vanilla assets, not redistributed). Returns null when
     * the meal has no usable id, which the glyph lookup treats as "no icon".
     */
    static String mealGlyphId(String customItemId, String vanillaItemId) {
        if (customItemId != null && !customItemId.isEmpty()) {
            int separator = customItemId.indexOf(':');
            // Exactly one colon: CraftEngine ids are namespace:value. MMOItems ids are mmoitems:<TYPE>:<ID> and
            // have no glyph, and a namespace-less id would build an invalid key.
            if (separator <= 0 || separator != customItemId.lastIndexOf(':')
                    || separator == customItemId.length() - 1) {
                return null;
            }
            return customItemId.substring(0, separator) + ":meal_" + customItemId.substring(separator + 1);
        }
        if (vanillaItemId == null || !vanillaItemId.startsWith("minecraft:")) {
            return null;
        }
        return "farmersdelight:meal_" + vanillaItemId.substring("minecraft:".length());
    }

}
