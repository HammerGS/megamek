/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Matrix4;
import megamek.client.ui.widgets.UiFont.Ink;

/**
 * Glyphs grouped by atlas page. World labels put these same textured quads in their static meshes.
 * The HUD snaps the submitted copy to screen pixels, leaving the measured geometry untouched.
 */
public final class GlyphQuads {
    private static final int QUAD = 20;

    private static final class Page {
        float[] vertices = new float[16 * QUAD];
        int size;

        void append(Ink ink, float origin, float pen, float baseline, float scale, float color) {
            if (size + QUAD > vertices.length) {
                vertices = Arrays.copyOf(vertices, vertices.length * 2);
            }
            float x = origin + (pen + ink.left() * scale);
            float y = baseline + ink.bottom() * scale;
            float right = x + ink.width() * scale;
            float top = y + ink.height() * scale;
            vertex(x, y, color, ink.u(), ink.v());
            vertex(x, top, color, ink.u(), ink.v2());
            vertex(right, top, color, ink.u2(), ink.v2());
            vertex(right, y, color, ink.u2(), ink.v());
        }

        private void vertex(float x, float y, float color, float u, float v) {
            vertices[size++] = x;
            vertices[size++] = y;
            vertices[size++] = color;
            vertices[size++] = u;
            vertices[size++] = v;
        }
    }

    private final UiFont font;
    private final List<Page> pages = new ArrayList<>();
    private final Matrix4 combined = new Matrix4();
    private float[] snapped = new float[0];

    public GlyphQuads(UiFont font) {
        this.font = font;
    }

    public int pageCount() { return pages.size(); }
    public int floatCount(int page) { return pages.get(page).size; }
    public float[] vertices(int page) { return pages.get(page).vertices; }

    public void clear() {
        for (var page : pages) {
            page.size = 0;
        }
    }

    /** Position the top of the capitals at y, in stage coordinates. */
    public void add(TextLayout layout, float x, float y, Color color) {
        float packed = color.toFloatBits();
        float scale = layout.scale();
        // A retained line can outlive the atlas it was measured against. Metrics are stable across a scale swap.
        boolean remap = layout.revision != font.revision();
        for (var line : layout.lines()) {
            // Accumulate in local coordinates so moving a label cannot change its letter spacing.
            float pen = line.x() - line.glyphs().getFirst().left() * scale;
            float baseline = y + line.y() - font.cap * scale;
            for (int i = 0; i < line.glyphs().size(); i++) {
                var glyph = line.glyphs().get(i);
                Ink ink = (remap ? font.glyph(glyph.codePoint()) : glyph).ink();
                if (ink != null) {
                    while (pages.size() <= ink.page()) {
                        pages.add(new Page());
                    }
                    pages.get(ink.page()).append(ink, x, pen, baseline, scale, packed);
                }
                pen += line.step(i) * scale;
            }
        }
    }

    public void draw(Batch batch) {
        float raster = font.rasterScale();
        if (raster > 0) {
            combined.set(batch.getProjectionMatrix()).mul(batch.getTransformMatrix());
            // Screen-aligned snapping would distort a rotated or mirrored label.
            if (combined.val[Matrix4.M00] <= 0 || combined.val[Matrix4.M11] <= 0
                  || combined.val[Matrix4.M01] != 0 || combined.val[Matrix4.M10] != 0) {
                raster = 0;
            }
        }
        var textures = font.textures();
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.get(i);
            if (page.size > 0) {
                var texture = textures.get(i);
                float[] data = raster == 0 ? page.vertices : snap(page, raster, texture.getWidth(), texture.getHeight());
                batch.draw(texture, data, 0, page.size);
            }
        }
    }

    private float[] snap(Page page, float raster, int textureWidth, int textureHeight) {
        float halfWidth = Gdx.graphics.getBackBufferWidth() / 2f;
        float halfHeight = Gdx.graphics.getBackBufferHeight() / 2f;
        float ax = combined.val[Matrix4.M00] * halfWidth;
        float ay = combined.val[Matrix4.M11] * halfHeight;
        float bx = (combined.val[Matrix4.M03] + 1) * halfWidth;
        float by = (combined.val[Matrix4.M13] + 1) * halfHeight;
        float[] from = page.vertices;
        if (snapped.length < page.size) {
            snapped = new float[from.length];
        }
        System.arraycopy(from, 0, snapped, 0, page.size);
        for (int i = 0; i < page.size; i += QUAD) {
            float width = Math.round((from[i + 13] - from[i + 3]) * textureWidth) / raster;
            float height = Math.round((from[i + 4] - from[i + 9]) * textureHeight) / raster;
            float x = (Math.round(from[i] * ax + bx) - bx) / ax;
            float y = (Math.round(from[i + 1] * ay + by) - by) / ay;
            snapped[i] = snapped[i + 5] = x;
            snapped[i + 1] = snapped[i + 16] = y;
            snapped[i + 10] = snapped[i + 15] = x + width;
            snapped[i + 6] = snapped[i + 11] = y + height;
        }
        return snapped;
    }
}
