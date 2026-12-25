/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.ByteBuffer;
import java.text.AttributedString;
import java.text.Bidi;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Single-owner, top-down R8 coverage for single-line text. Only new runs and glyphs use Java2D. */
public final class GlyphAtlas {
    public static final int SIZE = 2048;
    /** Both UV coordinates of the opaque texel reserved for solid quads. */
    public static final float WHITE = .5f / SIZE;
    /** The smallest level still has one clear texel on either side of every glyph. */
    public static final int LEVELS = 4;
    private static final int GUTTER = 1 << (LEVELS - 1);
    private static final int RUN_LIMIT = 1024;
    /** Measurements and glyph outlines share fractional, antialiased metrics in unscaled pixel coordinates. */
    public static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);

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
            if (resetSince(created)) { throw new IllegalStateException("Glyph atlas has been reset"); }
            for (var placed : glyphs) {
                var g = placed.glyph;
                sink.quad(left + placed.x * scale, baseline + placed.y * scale, g.w * scale, g.h * scale,
                      g.u0, g.v0, g.u1, g.v1, argb);
            }
        }
    }

    /** A physical face and its size relative to the primary font. */
    public record Face(Font font, float scale) {
        public Font at(float pixels) {
            float size = scale == 1 ? pixels : Math.max(1, Math.round(pixels * scale));
            return size == font.getSize2D() ? font : font.deriveFont(size);
        }
    }

    /** Only substitute a lookalike when no shipped face can render the original grapheme. */
    public record Fallbacks(List<Face> faces, Map<Character, Character> lookalikes) {
        private Face supporting(char[] text, int start, int end) {
            for (Face face : faces) {
                if (face.font.canDisplayUpTo(text, start, end) < 0) { return face; }
            }
            return null;
        }

        /** For a gap in the primary font, return the face and write any replacement into the layout buffer. */
        public Face resolve(Font primary, char[] text, int start, int end) {
            Face face = supporting(text, start, end);
            if (face != null || end != start + 1) { return face; }
            Character alias = lookalikes.get(text[start]);
            if (alias == null) { return null; }
            text[start] = alias;
            return primary.canDisplay(alias) ? new Face(primary, 1) : supporting(text, start, end);
        }
    }

    private final Fallbacks fallbacks;
    private final LinkedHashMap<Text, Run> runs = new LinkedHashMap<>(128, .75f, true);
    private final Map<Key, Glyph> glyphs = new HashMap<>();
    private final ByteBuffer[] masks = new ByteBuffer[LEVELS];
    private long revision, resetAt;
    private int x, y, rows;

    public GlyphAtlas() { this(null); }

    public GlyphAtlas(Fallbacks fallbacks) {
        this.fallbacks = fallbacks;
        for (int i = 0; i < LEVELS; i++) { masks[i] = ByteBuffer.allocateDirect((SIZE >> i) * (SIZE >> i)); }
        reset();
    }

    /** A borrowed direct view of the populated rows, including the filter margins. */
    public ByteBuffer mask(int level) {
        return masks[level].asReadOnlyBuffer().limit(rows(level) * (SIZE >> level));
    }

    public ByteBuffer mask() { return mask(0); }
    public int rows(int level) { return (rows + (1 << level) - 1) >> level; }
    public long revision() { return revision; }
    public int rows() { return rows; }

    /**
     * Rows before this one stay immutable until reset. New glyphs can still be shorter than the tallest glyph
     * on the open shelf. On an empty atlas only the first row, containing the white texel, has been initialized.
     */
    public int appendRow() { return Math.min(y, rows); }

    public boolean resetSince(long previous) { return previous < resetAt; }

    /** Invalidate all previous runs and UVs, retaining the allocation and the white texel. */
    public void reset() {
        runs.clear();
        glyphs.clear();
        for (int i = 0; i < LEVELS; i++) {
            int used = rows(i) * (SIZE >> i);
            for (int p = 0; p < used; p += Long.BYTES) { masks[i].putLong(p, 0); }
        }
        masks[0].put(0, (byte) 255);
        x = y = GUTTER;
        rows = 1;
        resetAt = ++revision;
    }

    /** Wrap one paragraph without rasterizing it. A scrolling view can shape just its visible lines. */
    public List<String> wrap(Font font, String text, float width) {
        if (text.isEmpty()) { return List.of(text); }
        char[] chars = text.toCharArray();
        var faces = substitutes(font, text, chars);
        if (faces == null && font.getStringBounds(text, CONTEXT).getWidth() <= width) { return List.of(text); }
        var value = new AttributedString(faces == null ? text : new String(chars));
        value.addAttribute(TextAttribute.FONT, font);
        if (faces != null) {
            for (int start = 0, end; start < chars.length; start = end) {
                end = start + 1;
                while (end < chars.length && faces[end] == faces[start]) { end++; }
                if (faces[start] != null) {
                    value.addAttribute(TextAttribute.FONT, faces[start].at(font.getSize2D()), start, end);
                }
            }
        }
        var measure = new LineBreakMeasurer(value.getIterator(), CONTEXT);
        var characters = BreakIterator.getCharacterInstance(Locale.ROOT);
        characters.setText(text);
        var lines = new ArrayList<String>();
        while (measure.getPosition() < text.length()) {
            int start = measure.getPosition();
            int end = measure.nextOffset(Math.max(1, width));
            // A very narrow column can fit less than a code point. Never split a grapheme between two runs.
            if (!characters.isBoundary(end)) { end = characters.preceding(end); }
            if (end <= start) { end = characters.following(start); }
            lines.add(text.substring(start, end).stripTrailing());
            measure.setPosition(end);
        }
        return lines;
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

    /** Keep each grapheme, including its combining marks, in one face. Null entries use the primary font. */
    private Face[] substitutes(Font font, String value, char[] chars) {
        if (fallbacks == null || font.canDisplayUpTo(chars, 0, chars.length) < 0) { return null; }
        var faces = new Face[chars.length];
        var breaks = BreakIterator.getCharacterInstance(Locale.ROOT);
        breaks.setText(value);
        for (int start = 0, end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
            if (font.canDisplayUpTo(chars, start, end) < 0) { continue; }
            Face face = fallbacks.resolve(font, chars, start, end);
            if (face == null && end == start + 1) {
                chars[start] = '?';
            } else if (face != null && face.font != font) {
                Arrays.fill(faces, start, end, face);
            }
        }
        return faces;
    }

    private Run shape(Text text) {
        if (text.value.isEmpty()) { return new Run(text, 0, new Placed[0]); }
        char[] chars = text.value.toCharArray();
        var faces = substitutes(text.font, text.value, chars);
        var placed = new ArrayList<Placed>(chars.length);
        float advance = 0;
        var bidi = new Bidi(chars, 0, null, 0, chars.length, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT);
        int count = bidi.getRunCount();
        var order = new Integer[count];
        var levels = new byte[count];
        for (int i = 0; i < count; i++) {
            order[i] = i;
            levels[i] = (byte) bidi.getRunLevel(i);
        }
        if (count > 1) { Bidi.reorderVisually(levels, 0, order, 0, count); }
        for (int run : order) {
            int start = bidi.getRunStart(run), limit = bidi.getRunLimit(run);
            boolean rtl = (levels[run] & 1) != 0;
            int flags = rtl ? Font.LAYOUT_RIGHT_TO_LEFT : Font.LAYOUT_LEFT_TO_RIGHT;
            // Shape contiguous spans in visual order, keeping the full line as context.
            while (start < limit) {
                int from = start, to = limit;
                var font = text.font;
                if (faces != null) {
                    if (rtl) {
                        from = limit - 1;
                        while (from > start && faces[from - 1] == faces[from]) { from--; }
                    } else {
                        to = start + 1;
                        while (to < limit && faces[to] == faces[start]) { to++; }
                    }
                    if (faces[from] != null) { font = faces[from].at(font.getSize2D()); }
                }
                var vector = font.layoutGlyphVector(CONTEXT, chars, from, to, flags);
                int n = vector.getNumGlyphs();
                float[] positions = vector.getGlyphPositions(0, n + 1, null);
                for (int i = 0; i < n; i++) {
                    float dx = positions[2 * i], dy = positions[2 * i + 1];
                    var key = new Key(font, vector.getGlyphCode(i), text.border);
                    var glyph = glyphs.get(key);
                    if (glyph == null) {
                        glyph = raster(vector.getGlyphOutline(i, -dx, -dy), text.border);
                        glyphs.put(key, glyph);
                    }
                    if (glyph.w > 0) { placed.add(new Placed(advance + dx + glyph.x, dy + glyph.y, glyph)); }
                }
                advance += positions[2 * n];
                if (rtl) { limit = from; } else { start = to; }
            }
        }
        return new Run(text, advance, placed.toArray(Placed[]::new));
    }

    private Glyph raster(Shape shape, float border) {
        var box = shape.getBounds();
        if (box.isEmpty()) { return new Glyph(0, 0, 0, 0, 0, 0, 0, 0); }
        if (border >= SIZE / 2) { throw new Full(); }
        // Preserve partially covered pixels just outside the ink when a projected label is small.
        int padding = (int) Math.ceil(border) + GUTTER / 2;
        box.grow(padding, padding);
        int w = box.width, h = box.height;
        if (w > SIZE - 2 * GUTTER || h > SIZE - 2 * GUTTER) { throw new Full(); }
        if (x + w + GUTTER > SIZE) {
            x = GUTTER;
            y = rows + GUTTER;
        }
        if (y + h + GUTTER > SIZE) { throw new Full(); }

        var bytes = coverage(shape, box, border);
        for (int i = 0; i < h; i++) { masks[0].put((y + i) * SIZE + x, bytes, i * w, w); }
        for (int i = 1; i < LEVELS; i++) { reduce(i, w, h); }
        var result = new Glyph(box.x, box.y, w, h, (float) x / SIZE, (float) y / SIZE,
              (float) (x + w) / SIZE, (float) (y + h) / SIZE);
        x += w + 2 * GUTTER;
        rows = Math.max(rows, y + h + GUTTER);
        revision++;
        return result;
    }

    /** A single unshaped symbol for an icon sheet or a bitmap font. Use layout for complete strings. */
    public static GlyphVector symbol(Font font, int codePoint) {
        char[] chars = Character.toChars(codePoint);
        return font.layoutGlyphVector(CONTEXT, chars, 0, chars.length, Font.LAYOUT_LEFT_TO_RIGHT);
    }

    /** Top-down, one byte per pixel. The caller chooses the margins around the baseline-relative outline. */
    public static byte[] coverage(Shape shape, Rectangle box, float border) {
        var image = new BufferedImage(box.width, box.height, BufferedImage.TYPE_BYTE_GRAY);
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
        return ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
    }

    /** Filter only the new glyph. The gutters isolate its footprint even for an unaligned origin. */
    private void reduce(int level, int w, int h) {
        ByteBuffer src = masks[level - 1], dst = masks[level];
        int pitch = SIZE >> level, stride = 2 * pitch;
        for (int row = y >> level; row <= (y + h - 1) >> level; row++) {
            for (int col = x >> level; col <= (x + w - 1) >> level; col++) {
                int p = 2 * (row * stride + col);
                int sum = (src.get(p) & 255) + (src.get(p + 1) & 255)
                      + (src.get(p + stride) & 255) + (src.get(p + stride + 1) & 255);
                dst.put(row * pitch + col, (byte) ((sum + 2) / 4));
            }
        }
    }
}
