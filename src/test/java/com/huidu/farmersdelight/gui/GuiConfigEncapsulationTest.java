package com.huidu.farmersdelight.gui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GuiConfigEncapsulationTest {

    @Test
    void constructionAndAccessorsDoNotExposeMutableCollections() {
        List<String> layout = new ArrayList<>(List.of("I  "));
        Map<Character, String> legend = new HashMap<>();
        legend.put('I', "ingredient");
        Map<String, GuiConfig.GuiItem> items = new HashMap<>();
        GuiConfig config = new GuiConfig("title", "", "", false, 1, layout, legend, items, List.of());

        layout.clear();
        legend.clear();
        items.clear();

        assertEquals(1, config.getLayout().size());
        assertEquals("ingredient", config.getLegend().get('I'));
        assertThrows(UnsupportedOperationException.class, () -> config.getLayout().clear());
        assertThrows(UnsupportedOperationException.class, () -> config.getItems().clear());

        config.getIngredientSlots()[0] = 8;
        assertArrayEquals(new int[]{0}, config.getIngredientSlots());
    }
}
