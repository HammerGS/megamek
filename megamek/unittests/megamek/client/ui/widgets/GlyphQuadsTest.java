/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Matrix4;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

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

    @Test
    void aScreenFaceDrawsEachLetterFromTheMaskNearestItsPenOnOneBaseline() {
        Texture page = mock(Texture.class);
        // The mask's left texture edge names the part of a pixel its outline was moved by.
        var face = new UiFont(12, 20, -4, 5, .25f) {
            @Override public List<Texture> textures() { return List.of(page); }
            @Override protected float rasterScale() { return 1.5f; }
            @Override protected Glyph load(int point) { return new Glyph(point, 11, 0, 8, mask(0)); }
            @Override protected Ink shift(Glyph glyph, float pixels) { return mask(pixels); }

            private Ink mask(float moved) { return new Ink(0, 0, 0, 8, 16, moved, 1, 1, 0); }
        };
        Graphics previous = Gdx.graphics;
        Gdx.graphics = mock(Graphics.class);
        try {
            when(Gdx.graphics.getBackBufferWidth()).thenReturn(600);
            when(Gdx.graphics.getBackBufferHeight()).thenReturn(300);
            Batch batch = mock(Batch.class);
            when(batch.getProjectionMatrix()).thenReturn(new Matrix4().setToOrtho2D(0, 0, 400, 200));
            when(batch.getTransformMatrix()).thenReturn(new Matrix4());
            var quads = new GlyphQuads(face);
            quads.add(face.layout("HHHH"), 10, 40, Color.WHITE);
            quads.draw(batch);
            var drawn = ArgumentCaptor.forClass(float[].class);
            verify(batch).draw(eq(page), drawn.capture(), eq(0), eq(80));
            float[] placed = drawn.getValue();
            // Pens at 15, 19.125, 23.25 and 27.375 screen pixels, 1.5 to a stage unit.
            int[] pixels = { 15, 19, 23, 27 };
            float[] moved = { 0, .25f, .25f, .5f };
            for (int i = 0; i < 4; i++) {
                assertEquals(pixels[i], placed[i * 20] * 1.5f, 1e-3f, "letter " + i + " starts on a whole pixel");
                assertEquals(moved[i], placed[i * 20 + 3], "letter " + i + " uses the mask nearest its pen");
                assertEquals(56, placed[i * 20 + 1] * 1.5f, 1e-3f, "every letter stands on the same pixel row");
            }
            assertEquals(12.75f, quads.vertices(0)[20], "the measured line keeps its fractional pen");
        } finally {
            Gdx.graphics = previous;
        }
    }
}
