/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.ui;

/** A command with normal and highlighted artwork. One pointer tracks ownership across the window's panels. */
public final class Button implements Widget {
    private final Widget normal, highlight;
    private final Runnable command;
    private boolean over;

    public Button(Widget normal, Widget highlight, Runnable command) {
        this.normal = normal;
        this.highlight = highlight;
        this.command = command;
    }

    @Override public float width() { return normal.width(); }
    @Override public float height() { return normal.height(); }

    @Override
    public void draw(Canvas canvas, float left, float top) {
        (over ? highlight : normal).draw(canvas, left, top);
    }

    /** Activation requires the same control at press and release. Losing focus or removing a panel cancels capture. */
    public static final class Pointer {
        private Button hovered, pressed;

        public void move(Button target) {
            if (hovered != null) { hovered.over = false; }
            hovered = target;
            if (hovered != null) { hovered.over = true; }
        }

        public void press(Button target) {
            move(target);
            pressed = target;
        }

        public void release(Button target) {
            move(target);
            Button held = pressed;
            pressed = null;
            if (held != null && held == target) { held.command.run(); }
        }

        public void cancel() {
            move(null);
            pressed = null;
        }
    }
}
