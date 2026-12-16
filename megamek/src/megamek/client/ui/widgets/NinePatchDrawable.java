/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.NinePatch;

/** Stretch the interior and edges while keeping the artwork's corners intact. */
public final class NinePatchDrawable extends Drawable implements TransformDrawable {
    private final NinePatch patch;

    public NinePatchDrawable(NinePatch patch) {
        this.patch = patch;
        setMinWidth(patch.getTotalWidth());
        setMinHeight(patch.getTotalHeight());
        setLeftWidth(patch.getPadLeft());
        setRightWidth(patch.getPadRight());
        setBottomHeight(patch.getPadBottom());
        setTopHeight(patch.getPadTop());
    }

    public NinePatchDrawable(NinePatchDrawable source) {
        this(source, Color.WHITE);
    }

    NinePatchDrawable(NinePatchDrawable source, Color tint) {
        super(source);
        patch = new NinePatch(source.patch, new Color(source.patch.getColor()).mul(tint));
    }

    public NinePatch getPatch() {
        return patch;
    }

    @Override
    public void draw(Batch batch, float x, float y, float width, float height) {
        patch.draw(batch, x, y, width, height);
    }

    @Override
    public void draw(Batch batch, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        patch.draw(batch, x, y, originX, originY, width, height, scaleX, scaleY, rotation);
    }
}
