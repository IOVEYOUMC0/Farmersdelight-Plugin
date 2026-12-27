package com.huidu.farmersdelight.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GuiPagingTest {

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void pageCountAlwaysHasAtLeastOnePage() {
        assertEquals(1, GuiPaging.pageCount(0, 10));
        assertEquals(1, GuiPaging.pageCount(10, 10));
        assertEquals(2, GuiPaging.pageCount(11, 10));
        assertEquals(1, GuiPaging.pageCount(6, 0));
    }

    @Test
    void clampKeepsThePageInsideTheList() {
        assertEquals(0, GuiPaging.clampPage(-5, 3));
        assertEquals(2, GuiPaging.clampPage(9, 3));
        assertEquals(1, GuiPaging.clampPage(1, 3));
        assertEquals(0, GuiPaging.clampPage(1, 0));
    }

    @Test
    void startIndexUsesTheClampedPageSize() {
        assertEquals(20, GuiPaging.startIndex(2, 10));
        assertEquals(0, GuiPaging.startIndex(-1, 10));
        assertEquals(1, GuiPaging.startIndex(1, 0));
    }

    @Test
    void onlyPopulatedSlotsOnTheDrawnPageRequireRecipeLookup() {
        RecipePager pager = new RecipePager();
        List<Integer> slots = List.of(10, 12, 14);
        assertEquals(-1, RecipeViewGui.drawnRecipeIndex(pager, slots, 10, 0));
        assertEquals(-1, RecipeViewGui.drawnRecipeIndex(pager, slots, 11, 4));
        assertEquals(2, RecipeViewGui.drawnRecipeIndex(pager, slots, 14, 4));
        pager.set(1);
        assertEquals(3, RecipeViewGui.drawnRecipeIndex(pager, slots, 10, 4));
        assertEquals(-1, RecipeViewGui.drawnRecipeIndex(pager, slots, 12, 4));
        assertEquals(-1, RecipeViewGui.drawnRecipeIndex(pager, slots, 14, 4));
        pager.clamp(pager.totalPages(2, slots.size()));
        assertEquals(0, pager.page());
        assertEquals(1, RecipeViewGui.drawnRecipeIndex(pager, slots, 12, 2));
        assertEquals(-1, RecipeViewGui.drawnRecipeIndex(pager, slots, 14, 2));
    }

    @Test
    void titlePlaceholdersAreSubstitutedAndMissingOnesStay() {
        assertEquals("Page 2 of 5", plain(GuiPaging.withPageInfo(Component.text("Page {page} of {total}"), 2, 5)));
        assertEquals("Plain", plain(GuiPaging.withPageInfo(Component.text("Plain"), 2, 5)));
    }
}
