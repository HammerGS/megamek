/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Align;
import org.junit.jupiter.api.Test;

class TextLayoutTest {
    /** One unit of left bearing, two units of tracking. Only ASCII and one supplementary glyph are available. */
    static UiFont font(float scale) {
        return new UiFont(12, 20, -4, 5, scale) {
            @Override public List<Texture> textures() { return List.of(); }

            @Override
            protected Glyph load(int point) {
                if (point == ' ') {
                    return new Glyph(point, 5, 1, 1, null);
                }
                if (point < 32 || (point >= 127 && point != 0x1F680)) {
                    return null;
                }
                return new Glyph(point, 10, 1, 9, new Ink(0, 1, -7, 8, 13, 0, 1, 1, 0));
            }
        };
    }

    @Test
    void eachUnicodeScalarGetsOneGlyphAndUnknownCharactersShareTheFallback() {
        var font = font(1);
        var line = font.layout("A🚀⌃\uE000").lines().getFirst();
        assertEquals(4, line.glyphs().size());
        assertEquals(0x1F680, line.glyphs().get(1).codePoint());
        assertSame(font.glyph('?'), line.glyphs().get(2));
        assertSame(font.glyph('?'), line.glyphs().getLast());
        assertEquals(38, line.width());
        assertArrayEquals(new float[] { 0, 10, 10, 20, 30, 39 }, font.positions("A🚀⌃\uE000"));
        assertThrows(UnsupportedOperationException.class, () -> line.glyphs().set(0, null));
    }

    @Test
    void aRangeDoesNotConsumeTextBeyondItsEnd() {
        var face = font(1);
        String text = "A🚀B";
        var run = face.layout(text, 1, 2).lines().getFirst();
        assertSame(face.glyph('?'), run.glyphs().getFirst());
        assertEquals(0x1F680, face.layout(text, 1, 3).lines().getFirst().glyphs().getFirst().codePoint());
    }

    @Test
    void softBreaksDropSpacesWhileBlankLinesReserveTheirFullHeight() {
        var font = font(1);
        String text = "one two\r\n\nx";
        var block = font.layout(text, 0, text.length(), 1, 33, Align.center, true, false);
        assertEquals(28, block.width());
        assertEquals(72, block.height());
        assertEquals(3, block.lines().size());
        assertEquals(-60, block.lines().getLast().y());
        assertEquals(12.5f, block.lines().getLast().x());
        assertEquals(2.5f, block.lines().getFirst().x());
    }

    @Test
    void aNarrowPendingLayoutKeepsTheMinimumWrapColumn() {
        var block = font(1).layout("HUD", 0, 3, 1, 0, Align.right, true, false);
        assertEquals(3, block.lines().size());
        assertEquals(7, block.lines().getLast().x());
    }

    @Test
    void ellipsisStartsAfterTheLastVisibleInkAndPreservesTheOriginalMetrics() {
        var font = font(.25f);
        var truncated = font.layout("one two", 0, 7, 1, 50, Align.left, false, true);
        assertEquals(47, truncated.width());
        assertEquals(5, truncated.lines().getFirst().glyphs().size());
        assertEquals('.', truncated.lines().getFirst().glyphs().getLast().codePoint());
        assertEquals(15.75f, font.layout("one two").width());
    }
}
