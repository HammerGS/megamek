/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import org.megamek.render.GlyphAtlas;

/** A measured control in top-left framebuffer coordinates. The window owns the atlas and the drawing surface. */
public interface Widget {
    interface Canvas extends GlyphAtlas.Sink {
        void rectangle(float left, float top, float width, float height, int argb);
    }

    float width();
    float height();

    default boolean contains(float x, float y) {
        return x >= 0 && y >= 0 && x < width() && y < height();
    }

    void draw(Canvas canvas, float left, float top);
}
