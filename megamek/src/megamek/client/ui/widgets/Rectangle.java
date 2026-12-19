/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** A box with its sides along the axes, from its lower left corner. Its holder may change it in place. */
public final class Rectangle {
    public float x;
    public float y;
    public float width;
    public float height;

    public Rectangle() {
    }

    public Rectangle(float x, float y, float width, float height) {
        set(x, y, width, height);
    }

    public Rectangle(Rectangle other) {
        set(other.x, other.y, other.width, other.height);
    }

    public Rectangle set(float x, float y, float width, float height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        return this;
    }

    /** Whether the point lies in the box or on its edge. */
    public boolean contains(float pointX, float pointY) {
        return x <= pointX && x + width >= pointX && y <= pointY && y + height >= pointY;
    }

    /** Whether the boxes share any area. */
    public boolean overlaps(Rectangle other) {
        return x < other.x + other.width && x + width > other.x && y < other.y + other.height && y + height > other.y;
    }

    /** Grows to enclose another box as well. */
    public Rectangle merge(Rectangle other) {
        float left = Math.min(x, other.x), right = Math.max(x + width, other.x + other.width);
        float bottom = Math.min(y, other.y), top = Math.max(y + height, other.y + other.height);
        return set(left, bottom, right - left, top - bottom);
    }

    /** Writes the box's middle to {@code point}. */
    public Vector2 getCenter(Vector2 point) {
        return point.set(x + width / 2, y + height / 2);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Rectangle box && x == box.x && y == box.y && width == box.width
              && height == box.height;
    }

    @Override
    public int hashCode() {
        return 31 * (31 * (31 * Float.hashCode(x) + Float.hashCode(y)) + Float.hashCode(width))
              + Float.hashCode(height);
    }

    @Override
    public String toString() {
        return "[" + x + "," + y + "," + width + "," + height + "]";
    }
}
