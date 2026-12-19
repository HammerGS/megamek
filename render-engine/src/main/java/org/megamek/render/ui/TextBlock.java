/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

import org.megamek.render.GlyphAtlas;

/** Wrapped text using the same line metrics for placement and drawing. Explicit blank lines keep their height. */
public final class TextBlock implements Widget {
    private final List<Label> lines = new ArrayList<>();
    private final float lineHeight, width;
    private final boolean centered;
    private final boolean wrapped;

    public TextBlock(GlyphAtlas atlas, Font font, String text, float maxWidth, int color, boolean centered) {
        this.centered = centered;
        lineHeight = font.getLineMetrics("H", GlyphAtlas.CONTEXT).getHeight();
        float widest = 0;
        boolean split = false;
        for (String paragraph : text.split("\\R", -1)) {
            var rows = atlas.wrap(font, paragraph, maxWidth);
            split |= rows.size() > 1;
            for (String line : rows) {
                var label = new Label(atlas.layout(font, line), color, maxWidth);
                widest = Math.max(widest, label.width());
                lines.add(label);
            }
        }
        width = widest;
        wrapped = split;
    }

    /** True if any paragraph needed a soft break. Explicit newlines do not force the full column width. */
    public boolean wrapped() { return wrapped; }

    @Override public float width() { return width; }
    @Override public float height() { return lines.size() * lineHeight; }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        for (int i = 0; i < lines.size(); i++) {
            Label line = lines.get(i);
            float x = centered ? left + (width - line.width()) / 2 : left;
            line.draw(canvas, Math.round(x), top + lineHeight * i);
        }
    }
}
