package com.huidu.farmersdelight.gui;

import com.huidu.farmersdelight.api.gui.GuiLayout;
import com.huidu.farmersdelight.api.gui.GuiLayouts;
import net.momirealms.craftengine.core.util.Key;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cooking-pot/skillet layout seen through the shared read-only view.
 */
class GuiConfigLayoutTest {

    private static final Map<Character, String> LEGEND =
            Map.of('I', "ingredient", 'X', GuiLayout.BACKGROUND, 'O', "output");

    @Test
    void bedrockMapsOnlyVanillaAirDecorationsAndPreservesButtonMetadata() throws Exception {
        for (String model : List.of("air", "minecraft:air")) {
            var button = new GuiConfig.GuiItem(Material.ARROW, null, null, model, false, "next",
                    List.of(), null, List.of(), List.of("page"));
            var translated = button.displayVariant(true);
            assertEquals("farmersdelight:0", translated.getCustomItemId().toString());
            assertEquals(button.getCommands(), translated.getCommands());
            assertEquals(button.getName(), translated.getName());
            assertNull(button.displayVariant(false).getCustomItemId());
            assertEquals(Material.ARROW, button.getMaterial());
        }
        var custom = new GuiConfig.GuiItem(null, Key.of("addon:next"), null, "air", false,
                "next", List.of(), null, List.of());
        assertEquals(custom, custom.displayVariant(true));
        var visible = new GuiConfig.GuiItem(Material.ARROW, null, "next", List.of());
        assertEquals(visible, visible.displayVariant(true));
        var modelData = new GuiConfig.GuiItem(Material.ARROW, null, 7, "air", false,
                "next", List.of(), null, List.of());
        assertEquals(modelData, modelData.displayVariant(true));
        String path = "/craftengine/farmersdelight/resourcepack/assets/farmersdelight/textures/gui/sprites/icons/0.png";
        try (var input = getClass().getResourceAsStream(path)) {
            var frame = ImageIO.read(input);
            for (int y = 0; y < frame.getHeight(); y++) {
                for (int x = 0; x < frame.getWidth(); x++) assertEquals(0, frame.getRGB(x, y) >>> 24);
            }
        }
    }

    @Test
    void theInterfaceViewMatchesTheGrid() {
        GuiConfig config = config();

        assertEquals(3, config.rows());
        assertEquals(27, config.size());
        assertEquals(config.getSize(), config.size());
        assertTrue(config.contains(0));
        assertTrue(config.contains(26));
        assertFalse(config.contains(-1));
        assertFalse(config.contains(27));
        assertTrue(config.isFunctional(0));
        assertFalse(config.isFunctional(9), "a background cell is not functional");
        assertTrue(config.isFunctional(22), "an output cell is functional but not interactive");
        assertFalse(config.isFunctional(27), "a slot outside the inventory is not functional");
        assertFalse(config.isFunctional(-1), "and asking about one must not read a negative column");
        assertFalse(config.isInteractiveSlot(22));
        assertArrayEquals(new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 22}, config.functionalSlots());
        assertArrayEquals(new int[]{22}, config.slotsOf("output"));
        assertArrayEquals(new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8}, config.slotsOf("ingredient"));
        assertArrayEquals(new int[0], config.slotsOf("lure"), "an unknown type is empty, not null");
        assertArrayEquals(new int[0], config.slotsOf(null));
        assertEquals(22, config.firstSlotOf("output"));
        assertEquals(-1, config.firstSlotOf("lure"));
    }

    @Test
    void anUndrawnCellIsNullForTheSlotLookupAndBackgroundForTheReader() {
        GuiConfig config = new GuiConfig("title", "", "", true, 2,
                List.of("IIIII", "XXXXX"),
                Map.of('I', "ingredient", 'X', GuiLayout.BACKGROUND),
                Map.of(), List.of());

        assertNull(config.getSlotType(5), "a column this row does not draw");
        assertNull(config.getSlotType(18), "a row the grid does not draw");
        assertFalse(config.isFunctional(5));
        assertFalse(config.isFunctional(18));
        assertFalse(config.contains(18), "the layout is only two rows tall");
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, config.functionalSlots());
        assertEquals(GuiLayout.BACKGROUND,
                GuiLayouts.cellTypes(2, List.of("IIIII", "XXXXX"),
                        Map.of('I', "ingredient", 'X', GuiLayout.BACKGROUND))[5],
                "the normalising reader calls the undrawn cell background instead");
    }

    @Test
    void theViewsArraysAreCopies() {
        GuiConfig config = config();

        int[] functional = config.functionalSlots();
        int[] output = config.slotsOf("output");
        functional[0] = 99;
        output[0] = 99;

        assertEquals(0, config.functionalSlots()[0], "a caller cannot change the layout through the array");
        assertEquals(22, config.slotsOf("output")[0]);
    }

    @Test
    void aConfiguredRowCountIsClampedToWhatAnInventoryAccepts() {
        // Bukkit.createInventory rejects anything outside 1-6 rows, and every GUI here builds its inventory
        // straight from the configured row count.
        assertEquals(3, GuiLayoutWarnings.clampedRows(3));
        assertEquals(6, GuiLayoutWarnings.clampedRows(9));
        assertEquals(6, GuiLayoutWarnings.clampedRows(7));
        assertEquals(1, GuiLayoutWarnings.clampedRows(0));
        assertEquals(1, GuiLayoutWarnings.clampedRows(-4));
    }

    /** Three rows: nine ingredients, a background row, then an output cell under the background. */
    private static GuiConfig config() {
        return new GuiConfig("title", "", "", true, 3,
                List.of("IIIIIIIII", "XXXXXXXXX", "XXXXOXXXX"),
                LEGEND, Map.of(), List.of());
    }
}
