package com.huidu.farmersdelight.recipe;

import com.huidu.farmersdelight.util.compat.CraftEnginePackets;
import net.momirealms.craftengine.bukkit.api.BukkitAdaptor;
import net.momirealms.craftengine.proxy.bukkit.craftbukkit.inventory.CraftItemStackProxy;
import net.momirealms.craftengine.proxy.minecraft.network.protocol.game.ClientboundBundlePacketProxy;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

final class RecipeDiscoveryToast {
    private static final Bindings BINDINGS = Bindings.resolve();

    private RecipeDiscoveryToast() {}

    record Icons(ItemStack station, ItemStack result) {}

    static boolean send(Player player, List<Icons> icons) {
        if (BINDINGS == null || !CraftEnginePackets.available() || icons.isEmpty() || !Bukkit.isOwnedByCurrentRegion(player)) {
            return false;
        }
        try {
            var user = BukkitAdaptor.adapt(player);
            if (user == null || user.isFakePlayer() || !hasMatchingProtocol(user.protocolVersion().getId())) {
                return false;
            }
            return CraftEnginePackets.send(user, BINDINGS.packet(icons));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean hasMatchingProtocol(int clientProtocol) {
        return clientProtocol == -1 || clientProtocol == Bukkit.getUnsafe().getProtocolVersion();
    }

    private record Bindings(Constructor<?> stackSlot, Method stackTemplate, Constructor<?> shapelessDisplay,
                            Constructor<?> displayId, Constructor<?> displayEntry, Constructor<?> notificationEntry,
                            Constructor<?> add, Constructor<?> remove, Object craftingCategory) {
        static Bindings resolve() {
            try {
                Class<?> itemStack = minecraft("world.item.ItemStack");
                Class<?> stackSlotType = minecraft("world.item.crafting.display.SlotDisplay$ItemStackSlotDisplay");
                Constructor<?> stackSlot;
                Method stackTemplate = null;
                try {
                    stackSlot = stackSlotType.getConstructor(itemStack);
                } catch (NoSuchMethodException newerStackType) {
                    Class<?> templateType = minecraft("world.item.ItemStackTemplate");
                    stackSlot = stackSlotType.getConstructor(templateType);
                    stackTemplate = templateType.getMethod("fromNonEmptyStack", itemStack);
                }
                Class<?> slot = minecraft("world.item.crafting.display.SlotDisplay");
                Class<?> display = minecraft("world.item.crafting.display.RecipeDisplay");
                Class<?> id = minecraft("world.item.crafting.display.RecipeDisplayId");
                Class<?> entry = minecraft("world.item.crafting.display.RecipeDisplayEntry");
                Class<?> category = minecraft("world.item.crafting.RecipeBookCategory");
                Class<?> addPacket = minecraft("network.protocol.game.ClientboundRecipeBookAddPacket");
                return new Bindings(stackSlot, stackTemplate,
                        minecraft("world.item.crafting.display.ShapelessCraftingRecipeDisplay")
                                .getConstructor(List.class, slot, slot),
                        id.getConstructor(int.class),
                        entry.getConstructor(id, display, OptionalInt.class, category, Optional.class),
                        minecraft("network.protocol.game.ClientboundRecipeBookAddPacket$Entry")
                                .getConstructor(entry, boolean.class, boolean.class),
                        addPacket.getConstructor(List.class, boolean.class),
                        minecraft("network.protocol.game.ClientboundRecipeBookRemovePacket").getConstructor(List.class),
                        minecraft("world.item.crafting.RecipeBookCategories").getField("CRAFTING_MISC").get(null));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private Object packet(List<Icons> icons) throws ReflectiveOperationException {
            List<Object> displayIds = new ArrayList<>(icons.size());
            List<Object> notifications = new ArrayList<>(icons.size());
            for (Icons icon : icons) {
                Object id = displayId.newInstance(Integer.MAX_VALUE - displayIds.size());
                Object display = shapelessDisplay.newInstance(List.of(), itemSlot(icon.result()), itemSlot(icon.station()));
                Object entry = displayEntry.newInstance(id, display, OptionalInt.empty(), craftingCategory, Optional.empty());
                displayIds.add(id);
                notifications.add(notificationEntry.newInstance(entry, true, false));
            }
            // The client copies the toast icons before processing the removal in this bundle.
            return ClientboundBundlePacketProxy.INSTANCE.newInstance(List.of(
                    add.newInstance(notifications, false), remove.newInstance(displayIds)));
        }

        private Object itemSlot(ItemStack icon) throws ReflectiveOperationException {
            Object stack = CraftItemStackProxy.INSTANCE.asNMSCopy(icon.asOne());
            return stackSlot.newInstance(stackTemplate == null ? stack : stackTemplate.invoke(null, stack));
        }

        private static Class<?> minecraft(String name) throws ClassNotFoundException {
            return Class.forName("net.minecraft." + name);
        }
    }
}
