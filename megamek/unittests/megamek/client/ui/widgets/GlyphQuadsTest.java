/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import org.junit.jupiter.api.Test;

class GlyphQuadsTest {
    @Test
    void drawingAtAnOffsetOnlyTranslatesTheMeasuredLine() {
        var face = TextLayoutTest.font(.25f * 10 / 11.5f);
        var line = face.layout("W".repeat(100));
        var quads = new GlyphQuads(face);
        quads.add(line, 0, 0, Color.WHITE);
        float[] local = quads.vertices(0).clone();
        quads.clear();
        quads.add(line, 140, 0, Color.WHITE);
        for (int i = 0; i < quads.floatCount(0); i += 20) {
            assertEquals(local[i] + 140, quads.vertices(0)[i]);
        }
    }

    @Test
    void aRetainedLineFollowsItsGlyphsToANewPageAfterRescaling() {
        var face = TextLayoutTest.font(1);
        var label = face.layout("HUD");
        var next = new UiFont(12, 20, -4, 5, 1) {
            @Override public List<Texture> textures() { return List.of(); }

            @Override
            protected Glyph load(int point) {
                return new Glyph(point, 10, 1, 9, new Ink(1, 1, -7, 8, 13, .25f, .5f, .75f, 0));
            }
        };
        label.lines().getFirst().glyphs().forEach(glyph -> next.glyph(glyph.codePoint()));
        face.adopt(next);
        var quads = new GlyphQuads(face);
        quads.add(label, 0, 0, Color.WHITE);
        assertEquals(0, quads.floatCount(0));
        assertEquals(60, quads.floatCount(1));
        assertEquals(.25f, quads.vertices(1)[3]);
        assertEquals(28, label.width());
    }

    @Test
    void aLaterPageDoesNotInvalidateAnEarlierLabelAndClearSkipsUnusedPages() {
        Texture first = mock(Texture.class);
        Texture second = mock(Texture.class);
        var face = new UiFont(12, 20, -4, 5, .25f) {
            @Override public List<Texture> textures() { return List.of(first, second); }

            @Override
            protected Glyph load(int point) {
                if (point == ' ') {
                    return new Glyph(point, 5, 0, 5, null);
                }
                var ink = new Ink(point == 'B' ? 1 : 0, 2, -3, 8, 16, .1f, .6f, .3f, .2f);
                return new Glyph(point, 11, 2, 10, ink);
            }
        };
        var batch = mock(Batch.class);
        var line = new GlyphQuads(face);
        line.add(face.layout("A"), 10, 20, Color.CYAN);
        assertEquals(1, line.pageCount());
        line.add(face.layout(" B"), 13, 20, Color.CYAN);
        assertEquals(2, line.pageCount());
        assertEquals(20, line.floatCount(0));
        assertEquals(20, line.floatCount(1));
        assertEquals(10, line.vertices(0)[0]);
        assertEquals(16.25f, line.vertices(0)[1]);
        assertEquals(Color.CYAN.toFloatBits(), line.vertices(0)[2]);
        assertEquals(14.75f, line.vertices(1)[0], "space advance and left bearing share the local scale");
        assertEquals(16.75f, line.vertices(1)[10]);
        assertEquals(20.25f, line.vertices(1)[11]);
        line.draw(batch);
        verify(batch).draw(first, line.vertices(0), 0, 20);
        verify(batch).draw(second, line.vertices(1), 0, 20);

        line.clear();
        line.add(face.layout("B"), 0, 0, Color.WHITE);
        assertEquals(0, line.floatCount(0));
        line.draw(batch);
        verify(batch, times(2)).draw(second, line.vertices(1), 0, 20);
        verifyNoMoreInteractions(batch);
    }
}
