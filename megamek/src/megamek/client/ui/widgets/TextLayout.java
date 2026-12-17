/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.utils.Align;
import megamek.client.ui.widgets.UiFont.Glyph;

/**
 * Measured HUD text. Each line starts at the left edge of its first glyph and ends at the right edge
 * of its ink. Soft wraps break at spaces and split a long word when no complete word fits.
 */
public final class TextLayout {
    public record Line(List<Glyph> glyphs, float x, float y, float width, int suffix) {
        /** An ellipsis follows the final visible edge of the caption, without the last letter's tracking. */
        float step(int index) {
            return advance(glyphs.get(index), index + 1 == suffix);
        }
    }

    private final List<Line> lines;
    private final float width;
    private final float height;
    private final float scale;
    final int revision;

    TextLayout(UiFont font, String text, int start, int end, float scale, float target, int align,
          boolean wrap, boolean ellipsis) {
        this.scale = scale;
        revision = font.revision();
        var measured = new ArrayList<Line>();
        var paragraph = new ArrayList<Glyph>();
        if (wrap) {
            // Preserve a minimum wrap column when a parent is still allocating its cells.
            target = Math.max(target, 3 * font.space * scale);
        }
        float limit = wrap || ellipsis ? target : Float.POSITIVE_INFINITY;
        float y = 0;
        float widest = 0;
        boolean more = true;
        while (more) {
            paragraph.clear();
            while (start < end && text.charAt(start) != '\n') {
                int point = start + 1 < end ? text.codePointAt(start) : text.charAt(start);
                start += Character.charCount(point);
                if (point != '\r') {
                    paragraph.add(font.glyph(point));
                }
            }
            more = start++ < end;
            int from = 0;
            while (from < paragraph.size()) {
                int until = fit(paragraph, from, limit);
                boolean overflow = until < paragraph.size();
                if (overflow && ellipsis) {
                    var line = truncate(font, paragraph, y, target, align);
                    measured.add(line);
                    widest = Math.max(widest, line.width);
                    more = false;
                    break;
                }
                if (overflow) {
                    int split = until;
                    while (split > from && !space(paragraph.get(split))) {
                        split--;
                    }
                    if (split > from) {
                        until = split;
                    }
                }
                int next = until;
                if (overflow) {
                    while (until > from && space(paragraph.get(until - 1))) {
                        until--;
                    }
                    while (next < paragraph.size() && space(paragraph.get(next))) {
                        next++;
                    }
                }
                if (until > from) {
                    Line line = line(paragraph.subList(from, until), -1, y, target, align);
                    measured.add(line);
                    widest = Math.max(widest, line.width);
                }
                from = next;
                if (from < paragraph.size()) {
                    y -= font.line * scale;
                }
            }
            if (more) {
                y -= font.line * scale;
            }
        }
        lines = List.copyOf(measured);
        width = widest;
        height = font.cap * scale - y;
    }

    private static boolean space(Glyph glyph) {
        return glyph.codePoint() == ' ' || glyph.codePoint() == '\t';
    }

    /** A very narrow control still shows at least one glyph per line. */
    private int fit(List<Glyph> glyphs, int from, float limit) {
        Glyph first = glyphs.get(from);
        float pen = (first.advance() - first.left()) * scale;
        for (int i = from + 1; i < glyphs.size(); i++) {
            Glyph glyph = glyphs.get(i);
            if (pen + glyph.right() * scale > limit + .0001f) {
                return i;
            }
            pen += glyph.advance() * scale;
        }
        return glyphs.size();
    }

    private Line truncate(UiFont font, List<Glyph> text, float y, float target, int align) {
        Glyph dot = font.glyph('.');
        float room = target - (dot.advance() * 2 + dot.right()) * scale;
        float pen = -text.getFirst().left() * scale;
        int keep = 0;
        for (Glyph glyph : text) {
            pen += glyph.advance() * scale;
            if (pen > room) {
                break;
            }
            keep++;
        }
        var shown = new ArrayList<>(text.subList(0, keep));
        shown.addAll(List.of(dot, dot, dot));
        return line(shown, keep, y, target, align);
    }

    private static float advance(Glyph glyph, boolean beforeSuffix) {
        return beforeSuffix ? glyph.right() : glyph.advance();
    }

    private Line line(List<Glyph> glyphs, int suffix, float y, float target, int align) {
        float pen = -glyphs.getFirst().left() * scale;
        float extent = 0;
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph glyph = glyphs.get(i);
            extent = Math.max(extent, pen + glyph.right() * scale);
            pen += advance(glyph, i + 1 == suffix) * scale;
        }
        float x = align == 0 || Align.isLeft(align) ? 0 : (target - extent) * (Align.isRight(align) ? 1 : .5f);
        return new Line(List.copyOf(glyphs), x, y, extent, suffix);
    }

    public List<Line> lines() { return lines; }
    public float width() { return width; }
    public float height() { return height; }
    public float scale() { return scale; }
}
