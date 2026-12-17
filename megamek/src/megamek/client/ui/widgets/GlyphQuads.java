/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import megamek.client.ui.widgets.UiFont.Glyph;
import megamek.client.ui.widgets.UiFont.Ink;

/**
 * Glyphs grouped by atlas page. World labels put the quads as measured in their static meshes. The HUD submits
 * quads placed on screen pixels instead. Each kind is built only when it is asked for.
 */
public final class GlyphQuads {
    private static final int QUAD = Batch.QUAD;
    /** A glyph as measured: its line's origin, its pen from there, its baseline, packed colour and layout scale. */
    private static final int PEN = 5;

    private static final class Page {
        float[] vertices = new float[0];
        int size;
        float[] placed = new float[0];
        int placedSize;

        void append(Ink ink, float origin, float pen, float baseline, float scale, float color) {
            if (size + QUAD > vertices.length) {
                vertices = Arrays.copyOf(vertices, Math.max(16 * QUAD, vertices.length * 2));
            }
            size = quad(vertices, size, ink, origin, pen, baseline, scale, color);
        }

        void place(Ink ink, float pen, float baseline, float scale, float color) {
            if (placedSize + QUAD > placed.length) {
                placed = Arrays.copyOf(placed, Math.max(16 * QUAD, placed.length * 2));
            }
            placedSize = quad(placed, placedSize, ink, pen, 0, baseline, scale, color);
        }

        /** The pen stays relative to the line's origin, so moving a label cannot change its letter spacing. */
        private static int quad(float[] out, int at, Ink ink, float origin, float pen, float baseline, float scale,
              float color) {
            float x = origin + (pen + ink.left() * scale);
            float y = baseline + ink.bottom() * scale;
            float right = x + ink.width() * scale;
            float top = y + ink.height() * scale;
            at = vertex(out, at, x, y, color, ink.u(), ink.v());
            at = vertex(out, at, x, top, color, ink.u(), ink.v2());
            at = vertex(out, at, right, top, color, ink.u2(), ink.v2());
            return vertex(out, at, right, y, color, ink.u2(), ink.v());
        }

        private static int vertex(float[] out, int at, float x, float y, float color, float u, float v) {
            out[at++] = x;
            out[at++] = y;
            out[at++] = color;
            out[at++] = u;
            out[at++] = v;
            return at;
        }
    }

    private final UiFont font;
    private final List<Page> pages = new ArrayList<>();
    private final Matrix4 combined = new Matrix4();
    // Each inked glyph as measured. The screen decides which of its masks to draw.
    private Glyph[] glyphs = new Glyph[16];
    private float[] pens = new float[16 * PEN];
    private int count;
    private float units;
    private boolean measured = true;

    public GlyphQuads(UiFont font) {
        this.font = font;
    }

    public int pageCount() { return pages.size(); }
    public int floatCount(int page) { return measured().get(page).size; }
    public float[] vertices(int page) { return measured().get(page).vertices; }

    public void clear() {
        for (var page : pages) {
            page.size = 0;
        }
        count = 0;
        measured = true;
    }

    /** The quads where the layout measured them. */
    private List<Page> measured() {
        if (!measured) {
            measured = true;
            for (var page : pages) {
                page.size = 0;
            }
            for (int i = 0, at = 0; i < count; i++, at += PEN) {
                Ink ink = glyphs[i].ink();
                pages.get(ink.page()).append(ink, pens[at], pens[at + 1], pens[at + 2], pens[at + 4], pens[at + 3]);
            }
        }
        return pages;
    }

    private Page page(int index) {
        while (pages.size() <= index) {
            pages.add(new Page());
        }
        return pages.get(index);
    }

    /** Position the top of the capitals at y, in stage coordinates. */
    public void add(TextLayout layout, float x, float y, Color color) {
        float packed = color.toFloatBits();
        float scale = layout.scale();
        // Masks match the screen only at the face's own size. A mix of sizes draws as measured.
        units = count == 0 || units == scale ? scale : Float.NaN;
        // A retained line can outlive the atlas it was measured against. Metrics are stable across a scale swap.
        boolean remap = layout.revision != font.revision();
        for (var line : layout.lines()) {
            float pen = line.x() - line.glyphs().getFirst().left() * scale;
            float baseline = y + line.y() - font.cap * scale;
            for (int i = 0; i < line.glyphs().size(); i++) {
                Glyph glyph = line.glyphs().get(i);
                if (remap) {
                    glyph = font.glyph(glyph.codePoint());
                }
                Ink ink = glyph.ink();
                if (ink != null) {
                    page(ink.page());
                    if (count == glyphs.length) {
                        glyphs = Arrays.copyOf(glyphs, count * 2);
                        pens = Arrays.copyOf(pens, count * 2 * PEN);
                    }
                    glyphs[count] = glyph;
                    int at = count * PEN;
                    pens[at] = x;
                    pens[at + 1] = pen;
                    pens[at + 2] = baseline;
                    pens[at + 3] = packed;
                    pens[at + 4] = scale;
                    count++;
                    measured = false;
                }
                pen += line.step(i) * scale;
            }
        }
    }

    public void draw(Batch batch) {
        boolean placed = font.rasterScale() > 0 && units == font.scale();
        if (placed) {
            combined.set(batch.getProjectionMatrix()).mul(batch.getTransformMatrix());
            // Screen-aligned placement would distort a rotated or mirrored label.
            placed = combined.val[Matrix4.M00] > 0 && combined.val[Matrix4.M11] > 0
                  && combined.val[Matrix4.M01] == 0 && combined.val[Matrix4.M10] == 0;
        }
        if (placed) {
            place(batch.width() / 2f, batch.height() / 2f);
        }
        if (!placed) {
            measured();
        }
        // A mask made while placing has to reach its page before the page is drawn.
        var textures = font.textures();
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.get(i);
            int size = placed ? page.placedSize : page.size;
            if (size > 0) {
                batch.draw(textures.get(i), placed ? page.placed : page.vertices, 0, size);
            }
        }
    }

    /**
     * Whole pixels for the baseline of a line, and for each letter the mask drawn nearest to its measured pen.
     * Rounding every letter to a pixel of its own would open and close the gaps between equal pairs.
     */
    private void place(float halfWidth, float halfHeight) {
        float ax = combined.val[Matrix4.M00] * halfWidth;
        float ay = combined.val[Matrix4.M11] * halfHeight;
        float bx = (combined.val[Matrix4.M03] + 1) * halfWidth;
        float by = (combined.val[Matrix4.M13] + 1) * halfHeight;
        for (var page : pages) {
            page.placedSize = 0;
        }
        for (int i = 0, at = 0; i < count; i++, at += PEN) {
            int steps = Math.round(((pens[at] + pens[at + 1]) * ax + bx) * UiFont.PHASES);
            int pixel = Math.floorDiv(steps, UiFont.PHASES);
            Ink ink = font.ink(glyphs[i], steps - pixel * UiFont.PHASES);
            float baseline = (Math.round(pens[at + 2] * ay + by) - by) / ay;
            page(ink.page()).place(ink, (pixel - bx) / ax, baseline, units, pens[at + 3]);
        }
    }
}
