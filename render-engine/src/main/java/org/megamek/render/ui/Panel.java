/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

import java.util.ArrayList;
import java.util.List;

/** A group of measured children in local coordinates. Painting preserves insertion order. */
public final class Panel implements Widget {
    private record Child(Widget widget, float x, float y) { }

    private final float width, height;
    private final int background;
    private final List<Child> children = new ArrayList<>();

    public Panel(float width, float height, int background) {
        this.width = width;
        this.height = height;
        this.background = background;
    }

    @Override public float width() { return width; }
    @Override public float height() { return height; }

    public void add(Widget widget, float x, float y) {
        children.add(new Child(widget, x, y));
    }

    public void label(Label label, float x, float baseline) {
        add(label, x, baseline - label.baseline());
    }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        if ((background >>> 24) != 0) { canvas.rectangle(left, top, width, height, background); }
        for (var child : children) {
            child.widget.draw(canvas, left + child.x, top + child.y);
        }
    }
}
