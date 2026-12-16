/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Align;

/** The frame, content insets and clipping shared by grids and single-child panels. */
abstract class FramedGroup<T extends FramedGroup<T>> extends WidgetGroup {
    private Drawable background;
    private Value top;
    private Value left;
    private Value bottom;
    private Value right;
    private boolean clip;
    int align = Align.center;

    FramedGroup() {
        setTransform(false);
        setTouchable(Touchable.childrenOnly);
    }

    abstract T self();

    public Drawable getBackground() { return background; }
    public boolean getClip() { return clip; }

    public void setBackground(Drawable next) {
        if (background == next) {
            return;
        }
        float x = getPadX();
        float y = getPadY();
        float oldLeft = getPadLeft();
        float oldTop = getPadTop();
        background = next;
        if (x != getPadX() || y != getPadY()) {
            invalidateHierarchy();
        } else if (oldLeft != getPadLeft() || oldTop != getPadTop()) {
            invalidate();
        }
    }

    public void setClip(boolean value) {
        clip = value;
        setTransform(value);
    }

    public float getPadLeft() {
        return left != null ? left.get(this) : background == null ? 0 : background.getLeftWidth();
    }

    public float getPadRight() {
        return right != null ? right.get(this) : background == null ? 0 : background.getRightWidth();
    }

    public float getPadBottom() {
        return bottom != null ? bottom.get(this) : background == null ? 0 : background.getBottomHeight();
    }

    public float getPadTop() {
        return top != null ? top.get(this) : background == null ? 0 : background.getTopHeight();
    }

    public float getPadX() { return getPadLeft() + getPadRight(); }
    public float getPadY() { return getPadTop() + getPadBottom(); }

    public T pad(Value top, Value left, Value bottom, Value right) {
        this.top = top;
        this.left = left;
        this.bottom = bottom;
        this.right = right;
        invalidateHierarchy();
        return self();
    }

    public T pad(float top, float left, float bottom, float right) {
        return pad(Value.fixed(top), Value.fixed(left), Value.fixed(bottom), Value.fixed(right));
    }

    public T pad(float all) {
        Value value = Value.fixed(all);
        return pad(value, value, value, value);
    }

    public T padTop(float value) { return pad(Value.fixed(value), left, bottom, right); }
    public T padBottom(float value) { return pad(top, left, Value.fixed(value), right); }
    public T padLeft(float value) { return pad(top, Value.fixed(value), bottom, right); }
    public T padRight(float value) { return pad(top, left, bottom, Value.fixed(value)); }

    public T align(int alignment) {
        align = alignment;
        invalidate();
        return self();
    }

    public T top() { return align((align & ~Align.bottom) | Align.top); }
    public T bottom() { return align((align & ~Align.top) | Align.bottom); }
    public T left() { return align((align & ~Align.right) | Align.left); }
    public T right() { return align((align & ~Align.left) | Align.right); }

    @Override
    public Actor hit(float x, float y, boolean touchableOnly) {
        if (clip && (x < 0 || y < 0 || x >= getWidth() || y >= getHeight())) {
            return null;
        }
        return super.hit(x, y, touchableOnly);
    }

    protected void drawBackground(Batch batch, float parentAlpha, float x, float y) {
        if (background != null) {
            var color = getColor();
            batch.setColor(color.r, color.g, color.b, color.a * parentAlpha);
            background.draw(batch, x, y, getWidth(), getHeight());
        }
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        validate();
        if (!isTransform()) {
            drawBackground(batch, parentAlpha, getX(), getY());
            drawChildren(batch, parentAlpha);
            return;
        }
        pushTransform(batch);
        try {
            drawBackground(batch, parentAlpha, 0, 0);
            if (!clip) {
                drawChildren(batch, parentAlpha);
            } else if (getStage() != null && getStage().clip(getPadLeft(), getPadBottom(),
                  getWidth() - getPadX(), getHeight() - getPadY())) {
                try {
                    drawChildren(batch, parentAlpha);
                } finally {
                    getStage().endClip();
                }
            }
        } finally {
            popTransform(batch);
        }
    }
}
