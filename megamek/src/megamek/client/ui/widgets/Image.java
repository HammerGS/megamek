/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Scaling;

/** Fits artwork into a layout rectangle. Spinner and compass artwork rotate about the widget's origin. */
public class Image extends Widget {
    private Drawable drawable;
    private Scaling scaling;
    private int align = Align.center;
    private float left;
    private float bottom;
    private float width;
    private float height;

    public Image() {
        this((Drawable) null);
    }

    public Image(Texture texture) {
        this(new TextureRegionDrawable(texture));
    }

    public Image(TextureRegion region) {
        this(new TextureRegionDrawable(region));
    }

    public Image(Drawable drawable) {
        this(drawable, Scaling.stretch);
    }

    public Image(Drawable drawable, Scaling scaling) {
        this.drawable = drawable;
        this.scaling = scaling;
        setSize(getPrefWidth(), getPrefHeight());
    }

    public Drawable getDrawable() { return drawable; }

    public void setDrawable(Drawable value) {
        if (drawable != value) {
            float oldWidth = getPrefWidth();
            float oldHeight = getPrefHeight();
            drawable = value;
            if (oldWidth != getPrefWidth() || oldHeight != getPrefHeight()) {
                invalidateHierarchy();
            }
        }
    }

    public void setScaling(Scaling value) {
        scaling = value;
        invalidate();
    }

    public void setAlign(int value) {
        align = value;
        invalidate();
    }

    @Override public float getMinWidth() { return 0; }
    @Override public float getMinHeight() { return 0; }
    @Override public float getPrefWidth() { return drawable == null ? 0 : drawable.getMinWidth(); }
    @Override public float getPrefHeight() { return drawable == null ? 0 : drawable.getMinHeight(); }

    @Override
    public void layout() {
        var size = scaling.apply(getPrefWidth(), getPrefHeight(), getWidth(), getHeight());
        width = size.x;
        height = size.y;
        left = (int) (Align.isLeft(align) ? 0 : (getWidth() - width) * (Align.isRight(align) ? 1 : .5f));
        bottom = (int) (Align.isBottom(align) ? 0 : (getHeight() - height) * (Align.isTop(align) ? 1 : .5f));
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        if (drawable == null) {
            return;
        }
        validate();
        var c = getColor();
        batch.setColor(c.r, c.g, c.b, c.a * parentAlpha);
        if (drawable instanceof TransformDrawable rotatable
              && (getRotation() != 0 || getScaleX() != 1 || getScaleY() != 1)) {
            rotatable.draw(batch, getX() + left, getY() + bottom, getOriginX() - left, getOriginY() - bottom,
                  width, height, getScaleX(), getScaleY(), getRotation());
        } else {
            drawable.draw(batch, getX() + left, getY() + bottom, width * getScaleX(), height * getScaleY());
        }
    }
}
