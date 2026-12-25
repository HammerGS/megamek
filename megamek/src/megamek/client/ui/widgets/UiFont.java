/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.megamek.render.math.Color;

/**
 * An atlas face with fixed layout metrics. Advances and bearings use the face's measurement units.
 * The HUD measures at four times the logical size, even when the screen raster changes.
 */
public abstract class UiFont {
    /** A page rectangle, its lower left relative to the baseline, and the corresponding texture coordinates. */
    public record Ink(int page, float left, float bottom, float width, float height, float u, float v, float u2, float v2) {
    }

    /** Left and right are relative to the pen. Whitespace advances it without painting any ink. */
    public static final class Glyph {
        private final int codePoint;
        private final float advance;
        private final float left;
        private final float right;
        private final Ink ink;
        private Ink[] shifted;

        public Glyph(int codePoint, float advance, float left, float right, Ink ink) {
            this.codePoint = codePoint;
            this.advance = advance;
            this.left = left;
            this.right = right;
            this.ink = ink;
        }

        public int codePoint() { return codePoint; }
        public float advance() { return advance; }
        public float left() { return left; }
        public float right() { return right; }
        public Ink ink() { return ink; }
    }

    /** Placements between two screen pixels that a face rastered for the screen keeps a mask for. */
    static final int PHASES = 4;

    private final Map<Integer, Glyph> glyphs = new HashMap<>();
    final float cap;
    final float line;
    final float descent;
    final float space;
    private final float scale;
    private GlyphQuads immediate;
    private int revision;

    protected UiFont(float cap, float line, float descent, float space, float scale) {
        this.cap = cap;
        this.line = line;
        this.descent = descent;
        this.space = space;
        this.scale = scale;
    }

    public final float scale() { return scale; }
    public final float getCapHeight() { return cap * scale; }
    public final float getLineHeight() { return line * scale; }
    public final float getDescent() { return descent * scale; }

    protected abstract Glyph load(int codePoint);

    /** Upload new ink before exposing the pages to the renderer. The atlas owns the textures. */
    public abstract List<Texture> textures();

    /** Screen texels per stage unit. World labels retain their projected size. */
    protected float rasterScale() { return 0; }

    /** Ink whose outline starts the given part of a screen pixel right of the pen. Only screen masks differ. */
    protected Ink shift(Glyph glyph, float pixels) { return glyph.ink(); }

    /** Even spacing needs each letter near its measured place, closer than the whole pixels a single mask allows. */
    final Ink ink(Glyph glyph, int phase) {
        if (phase == 0 || glyph.ink == null) {
            return glyph.ink;
        }
        if (glyph.shifted == null) {
            glyph.shifted = new Ink[PHASES - 1];
        }
        Ink ink = glyph.shifted[phase - 1];
        if (ink == null) {
            ink = shift(glyph, phase / (float) PHASES);
            glyph.shifted[phase - 1] = ink;
        }
        return ink;
    }

    /** Missing characters share one known glyph. A layout can never contain an empty glyph slot. */
    public final Glyph glyph(int codePoint) {
        Glyph glyph = glyphs.get(codePoint);
        if (glyph == null) {
            glyph = load(codePoint);
            if (glyph == null) {
                if (codePoint == '?') {
                    throw new IllegalStateException("A HUD face must provide a replacement glyph");
                }
                glyph = glyph('?');
            }
            glyphs.put(codePoint, glyph);
        }
        return glyph;
    }

    /** Scale changes rebuild the active repertoire in code point order. */
    public final int[] usedCodePoints() {
        return glyphs.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    /**
     * Makes this face's glyph for a character, with the masks between whole pixels that {@code shown} holds for it.
     * A face that replaces another at a new display scale then draws its first frame from masks that are ready.
     */
    public final void prepare(int codePoint, UiFont shown) {
        Glyph glyph = glyph(codePoint);
        Glyph held = shown.glyphs.get(codePoint);
        if (held == null || held.shifted == null) {
            return;
        }
        for (int phase = 1; phase < PHASES; phase++) {
            if (held.shifted[phase - 1] != null) {
                ink(glyph, phase);
            }
        }
    }

    protected final void adopt(UiFont replacement) {
        glyphs.clear();
        glyphs.putAll(replacement.glyphs);
        revision++;
    }

    final int revision() { return revision; }

    public final TextLayout layout(String text) {
        return layout(text, scale);
    }

    public final TextLayout layout(String text, float scale) {
        return layout(text, 0, text.length(), scale, 0, 0, false, false);
    }

    public final TextLayout layout(String text, int start, int end) {
        return layout(text, start, end, scale, 0, 0, false, false);
    }

    /** UTF-16 caret positions. A surrogate pair occupies one advance in the original string. */
    public final float[] positions(String text) {
        float[] result = new float[text.length() + 1];
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            Glyph glyph = glyph(cp);
            int next = i + Character.charCount(cp);
            if (next > i + 1) {
                result[i + 1] = result[i];
            }
            result[next] = result[i] + (next == text.length() ? glyph.right() : glyph.advance()) * scale;
            i = next;
        }
        return result;
    }

    /** Draw immediately. Labels retain their measured lines, so every label can share the face's vertex buffer. */
    public final void draw(Batch batch, TextLayout layout, float x, float y, Color color) {
        if (immediate == null) {
            immediate = new GlyphQuads(this);
        }
        immediate.clear();
        immediate.add(layout, x, y, color);
        immediate.draw(batch);
    }

    public final TextLayout layout(String text, int start, int end, float scale, float width, int align,
          boolean wrap, boolean ellipsis) {
        return new TextLayout(this, text, start, end, scale, width, align, wrap, ellipsis);
    }
}
