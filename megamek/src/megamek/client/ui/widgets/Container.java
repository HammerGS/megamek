/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.utils.Align;

/** A single child measured inside an optional frame. Fixed sizes describe the content box. */
public class Container<T extends Actor> extends FramedGroup<Container<T>> {
    private T child;
    private Value minWidth = Value.MIN_WIDTH;
    private Value minHeight = Value.MIN_HEIGHT;
    private Value prefWidth = Value.PREF_WIDTH;
    private Value prefHeight = Value.PREF_HEIGHT;
    private Value maxWidth = Value.ZERO;
    private Value maxHeight = Value.ZERO;
    private float fillX;
    private float fillY;

    public Container() {
    }

    public Container(T child) {
        setActor(child);
    }

    @Override Container<T> self() { return this; }
    public T getActor() { return child; }

    public void setActor(T actor) {
        if (child == actor) {
            return;
        }
        if (child != null) {
            child.remove();
        }
        child = actor;
        if (actor != null) {
            addActor(actor);
        }
    }

    @Override
    protected boolean removeActor(Actor actor, boolean unfocus) {
        if (child == actor) {
            child = null;
        }
        return super.removeActor(actor, unfocus);
    }

    @Override
    public void clearChildren() {
        child = null;
        super.clearChildren();
    }

    public Container<T> background(Drawable value) {
        setBackground(value);
        return this;
    }

    public Container<T> fill(float x, float y) {
        fillX = x;
        fillY = y;
        invalidate();
        return this;
    }

    public Container<T> fill() { return fill(1, 1); }
    public Container<T> fillX() { return fill(1, fillY); }

    public Container<T> minWidth(float width) {
        minWidth = Value.fixed(width);
        invalidateHierarchy();
        return this;
    }

    public Container<T> minHeight(Value height) {
        minHeight = height;
        invalidateHierarchy();
        return this;
    }

    public Container<T> minSize(float size) {
        return minWidth(size).minHeight(Value.fixed(size));
    }

    public Container<T> width(Value value) {
        minWidth = prefWidth = maxWidth = value;
        invalidateHierarchy();
        return this;
    }

    public Container<T> width(float value) { return width(Value.fixed(value)); }

    public Container<T> height(float value) {
        minHeight = prefHeight = maxHeight = Value.fixed(value);
        invalidateHierarchy();
        return this;
    }

    public Container<T> prefHeight(Value height) {
        prefHeight = height;
        invalidateHierarchy();
        return this;
    }

    public Container<T> prefHeight(float height) { return prefHeight(Value.fixed(height)); }
    public Container<T> size(float width, float height) { return width(width).height(height); }
    public Container<T> size(float size) { return size(size, size); }

    @Override public float getMinWidth() { return minWidth.get(child) + getPadX(); }
    @Override public float getMinHeight() { return minHeight.get(child) + getPadY(); }

    @Override
    public float getMaxWidth() {
        float limit = maxWidth.get(child);
        return limit > 0 ? limit + getPadX() : 0;
    }

    @Override
    public float getMaxHeight() {
        float limit = maxHeight.get(child);
        return limit > 0 ? limit + getPadY() : 0;
    }

    @Override
    public float getPrefWidth() {
        float art = getBackground() == null ? 0 : getBackground().getMinWidth();
        return Math.max(getMinWidth(), Math.max(art, prefWidth.get(child)) + getPadX());
    }

    @Override
    public float getPrefHeight() {
        float art = getBackground() == null ? 0 : getBackground().getMinHeight();
        return Math.max(getMinHeight(), Math.max(art, prefHeight.get(child)) + getPadY());
    }

    private float extent(float room, float fill, Value min, Value pref, Value max) {
        float size = fill > 0 ? room * fill : Math.min(pref.get(child), room);
        size = Math.max(min.get(child), size);
        float limit = max.get(child);
        return limit > 0 ? Math.min(size, limit) : size;
    }

    @Override
    public void layout() {
        if (child == null) {
            return;
        }
        float roomX = getWidth() - getPadX();
        float roomY = getHeight() - getPadY();
        float w = extent(roomX, fillX, minWidth, prefWidth, maxWidth);
        float h = extent(roomY, fillY, minHeight, prefHeight, maxHeight);
        float x = getPadLeft() + (Align.isLeft(align) ? 0 : (roomX - w) * (Align.isRight(align) ? 1 : .5f));
        float y = getPadBottom() + (Align.isBottom(align) ? 0 : (roomY - h) * (Align.isTop(align) ? 1 : .5f));
        child.setBounds((float) Math.floor(x), (float) Math.floor(y), (float) Math.ceil(w), (float) Math.ceil(h));
        if (child instanceof Layout layout) {
            layout.validate();
        }
    }
}
