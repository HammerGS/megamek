/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class GlyphAtlasTest {
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 60);

    private record Quad(float x, float y, float width, float height, float u0, float v0, float u1, float v1, int argb) { }

    private static List<Quad> quads(GlyphAtlas.Run run, float left, float baseline, float scale, int color) {
        var result = new ArrayList<Quad>();
        run.draw(left, baseline, scale, color, (x, y, w, h, u0, v0, u1, v1, argb) ->
              result.add(new Quad(x, y, w, h, u0, v0, u1, v1, argb)));
        return result;
    }

    @Test
    void aNarrowColumnKeepsCombiningMarksAndSupplementaryCharactersTogether() {
        var atlas = new GlyphAtlas();
        assertEquals(List.of("A\u0301", "\ud83d\ude80", "B"), atlas.wrap(FONT, "A\u0301\ud83d\ude80B", 1));
        assertEquals(List.of(""), atlas.wrap(FONT, "", 1));
    }

    @Test
    void shapedRunsKeepSpacingAndBaselineWhenScaledAndReuseGlyphsAcrossCaptions() {
        var atlas = new GlyphAtlas();
        var text = " A A ";
        var run = atlas.layout(FONT, text);
        var reference = new TextLayout(text, FONT, new FontRenderContext(null, true, true));
        assertEquals(reference.getAdvance(), run.width(), .001f);
        var original = quads(run, 0, 0, 1, -1);
        assertEquals(2, original.size());
        assertTrue(original.getFirst().x > 0 && original.getFirst().y < 0);
        long revision = atlas.revision();
        assertSame(run, atlas.layout(FONT, text));
        var scaled = quads(run, 13, 42, .25f, 0x99abcdef);
        for (int i = 0; i < original.size(); i++) {
            var q = original.get(i);
            assertEquals(new Quad(13 + q.x / 4, 42 + q.y / 4, q.width / 4, q.height / 4,
                  q.u0, q.v0, q.u1, q.v1, 0x99abcdef), scaled.get(i));
        }
        var single = quads(atlas.layout(FONT, "A"), 0, 0, 1, -1).getFirst();
        assertEquals(revision, atlas.revision());
        // In an RTL paragraph the trailing Latin letter is at the visual left.
        var mixed = quads(atlas.layout(FONT, "\u05d0\u05d1 A"), 0, 0, 1, -1);
        assertEquals(single, mixed.getFirst());
    }

    @Test
    void missingSymbolsAndCombiningMarksUseSizedFallbackInVisualOrder() {
        // Simulate gaps without relying on the fonts installed on the build machine.
        var primary = new Font(Font.SANS_SERIF, Font.PLAIN, 60) {
            @Override
            public int canDisplayUpTo(char[] text, int start, int limit) {
                for (int i = start; i < limit; i++) {
                    if (text[i] == '!' || text[i] == '\u0301') { return i; }
                }
                return -1;
            }
        };
        var face = new Font(Font.SERIF, Font.PLAIN, 10);
        var atlas = new GlyphAtlas(new GlyphAtlas.Fallbacks(List.of(new GlyphAtlas.Face(face, 1)), Map.of('!', '?')));
        var sized = face.deriveFont(primary.getSize2D());
        var expected = quads(atlas.layout(sized, "!"), 0, 0, 1, -1);
        var rtl = atlas.layout(primary, "\u05d0!");
        assertEquals(expected.getFirst(), quads(rtl, 0, 0, 1, -1).getFirst());
        assertSame(rtl, atlas.layout(primary, "\u05d0!"));

        var accent = "e\u0301";
        var reference = atlas.layout(sized, accent);
        var actual = atlas.layout(primary, accent);
        assertEquals(reference.width(), actual.width());
        assertEquals(quads(reference, 0, 0, 1, -1), quads(actual, 0, 0, 1, -1));
    }

    @Test
    void shortcutsUseTheSameSubstitutesForShapingAndWrapping() {
        var atlas = new GlyphAtlas(new GlyphAtlas.Fallbacks(List.of(), Map.of('\uFFFF', 'i')));
        String missing = "\uFFFF\uFFFF\uFFFF\uFFFF \uFFFE";
        var actual = atlas.layout(FONT, missing);
        var reference = atlas.layout(FONT, "iiii ?");
        assertEquals(reference.width(), actual.width());
        assertEquals(quads(reference, 0, 0, 1, -1), quads(actual, 0, 0, 1, -1));
        assertEquals(List.of(missing), atlas.wrap(FONT, missing, reference.width() + 1));
        assertEquals(List.of("\uFFFF\uFFFF\uFFFF\uFFFF", "\uFFFE"), atlas.wrap(FONT, missing,
              atlas.layout(FONT, "iiii ").width() + 1));
    }

    @Test
    void coverageIsAntialiasedWithTransparentGuttersAndAnOpaqueSolidTexel() {
        var atlas = new GlyphAtlas();
        var fill = atlas.layout(FONT, "O");
        var ring = atlas.layout(FONT, "O", 3);
        assertEquals(fill.width(), ring.width());
        var normal = quads(fill, 0, 0, 1, -1).getFirst();
        var outline = quads(ring, 0, 0, 1, -1).getFirst();
        assertTrue(outline.x < normal.x && outline.y < normal.y);
        assertTrue(coverage(atlas, outline) > coverage(atlas, normal));

        var mask = atlas.mask();
        assertTrue(mask.isDirect() && mask.isReadOnly());
        int solid = (int) (GlyphAtlas.WHITE * GlyphAtlas.SIZE);
        assertEquals(255, Byte.toUnsignedInt(mask.get(solid * GlyphAtlas.SIZE + solid)));
    }

    private static int coverage(GlyphAtlas atlas, Quad q) {
        int size = GlyphAtlas.SIZE;
        int left = (int) (q.u0 * size), right = (int) (q.u1 * size);
        int top = (int) (q.v0 * size), bottom = (int) (q.v1 * size);
        var mask = atlas.mask().limit(atlas.rows() * size);
        boolean partial = false;
        int total = 0;
        for (int y = top - 1; y <= bottom; y++) {
            for (int x = left - 1; x <= right; x++) {
                int ink = Byte.toUnsignedInt(mask.get(y * size + x));
                if (x < left || x == right || y < top || y == bottom) { assertEquals(0, ink); }
                partial |= ink > 0 && ink < 255;
                total += ink;
            }
        }
        assertTrue(partial);
        return total;
    }

    @Test
    void reducingAndRepackingPreservesInkCoverage() {
        var atlas = new GlyphAtlas();
        for (String text : List.of("MW 028", "14")) {
            atlas.layout(FONT, text);
            long full = ink(atlas.mask(0)) - 255;
            for (int level = 1; level < GlyphAtlas.LEVELS; level++) {
                long reduced = ink(atlas.mask(level)) << (2 * level);
                assertEquals(full, reduced, full * .025, "Coverage at mip " + level);
            }
            atlas.reset();
        }
    }

    private static long ink(ByteBuffer pixels) {
        long sum = 0;
        while (pixels.hasRemaining()) { sum += Byte.toUnsignedInt(pixels.get()); }
        return sum;
    }

    @Test
    void appendingMixedGlyphsPreservesClosedShelvesAtEveryMip() {
        var atlas = new GlyphAtlas();
        assertTrue(atlas.resetSince(-1));
        assertEquals(1, atlas.appendRow());
        var copies = new ByteBuffer[GlyphAtlas.LEVELS];
        for (int level = 0; level < copies.length; level++) {
            int side = GlyphAtlas.SIZE >> level;
            copies[level] = ByteBuffer.allocate(side * side);
            copies[level].put(0, atlas.mask(level), 0, side);
        }
        for (int size : new int[] { 60, 23, 85, 11, 48 }) {
            long revision = atlas.revision();
            int firstRow = atlas.appendRow();
            atlas.layout(FONT.deriveFont((float) size), "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklm");
            assertTrue(atlas.revision() > revision);
            assertFalse(atlas.resetSince(revision));
            for (int level = 0; level < copies.length; level++) {
                var mip = atlas.mask(level);
                int offset = (firstRow >> level) * (GlyphAtlas.SIZE >> level);
                copies[level].put(offset, mip, offset, mip.remaining() - offset);
                assertEquals(mip, copies[level].slice(0, mip.remaining()), "Every edited mip texel must be copied");
            }
        }
        long revision = atlas.revision();
        assertTrue(atlas.appendRow() > 100);
        atlas.reset();
        atlas.layout(FONT, "new");
        assertTrue(atlas.resetSince(revision));
    }

    @Test
    void captionEvictionKeepsBorrowedRunsValidButResetInvalidatesTheirUvs() {
        var atlas = new GlyphAtlas();
        var held = atlas.layout(FONT, "0");
        var original = quads(held, 0, 0, 1, -1);
        for (int i = 1; i <= 2048; i++) { atlas.layout(FONT, Integer.toString(i)); }
        long revision = atlas.revision();
        assertNotSame(held, atlas.layout(FONT, "0"));
        assertEquals(original, quads(held, 0, 0, 1, -1));
        assertEquals(revision, atlas.revision());

        // Two masks wider and taller than half the texture cannot fit side by side or on separate shelves.
        atlas.layout(FONT, "M", GlyphAtlas.SIZE / 4f);
        assertThrows(GlyphAtlas.Full.class, () -> atlas.layout(FONT, "W", GlyphAtlas.SIZE / 4f));
        revision = atlas.revision();
        atlas.reset();
        assertTrue(atlas.revision() > revision);
        assertEquals(1, atlas.rows());
        assertThrows(IllegalStateException.class, () -> quads(held, 0, 0, 1, -1));
        assertEquals(original, quads(atlas.layout(FONT, "0"), 0, 0, 1, -1));
    }
}
