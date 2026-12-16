/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

/** A panel's horizontal rails and corner marks, snapped to framebuffer pixels. */
public record Frame(float width, float height, float stroke, float length, int rail, int corner) implements Widget {
    @Override
    public void draw(Canvas canvas, float left, float top) {
        float arm = Math.min(length, Math.min(width, height) / 2);
        float right = left + width;
        edge(canvas, left, right, top, top, arm);
        edge(canvas, left, right, top + height - stroke, top + height - arm, arm);
    }

    private void edge(Canvas canvas, float left, float right, float y, float side, float arm) {
        canvas.rectangle(left, y, width, stroke, rail);
        canvas.rectangle(left, y, arm, stroke, corner);
        canvas.rectangle(right - arm, y, arm, stroke, corner);
        canvas.rectangle(left, side, stroke, arm, corner);
        canvas.rectangle(right - stroke, side, stroke, arm, corner);
    }
}
