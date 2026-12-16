/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;

/** An atlas entry with its own layout and tint. All variants share the texture. */
public class TextureRegionDrawable extends Drawable implements TransformDrawable {
    private final TextureRegion region;
    private final Color tint;

    public TextureRegionDrawable(Texture texture) {
        this(new TextureRegion(texture));
    }

    public TextureRegionDrawable(TextureRegion region) {
        this.region = region;
        tint = Color.WHITE;
        setMinWidth(region.getRegionWidth());
        setMinHeight(region.getRegionHeight());
    }

    protected TextureRegionDrawable(TextureRegionDrawable source, Color color) {
        super(source);
        region = source.region;
        tint = new Color(source.tint).mul(color);
    }

    public TextureRegion getRegion() {
        return region;
    }

    public TextureRegionDrawable tint(Color color) {
        return new TextureRegionDrawable(this, color);
    }

    private void applyTint(Batch batch) {
        var color = batch.getColor();
        batch.setColor(tint.r * color.r, tint.g * color.g, tint.b * color.b, tint.a * color.a);
    }

    @Override
    public final void draw(Batch batch, float x, float y, float width, float height) {
        if (tint == Color.WHITE) {
            drawRegion(batch, x, y, width, height);
            return;
        }
        float packed = batch.getPackedColor();
        applyTint(batch);
        try {
            drawRegion(batch, x, y, width, height);
        } finally {
            batch.setPackedColor(packed);
        }
    }

    protected void drawRegion(Batch batch, float x, float y, float width, float height) {
        batch.draw(region, x, y, width, height);
    }

    @Override
    public void draw(Batch batch, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        float packed = batch.getPackedColor();
        applyTint(batch);
        try {
            batch.draw(region, x, y, originX, originY, width, height, scaleX, scaleY, rotation);
        } finally {
            batch.setPackedColor(packed);
        }
    }
}
