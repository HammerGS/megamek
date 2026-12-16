/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Align;
import org.junit.jupiter.api.Test;

class LabelTest {
    /** Known bearings and line metrics, independent of the installed fonts and graphics driver. */
    static BitmapFont font() {
        var data = new BitmapFont.BitmapFontData();
        var font = new BitmapFont(data, new TextureRegion(), false);
        data.capHeight = 12;
        data.lineHeight = 20;
        data.down = -20;
        data.ascent = -3;
        data.descent = -4;
        data.spaceXadvance = 5;
        data.xHeight = 9;
        for (char c = ' '; c < 127; c++) {
            var glyph = new BitmapFont.Glyph();
            glyph.id = c;
            glyph.width = c == ' ' ? 0 : 8;
            glyph.xadvance = c == ' ' ? 5 : 10;
            glyph.xoffset = 1;
            glyph.yoffset = -16;
            glyph.height = 13;
            data.setGlyph(c, glyph);
        }
        data.missingGlyph = data.getGlyph('?');
        return font;
    }

    @Test
    void wrapReflowsIntoTheAllocatedWidthAndAlignsShortLinesWithinTheBlock() {
        Label text = new Label("one two three", new Label.LabelStyle(font(), Color.WHITE));
        text.setWrap(true);
        text.setAlignment(Align.center);
        text.setSize(50, 55);
        text.validate();
        assertEquals(0, text.getPrefWidth());
        assertEquals(60, text.getPrefHeight());
        assertEquals(3, text.getGlyphLayout().runs.size);
        assertEquals(10, text.getGlyphLayout().runs.first().x);
        text.setWidth(150);
        text.validate();
        assertEquals(20, text.getPrefHeight());
        assertEquals(1, text.getGlyphLayout().runs.size);
    }

    @Test
    void ellipsisReservesTheFullCaptionAndDisappearsWhenSpaceReturns() {
        Label text = new Label("one two three", new Label.LabelStyle(font(), Color.WHITE));
        text.setEllipsis(true);
        text.setWidth(50);
        text.validate();
        assertEquals(118, text.getPrefWidth());
        assertEquals(47, text.getGlyphLayout().width);
        text.pack();
        assertEquals(118, text.getGlyphLayout().width);
        assertTrue(text.textEquals("one two three"));
    }

    @Test
    void aLocalScaleAndMissingModifierGlyphLeaveTheSharedFaceIntact() {
        var font = font();
        font.getData().setScale(.25f);
        Label.LabelStyle style = new Label.LabelStyle(font, Color.WHITE);
        Label shortcut = new Label("⌃+G", style);
        shortcut.setFontScale(.6f);
        shortcut.pack();
        assertEquals(16.8f, shortcut.getPrefWidth(), .001f);
        assertEquals(3, shortcut.getGlyphLayout().runs.first().glyphs.size);
        assertEquals(.25f, font.getScaleX());
        assertEquals(.25f, font.getScaleY());
        assertEquals(7, new Label("HUD", style).getPrefWidth(), .001f);
    }
}
