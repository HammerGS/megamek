/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Top-down column of independently sized toast cards. */
public class VerticalGroup extends WidgetGroup {
    private float gap;
    private boolean fill;

    public VerticalGroup() {
        setTouchable(Touchable.childrenOnly);
        setTransform(false);
    }

    public VerticalGroup space(float value) {
        gap = value;
        invalidateHierarchy();
        return this;
    }

    public VerticalGroup fill() {
        fill = true;
        invalidate();
        return this;
    }

    @Override
    public float getPrefWidth() {
        float w = 0;
        for (Actor child : getChildren()) {
            w = Math.max(w, Value.PREF_WIDTH.get(child));
        }
        return (float) Math.ceil(w);
    }

    @Override
    public float getPrefHeight() {
        float h = gap * Math.max(0, getChildren().size() - 1);
        for (Actor child : getChildren()) {
            h += Value.PREF_HEIGHT.get(child);
        }
        return (float) Math.ceil(h);
    }

    @Override
    public void layout() {
        float column = getPrefWidth();
        float y = getHeight();
        for (Actor child : getChildren()) {
            float w = fill ? column : Value.PREF_WIDTH.get(child);
            float h = Value.PREF_HEIGHT.get(child);
            y -= h;
            child.setBounds((float) Math.floor((getWidth() - w) / 2), (float) Math.floor(y),
                  (float) Math.ceil(w), (float) Math.ceil(h));
            if (child instanceof Layout layout) {
                layout.validate();
            }
            y -= gap;
        }
    }
}
