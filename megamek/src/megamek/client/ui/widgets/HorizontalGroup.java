/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.utils.Align;

/** A strip of controls, or a paragraph of inline runs that wrap between children. */
public class HorizontalGroup extends WidgetGroup {
    private record Line(int end, float width, float height) {
    }

    private final List<Line> lines = new ArrayList<>();
    private boolean wrap;
    private boolean right;
    private boolean top;
    private int rowAlign = Align.center;
    private float gap;
    private float leading;
    private float padTop;
    private float padLeft;
    private float padBottom;
    private float padRight;
    private float width;
    private float height;
    private float lastHeight;
    private boolean measured;

    public HorizontalGroup() {
        setTouchable(Touchable.childrenOnly);
        setTransform(false);
    }

    public boolean getWrap() { return wrap; }
    public HorizontalGroup wrap() { return wrap(true); }
    public HorizontalGroup wrap(boolean next) { wrap = next; invalidateHierarchy(); return this; }
    public HorizontalGroup space(float value) { gap = value; invalidateHierarchy(); return this; }
    public HorizontalGroup wrapSpace(float value) { leading = value; invalidateHierarchy(); return this; }
    public HorizontalGroup top() { top = true; invalidate(); return this; }
    public HorizontalGroup left() { right = false; invalidate(); return this; }
    public HorizontalGroup right() { right = true; invalidate(); return this; }
    public HorizontalGroup rowLeft() { rowAlign = Align.left; invalidate(); return this; }
    public HorizontalGroup rowRight() { rowAlign = Align.right; invalidate(); return this; }

    public HorizontalGroup pad(float top, float left, float bottom, float right) {
        padTop = top;
        padLeft = left;
        padBottom = bottom;
        padRight = right;
        invalidateHierarchy();
        return this;
    }

    @Override
    public void invalidate() {
        super.invalidate();
        measured = false;
    }

    private float childWidth(Actor child, float limit) {
        float w = Value.PREF_WIDTH.get(child);
        return wrap && w > limit ? Math.max(Value.MIN_WIDTH.get(child), limit) : w;
    }

    private void addLine(int end, float lineWidth, float lineHeight) {
        width = Math.max(width, lineWidth);
        if (!lines.isEmpty()) {
            height += leading;
        }
        height += lineHeight;
        lines.add(new Line(end, lineWidth, lineHeight));
    }

    private void measure() {
        if (measured) {
            return;
        }
        measured = true;
        lines.clear();
        width = height = 0;
        float room = getWidth() - padLeft - padRight;
        float w = 0;
        float h = 0;
        int index = 0;
        for (Actor child : getChildren()) {
            float childW = childWidth(child, room);
            if (wrap && w > 0 && w + gap + childW > room) {
                addLine(index, w, h);
                w = h = 0;
            }
            w += (w > 0 ? gap : 0) + childW;
            h = Math.max(h, Value.PREF_HEIGHT.get(child));
            index++;
        }
        addLine(index, w, h);
        height = (float) Math.ceil(height + padTop + padBottom);
        width = (float) Math.ceil(width + padLeft + padRight);
    }

    @Override
    public float getPrefWidth() {
        if (wrap) {
            return 0;
        }
        measure();
        return width;
    }

    @Override
    public float getPrefHeight() {
        measure();
        return height;
    }

    @Override
    public void layout() {
        measure();
        if (wrap && height != lastHeight) {
            lastHeight = height;
            if (getParent() instanceof Layout parent) {
                parent.invalidateHierarchy();
            }
        }
        float left = padLeft + (right ? getWidth() - width : 0);
        float y = getHeight() - padTop - (top ? 0 : (getHeight() - height) / 2);
        int index = 0;
        for (Line line : lines) {
            float x = left;
            if (wrap && !Align.isLeft(rowAlign)) {
                x += (width - padLeft - padRight - line.width) * (Align.isRight(rowAlign) ? 1 : .5f);
            }
            while (index < line.end) {
                Actor child = getChild(index++);
                float w = childWidth(child, getWidth() - padRight);
                float h = Value.PREF_HEIGHT.get(child);
                child.setBounds((float) Math.floor(x), (float) Math.floor(y - (line.height + h) / 2),
                      (float) Math.ceil(w), (float) Math.ceil(h));
                if (child instanceof Layout layout) {
                    layout.validate();
                }
                x += w + gap;
            }
            y -= line.height + leading;
        }
    }
}
