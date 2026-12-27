package com.huidu.farmersdelight.api.text;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FontComponentsTest {
    @Test
    void tagsDoNotLeakIntoTextWithoutAFontManager() {
        assertEquals("abc", FarmersDelightText.resolveGlyphs(
                "a<offset:-1.25><shift:0.5>b<glyph:test:icon:2:1><image:test:icon:1>c"));
        assertEquals("<red>name", FarmersDelightText.resolveGlyphs(
                "<red><offset:99999999999999><glyph:test:icon:9999999999999:0>name"));
    }

    @Test
    void invalidCoordinatesAndUnboundedOffsetsAreEmpty() {
        assertEquals(Component.empty(), FarmersDelightText.glyph("test:icon", -1, 0));
        assertEquals(Component.empty(), FarmersDelightText.offset(Double.NaN));
        assertEquals("", FarmersDelightText.shift(Double.NEGATIVE_INFINITY));
        assertEquals("", FarmersDelightText.shift(Integer.MIN_VALUE));
        assertEquals(FarmersDelightText.shift(2), FarmersDelightText.shift(2.0));
    }
}
