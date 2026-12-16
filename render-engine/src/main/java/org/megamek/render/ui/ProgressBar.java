/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

/** A continuous fill over a fixed track, in the containing panel's coordinates. */
public record ProgressBar(float width, float height, float fraction, int track, int fill) implements Widget {
    public ProgressBar {
        fraction = Math.clamp(fraction, 0, 1);
    }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        canvas.rectangle(left, top, width, height, track);
        if (fraction > 0) { canvas.rectangle(left, top, width * fraction, height, fill); }
    }
}
