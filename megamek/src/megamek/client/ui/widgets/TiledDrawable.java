/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;

/** Repeat a pattern from the bottom left, cropping incomplete edge tiles in texture space. */
public final class TiledDrawable extends TextureRegionDrawable {
    public TiledDrawable(TextureRegion region) {
        super(region);
    }

    private TiledDrawable(TiledDrawable source, Color color) {
        super(source, color);
    }

    @Override
    public TiledDrawable tint(Color color) {
        return new TiledDrawable(this, color);
    }

    @Override
    protected void drawRegion(Batch batch, float x, float y, float width, float height) {
        TextureRegion region = getRegion();
        int w = region.getRegionWidth();
        int h = region.getRegionHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        for (float row = 0; row < height; row += h) {
            float dy = Math.min(height - row, h);
            float v = region.getV2() + (region.getV() - region.getV2()) * dy / h;
            for (float column = 0; column < width; column += w) {
                float dx = Math.min(width - column, w);
                float u = region.getU() + (region.getU2() - region.getU()) * dx / w;
                batch.draw(region.getTexture(), x + column, y + row, dx, dy, region.getU(), region.getV2(), u, v);
            }
        }
    }
}
