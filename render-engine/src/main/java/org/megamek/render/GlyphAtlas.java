/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.ByteBuffer;
import java.text.Bidi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Single-owner, top-down R8 coverage for single-line text. Only new runs and glyphs use Java2D. */
public final class GlyphAtlas {
    public static final int SIZE = 2048;
    /** Both UV coordinates of the opaque texel reserved for solid quads. */
    public static final float WHITE = .5f / SIZE;
    private static final int GUTTER = 2;
    private static final int RUN_LIMIT = 1024;
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);

    @FunctionalInterface
    public interface Sink {
        void quad(float x, float y, float width, float height, float u0, float v0, float u1, float v1, int argb);
    }

    /** Retire any quads referencing this atlas before resetting it and rebuilding the visible runs. */
    public static final class Full extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        private Full() { super("Glyph atlas is full"); }
    }

    private record Text(Font font, String value, float border) { }
    private record Key(Font font, int code, float border) { }
    private record Glyph(int x, int y, int w, int h, float u0, float v0, float u1, float v1) { }
    private record Placed(float x, float y, Glyph glyph) { }

    /** Reusable positions in the supplied font's pixels. Positive y runs down from the baseline. */
    public final class Run {
        private final Placed[] glyphs;
        private final float width, ascent, descent;
        private final long created = revision;

        private Run(Text text, float width, Placed[] glyphs) {
            this.glyphs = glyphs;
            this.width = width;
            var metrics = text.font.getLineMetrics(text.value, CONTEXT);
            ascent = metrics.getAscent();
            descent = metrics.getDescent();
        }

        /** Logical advance, including spaces. A border never changes the text's layout. */
        public float width() { return width; }
        public float ascent() { return ascent; }
        public float descent() { return descent; }

        public void draw(float left, float baseline, float scale, int argb, Sink sink) {
            if (created < resetAt) { throw new IllegalStateException("Glyph atlas has been reset"); }
            for (var placed : glyphs) {
                var g = placed.glyph;
                sink.quad(left + placed.x * scale, baseline + placed.y * scale, g.w * scale, g.h * scale,
                      g.u0, g.v0, g.u1, g.v1, argb);
            }
        }
    }

    private final LinkedHashMap<Text, Run> runs = new LinkedHashMap<>(128, .75f, true);
    private final Map<Key, Glyph> glyphs = new HashMap<>();
    private final ByteBuffer mask = ByteBuffer.allocateDirect(SIZE * SIZE);
    private long revision, resetAt;
    private int x, y, rows;

    public GlyphAtlas() { reset(); }

    /** A borrowed direct view. When the revision changes, upload the first rows() * SIZE bytes. */
    public ByteBuffer mask() { return mask.asReadOnlyBuffer(); }
    public long revision() { return revision; }
    public int rows() { return rows; }

    /** Invalidate all previous runs and UVs, retaining the allocation and the white texel. */
    public void reset() {
        runs.clear();
        glyphs.clear();
        for (int i = 0; i < rows * SIZE; i += Long.BYTES) { mask.putLong(i, 0); }
        mask.put(0, (byte) 255);
        x = y = GUTTER;
        rows = 1;
        resetAt = ++revision;
    }

    public Run layout(Font font, String text) { return layout(font, text, 0); }

    /** For an outline, draw the bordered silhouette first and the regular run over it at the same origin. */
    public Run layout(Font font, String text, float borderPixels) {
        if (borderPixels < 0 || !Float.isFinite(borderPixels)) { throw new IllegalArgumentException("Invalid border"); }
        var run = runs.computeIfAbsent(new Text(font, text, borderPixels), this::shape);
        // Changing captions may never repeat. Eviction leaves already laid-out labels and their UVs valid.
        if (runs.size() > RUN_LIMIT) { runs.pollFirstEntry(); }
        return run;
    }

    private Run shape(Text text) {
        if (text.value.isEmpty()) { return new Run(text, 0, new Placed[0]); }
        char[] chars = text.value.toCharArray();
        var placed = new ArrayList<Placed>(chars.length);
        float advance = 0;
        var bidi = new Bidi(text.value, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT);
        int count = bidi.getRunCount();
        var order = new Integer[count];
        var levels = new byte[count];
        for (int i = 0; i < count; i++) {
            order[i] = i;
            levels[i] = (byte) bidi.getRunLevel(i);
        }
        if (count > 1) { Bidi.reorderVisually(levels, 0, order, 0, count); }
        for (int run : order) {
            int flags = (levels[run] & 1) == 0 ? Font.LAYOUT_LEFT_TO_RIGHT : Font.LAYOUT_RIGHT_TO_LEFT;
            var vector = text.font.layoutGlyphVector(CONTEXT, chars, bidi.getRunStart(run),
                  bidi.getRunLimit(run), flags);
            int n = vector.getNumGlyphs();
            float[] positions = vector.getGlyphPositions(0, n + 1, null);
            for (int i = 0; i < n; i++) {
                float dx = positions[2 * i], dy = positions[2 * i + 1];
                var key = new Key(text.font, vector.getGlyphCode(i), text.border);
                var glyph = glyphs.get(key);
                if (glyph == null) {
                    glyph = raster(vector.getGlyphOutline(i, -dx, -dy), text.border);
                    glyphs.put(key, glyph);
                }
                if (glyph.w > 0) { placed.add(new Placed(advance + dx + glyph.x, dy + glyph.y, glyph)); }
            }
            advance += positions[2 * n];
        }
        return new Run(text, advance, placed.toArray(Placed[]::new));
    }

    private Glyph raster(Shape shape, float border) {
        var box = shape.getBounds();
        if (box.isEmpty()) { return new Glyph(0, 0, 0, 0, 0, 0, 0, 0); }
        if (border >= SIZE / 2) { throw new Full(); }
        int padding = (int) Math.ceil(border);
        box.grow(padding, padding);
        int w = box.width, h = box.height;
        if (w > SIZE - 2 * GUTTER || h > SIZE - 2 * GUTTER) { throw new Full(); }
        if (x + w + GUTTER > SIZE) {
            x = GUTTER;
            y = rows + GUTTER;
        }
        if (y + h + GUTTER > SIZE) { throw new Full(); }

        var image = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        var ink = image.createGraphics();
        try {
            ink.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            ink.setColor(Color.WHITE);
            ink.translate(-box.x, -box.y);
            if (border > 0) {
                ink.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                ink.setStroke(new BasicStroke(2 * border, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                ink.draw(shape);
            }
            ink.fill(shape);
        } finally {
            ink.dispose();
        }
        byte[] bytes = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < h; i++) { mask.put((y + i) * SIZE + x, bytes, i * w, w); }
        var result = new Glyph(box.x, box.y, w, h, (float) x / SIZE, (float) y / SIZE,
              (float) (x + w) / SIZE, (float) (y + h) / SIZE);
        x += w + 2 * GUTTER;
        rows = Math.max(rows, y + h + GUTTER);
        revision++;
        return result;
    }
}
