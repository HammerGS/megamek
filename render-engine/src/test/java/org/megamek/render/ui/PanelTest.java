/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.GlyphAtlas;

class PanelTest {
    private record Box(float x, float y, float width, float height, int color) { }

    private static final class Surface implements Widget.Canvas {
        final List<Box> draws = new ArrayList<>();

        @Override
        public void rectangle(float x, float y, float width, float height, int argb) {
            draws.add(new Box(x, y, width, height, argb));
        }

        @Override
        public void quad(float x, float y, float width, float height, float u, float v, float u2, float v2, int argb) {
            rectangle(x, y, width, height, argb);
        }
    }

    @Test
    void nestingPreservesPaintOrderAndTheBaselineOfFittedText() {
        var atlas = new GlyphAtlas();
        var text = atlas.layout(new Font(Font.SANS_SERIF, Font.PLAIN, 24), "Forest");
        var label = new Label(text, 0xFFCCDDEE, text.width() / 2);
        var outer = new Panel(200, 100, 0xFF102030);
        var inner = new Panel(100, 40, 0xFF304050);
        inner.label(label, 8, 25);
        outer.add(inner, 10, 5);
        var expected = new Surface();
        expected.rectangle(20, 30, 200, 100, 0xFF102030);
        expected.rectangle(30, 35, 100, 40, 0xFF304050);
        text.draw(38, 60, .5f, 0xFFCCDDEE, expected);
        var actual = new Surface();
        outer.draw(actual, 20, 30);
        assertEquals(expected.draws, actual.draws);
        assertEquals(text.width() / 2, label.width());
    }

    @Test
    void narrowCardsCanCollapseAColumnWithoutEnlargingShortLabels() {
        var atlas = new GlyphAtlas();
        var text = atlas.layout(new Font(Font.SANS_SERIF, Font.PLAIN, 12), "1");
        assertEquals(text.width(), new Label(text, -1, 80).width());
        var surface = new Surface();
        new Label(text, -1, -4).draw(surface, 0, 0);
        assertEquals(List.of(), surface.draws);
    }
}
