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

    /** Hit-test in reverse paint order. Non-interactive artwork such as labels is transparent to the pointer. */
    public Button buttonAt(float x, float y) {
        if (!contains(x, y)) { return null; }
        for (int i = children.size() - 1; i >= 0; i--) {
            Child child = children.get(i);
            float u = x - child.x, v = y - child.y;
            if (child.widget instanceof Button button && button.contains(u, v)) { return button; }
            if (child.widget instanceof Panel panel) {
                var button = panel.buttonAt(u, v);
                if (button != null) { return button; }
            }
        }
        return null;
    }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        if ((background >>> 24) != 0) { canvas.rectangle(left, top, width, height, background); }
        for (var child : children) {
            child.widget.draw(canvas, left + child.x, top + child.y);
        }
    }
}
