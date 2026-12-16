/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Overlay all children in a single rectangle, measured by the largest child. */
public class Stack extends WidgetGroup {
    public Stack(Actor... children) {
        setTransform(false);
        setTouchable(Touchable.childrenOnly);
        for (Actor child : children) {
            addActor(child);
        }
    }

    public void add(Actor child) { addActor(child); }

    private float largest(Value size) {
        float largest = 0;
        for (Actor child : getChildren()) {
            largest = Math.max(largest, size.get(child));
        }
        return largest;
    }

    private float limit(Value size) {
        float max = 0;
        for (Actor child : getChildren()) {
            float value = size.get(child);
            if (value > 0 && (max == 0 || value < max)) {
                max = value;
            }
        }
        return max;
    }

    @Override public float getPrefWidth() { return largest(Value.PREF_WIDTH); }
    @Override public float getPrefHeight() { return largest(Value.PREF_HEIGHT); }
    @Override public float getMinWidth() { return largest(Value.MIN_WIDTH); }
    @Override public float getMinHeight() { return largest(Value.MIN_HEIGHT); }
    @Override public float getMaxWidth() { return limit(Value.MAX_WIDTH); }
    @Override public float getMaxHeight() { return limit(Value.MAX_HEIGHT); }

    @Override
    public void layout() {
        for (Actor child : getChildren()) {
            child.setBounds(0, 0, getWidth(), getHeight());
            if (child instanceof Layout layout) {
                layout.validate();
            }
        }
    }
}
