package com.huidu.farmersdelight.util.compat;

import net.momirealms.craftengine.core.item.Item;
import net.momirealms.craftengine.libraries.nbt.StringTag;

// Preserve the unambiguous legacy MMOItems identity stored in custom_data. Construction uses CE ItemSource.
public final class MMOItemsCompat {

    private static final String PREFIX = "mmoitems:";
    // Identity keys MMOItems writes into the minecraft:custom_data component.
    private static final String KEY_ITEM_TYPE = "MMOITEMS_ITEM_TYPE";
    private static final String KEY_ITEM_ID = "MMOITEMS_ITEM_ID";

    private MMOItemsCompat() {
    }

    static String getItemId(Item item) {
        if (!(item.getSparrowTag(KEY_ITEM_TYPE) instanceof StringTag type) || type.getAsString().isEmpty()) return null;
        if (!(item.getSparrowTag(KEY_ITEM_ID) instanceof StringTag id) || id.getAsString().isEmpty()) return null;
        return PREFIX + type.getAsString() + ":" + id.getAsString();
    }
}
