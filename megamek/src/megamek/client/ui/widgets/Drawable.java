/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;

/**
 * A HUD surface. Its insets reserve space for content, independently of the
 * smallest rectangle in which its artwork fits. Coordinates are in HUD units.
 */
public abstract class Drawable {
    private float minWidth;
    private float minHeight;
    private float left;
    private float bottom;
    private float right;
    private float top;

    protected Drawable() {
    }

    protected Drawable(Drawable source) {
        minWidth = source.minWidth;
        minHeight = source.minHeight;
        left = source.left;
        bottom = source.bottom;
        right = source.right;
        top = source.top;
    }

    public abstract void draw(Batch batch, float x, float y, float width, float height);

    public float getMinWidth() { return minWidth; }
    public float getMinHeight() { return minHeight; }
    public float getLeftWidth() { return left; }
    public float getRightWidth() { return right; }
    public float getBottomHeight() { return bottom; }
    public float getTopHeight() { return top; }

    public void setMinWidth(float width) { minWidth = width; }
    public void setMinHeight(float height) { minHeight = height; }
    public void setLeftWidth(float width) { left = width; }
    public void setRightWidth(float width) { right = width; }
    public void setBottomHeight(float height) { bottom = height; }
    public void setTopHeight(float height) { top = height; }
}
