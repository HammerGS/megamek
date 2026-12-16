/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import org.megamek.render.GlyphAtlas;

/** Single-line text measured and drawn from the same shaped run. Fit scales down only when space runs out. */
public final class Label implements Widget {
    private final GlyphAtlas.Run text;
    private final int color;
    private final float scale;

    public Label(GlyphAtlas.Run text, int color, float available) {
        this.text = text;
        this.color = color;
        scale = Math.clamp(available / Math.max(1, text.width()), 0, 1);
    }

    @Override public float width() { return text.width() * scale; }
    @Override public float height() { return (text.ascent() + text.descent()) * scale; }
    public float baseline() { return text.ascent() * scale; }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        if (scale > 0) { text.draw(left, Math.round(top + baseline()), scale, color, canvas); }
    }
}
