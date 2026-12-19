/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void wrappedLinesCenterWithinTheWidestLineAndKeepEmptyRows() {
        var atlas = new GlyphAtlas();
        var font = new Font(Font.MONOSPACED, Font.PLAIN, 18);
        float row = font.getLineMetrics("H", GlyphAtlas.CONTEXT).getHeight();
        float maxWidth = atlas.layout(font, "Wide ").width() + 1;
        var block = new TextBlock(atlas, font, "Wide it\r\n\r\nend", maxWidth, -1, true);
        assertTrue(block.wrapped());
        assertFalse(new TextBlock(atlas, font, "Wide\nit", maxWidth, -1, true).wrapped());
        var wide = new Label(atlas.layout(font, "Wide"), -1, maxWidth);
        var it = new Label(atlas.layout(font, "it"), -1, maxWidth);
        var end = new Label(atlas.layout(font, "end"), -1, maxWidth);
        assertEquals(wide.width(), block.width());
        assertEquals(4 * row, block.height());
        var expected = new Surface();
        wide.draw(expected, 5, 6);
        it.draw(expected, Math.round(5 + (wide.width() - it.width()) / 2), 6 + row);
        end.draw(expected, Math.round(5 + (wide.width() - end.width()) / 2), 6 + 3 * row);
        var actual = new Surface();
        block.draw(actual, 5, 6);
        assertEquals(expected.draws, actual.draws);
    }

    @Test
    void cornerMarksStayInsideSmallPanelsAndRailsArePaintedUnderneath() {
        var surface = new Surface();
        new Frame(20, 12, 2, 13, 1, 2).draw(surface, 3, 4);
        assertEquals(List.of(new Box(3, 4, 20, 2, 1), new Box(3, 4, 6, 2, 2), new Box(17, 4, 6, 2, 2),
              new Box(3, 4, 2, 6, 2), new Box(21, 4, 2, 6, 2),
              new Box(3, 14, 20, 2, 1), new Box(3, 14, 6, 2, 2), new Box(17, 14, 6, 2, 2),
              new Box(3, 10, 2, 6, 2), new Box(21, 10, 2, 6, 2)), surface.draws);
    }

    @Test
    void pointerFollowsNestedPaintOrderAndOnlyActivatesTheCapturedButton() {
        var events = new ArrayList<String>();
        var idle = new Panel(20, 10, 0xFF000001);
        var over = new Panel(20, 10, 0xFF000002);
        var lower = new Button(idle, over, () -> events.add("lower"));
        var upper = new Button(idle, over, () -> events.add("upper"));
        var outer = new Panel(80, 60, 0);
        var inner = new Panel(40, 20, 0);
        outer.add(lower, 10, 8);
        outer.add(inner, 12, 6);
        inner.add(upper, 4, 2);
        assertSame(lower, outer.buttonAt(15, 8));
        assertSame(upper, outer.buttonAt(16, 8));
        assertNull(outer.buttonAt(36, 8));
        assertNull(outer.buttonAt(16, 18));
        var pointer = new Button.Pointer();
        pointer.press(upper);
        pointer.release(lower);
        pointer.press(upper);
        pointer.cancel();
        pointer.release(upper);
        pointer.press(upper);
        pointer.release(null);
        assertEquals(List.of(), events);
        pointer.press(upper);
        pointer.move(null);
        pointer.release(upper);
        pointer.release(upper);
        assertEquals(List.of("upper"), events);
        var canvas = new Surface();
        outer.draw(canvas, 0, 0);
        assertEquals(List.of(new Box(10, 8, 20, 10, 0xFF000001), new Box(16, 8, 20, 10, 0xFF000002)), canvas.draws);
    }

    @Test
    void progressStaysWithinTheTrack() {
        var surface = new Surface();
        new ProgressBar(80, 4, -.1f, 1, 2).draw(surface, 10, 5);
        new ProgressBar(80, 4, .25f, 1, 2).draw(surface, 10, 10);
        new ProgressBar(80, 4, 1.1f, 1, 2).draw(surface, 10, 15);
        assertEquals(List.of(new Box(10, 5, 80, 4, 1),
              new Box(10, 10, 80, 4, 1), new Box(10, 10, 20, 4, 2),
              new Box(10, 15, 80, 4, 1), new Box(10, 15, 80, 4, 2)), surface.draws);
    }
}
