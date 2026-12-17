/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;
import org.junit.jupiter.api.Test;

class LabelTest {
    static UiFont font() {
        return TextLayoutTest.font(1);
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
        assertEquals(3, text.getTextLayout().lines().size());
        assertEquals(10, text.getTextLayout().lines().getFirst().x());
        text.setWidth(150);
        text.validate();
        assertEquals(20, text.getPrefHeight());
        assertEquals(1, text.getTextLayout().lines().size());
    }

    @Test
    void ellipsisReservesTheFullCaptionAndDisappearsWhenSpaceReturns() {
        Label text = new Label("one two three", new Label.LabelStyle(font(), Color.WHITE));
        text.setEllipsis(true);
        text.setWidth(50);
        text.validate();
        assertEquals(118, text.getPrefWidth());
        assertEquals(47, text.getTextLayout().width());
        text.pack();
        assertEquals(118, text.getTextLayout().width());
        assertTrue(text.textEquals("one two three"));
    }

    @Test
    void aLocalScaleAndMissingModifierGlyphLeaveTheSharedFaceIntact() {
        var font = TextLayoutTest.font(.25f);
        Label.LabelStyle style = new Label.LabelStyle(font, Color.WHITE);
        Label shortcut = new Label("⌃+G", style);
        shortcut.setFontScale(.6f);
        shortcut.pack();
        assertEquals(16.8f, shortcut.getPrefWidth(), .001f);
        assertEquals(3, shortcut.getTextLayout().lines().getFirst().glyphs().size());
        assertEquals(.25f, font.scale());
        assertEquals(7, new Label("HUD", style).getPrefWidth(), .001f);
    }
}
