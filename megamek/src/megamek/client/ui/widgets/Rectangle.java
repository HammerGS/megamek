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
