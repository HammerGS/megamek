/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.utils.Align;

/**
 * Constraints for a single grid item. A table copies the defaults when the item is
 * added. Later changes to those defaults only affect subsequent items.
 */
public final class Cell<T extends Actor> {
    private final Table table;
    private T actor;
    private Value minWidth = Value.MIN_WIDTH;
    private Value minHeight = Value.MIN_HEIGHT;
    private Value prefWidth = Value.PREF_WIDTH;
    private Value prefHeight = Value.PREF_HEIGHT;
    private Value maxWidth = Value.MAX_WIDTH;
    private Value maxHeight = Value.MAX_HEIGHT;
    private float padTop;
    private float padLeft;
    private float padBottom;
    private Value padRight = Value.ZERO;
    int column;
    int row;
    int span = 1;
    int align = Align.center;
    int expandX;
    int expandY;
    float fillX;
    float fillY;
    boolean uniformX;
    boolean uniformY;
    boolean endRow;
    float space;
    float left;
    float top;
    float right;
    float bottom;
    float x;
    float y;
    float width;
    float height;

    Cell(Table table) {
        this.table = table;
    }

    Cell(Cell<?> defaults, T actor) {
        table = defaults.table;
        this.actor = actor;
        minWidth = defaults.minWidth;
        minHeight = defaults.minHeight;
        prefWidth = defaults.prefWidth;
        prefHeight = defaults.prefHeight;
        maxWidth = defaults.maxWidth;
        maxHeight = defaults.maxHeight;
        padTop = defaults.padTop;
        padLeft = defaults.padLeft;
        padBottom = defaults.padBottom;
        padRight = defaults.padRight;
        align = defaults.align;
        span = defaults.span;
        fillX = defaults.fillX;
        fillY = defaults.fillY;
        expandX = defaults.expandX;
        expandY = defaults.expandY;
        uniformX = defaults.uniformX;
        uniformY = defaults.uniformY;
        space = defaults.space;
    }

    public Table getTable() { return table; }
    public T getActor() { return actor; }
    public boolean hasActor() { return actor != null; }
    public float getActorX() { return x; }
    public float getActorY() { return y; }
    public float getActorWidth() { return width; }
    public float getActorHeight() { return height; }
    public float getPadLeft() { return padLeft; }
    public float getPadTop() { return padTop; }
    public float getPadBottom() { return padBottom; }
    public float getPadRight() { return padRight.get(actor); }
    public float getComputedPadTop() { return top; }
    public float getMinWidth() { return minWidth.get(actor); }
    public float getMinHeight() { return minHeight.get(actor); }
    public float getPrefWidth() { return prefWidth.get(actor); }
    public float getPrefHeight() { return prefHeight.get(actor); }
    float maxWidth() { return maxWidth.get(actor); }
    float maxHeight() { return maxHeight.get(actor); }
    public int getColspan() { return span; }
    public boolean isEndRow() { return endRow || table.getCells().getLast() == this; }

    public Cell<T> setActor(T replacement) {
        if (actor != replacement) {
            if (actor != null) {
                actor.remove();
            }
            actor = replacement;
            if (actor != null) {
                table.addActor(actor);
            }
        }
        return this;
    }

    void detach() {
        actor = null;
    }

    public void row() {
        table.row();
    }

    private Cell<T> changed() {
        table.invalidateHierarchy();
        return this;
    }

    public Cell<T> colspan(int columns) {
        span = columns;
        return changed();
    }

    public Cell<T> minWidth(Value value) { minWidth = value; return changed(); }
    public Cell<T> minHeight(Value value) { minHeight = value; return changed(); }
    public Cell<T> prefWidth(Value value) { prefWidth = value; return changed(); }
    public Cell<T> prefHeight(Value value) { prefHeight = value; return changed(); }
    public Cell<T> maxWidth(Value value) { maxWidth = value; return changed(); }
    public Cell<T> maxHeight(Value value) { maxHeight = value; return changed(); }
    public Cell<T> width(Value value) { minWidth = prefWidth = maxWidth = value; return changed(); }
    public Cell<T> height(Value value) { minHeight = prefHeight = maxHeight = value; return changed(); }
    public Cell<T> minWidth(float value) { return minWidth(Value.fixed(value)); }
    public Cell<T> minHeight(float value) { return minHeight(Value.fixed(value)); }
    public Cell<T> prefWidth(float value) { return prefWidth(Value.fixed(value)); }
    public Cell<T> prefHeight(float value) { return prefHeight(Value.fixed(value)); }
    public Cell<T> maxWidth(float value) { return maxWidth(Value.fixed(value)); }
    public Cell<T> maxHeight(float value) { return maxHeight(Value.fixed(value)); }
    public Cell<T> width(float value) { return width(Value.fixed(value)); }
    public Cell<T> height(float value) { return height(Value.fixed(value)); }
    public Cell<T> size(float width, float height) { return width(width).height(height); }
    public Cell<T> size(float value) { return size(value, value); }
    public Cell<T> minSize(float value) { return minWidth(value).minHeight(value); }

    public Cell<T> pad(float top, float left, float bottom, float right) {
        padTop = top;
        padLeft = left;
        padBottom = bottom;
        padRight = Value.fixed(right);
        return changed();
    }

    public Cell<T> pad(float value) { return pad(value, value, value, value); }
    public Cell<T> padTop(float value) { padTop = value; return changed(); }
    public Cell<T> padLeft(float value) { padLeft = value; return changed(); }
    public Cell<T> padBottom(float value) { padBottom = value; return changed(); }
    public Cell<T> padRight(Value value) { padRight = value; return changed(); }
    public Cell<T> padRight(float value) { return padRight(Value.fixed(value)); }
    public Cell<T> space(float value) { space = value; return changed(); }

    public Cell<T> expand(int x, int y) {
        expandX = x;
        expandY = y;
        return changed();
    }

    public Cell<T> expand(boolean x, boolean y) { return expand(x ? 1 : 0, y ? 1 : 0); }
    public Cell<T> expand() { return expand(1, 1); }
    public Cell<T> expandX() { return expand(1, expandY); }
    public Cell<T> expandY() { return expand(expandX, 1); }

    public Cell<T> fill(float x, float y) {
        fillX = x;
        fillY = y;
        return changed();
    }

    public Cell<T> fill(boolean x, boolean y) { return fill(x ? 1 : 0, y ? 1 : 0); }
    public Cell<T> fill() { return fill(1, 1); }
    public Cell<T> fillX() { return fill(1, fillY); }
    public Cell<T> fillY() { return fill(fillX, 1); }
    public Cell<T> grow() { return expand().fill(); }
    public Cell<T> growX() { return expandX().fillX(); }
    public Cell<T> growY() { return expandY().fillY(); }
    public Cell<T> uniform() { uniformX = uniformY = true; return changed(); }
    public Cell<T> uniformX() { uniformX = true; return changed(); }
    public Cell<T> center() { align = Align.center; return changed(); }
    public Cell<T> left() { align = (align & ~Align.right) | Align.left; return changed(); }
    public Cell<T> right() { align = (align & ~Align.left) | Align.right; return changed(); }
    public Cell<T> top() { align = (align & ~Align.bottom) | Align.top; return changed(); }
    public Cell<T> bottom() { align = (align & ~Align.top) | Align.bottom; return changed(); }
}
