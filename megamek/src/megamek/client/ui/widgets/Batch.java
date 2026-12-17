/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Matrix4;

/**
 * Where a stage draws: tinted, textured quads in painter's order, between {@link #begin} and {@link #end}. Each
 * renderer supplies its own. Positions are in the units of the transform, with y up.
 */
public interface Batch {
    void begin();

    void end();

    /** The size of the surface drawn to, in its own pixels. */
    int width();

    int height();

    /** The tint of the quads drawn next. The returned colour is the batch's own: change it with a setter. */
    Color getColor();

    void setColor(Color tint);

    void setColor(float r, float g, float b, float a);

    /** The tint as one float, as a vertex carries it. */
    float getPackedColor();

    void setPackedColor(float packed);

    Matrix4 getProjectionMatrix();

    void setProjectionMatrix(Matrix4 projection);

    Matrix4 getTransformMatrix();

    void setTransformMatrix(Matrix4 transform);

    /**
     * Limits drawing to a rectangle of the window, in the pixels a stage is resized with, counted from the bottom
     * left. It replaces any earlier limit: the stage keeps the nesting.
     */
    void clip(int x, int y, int width, int height);

    void unclip();

    /** Whole quads of four vertices, each x, y, packed colour, u, v. They carry their own colours. */
    void draw(Texture texture, float[] vertices, int offset, int count);

    void draw(Texture texture, float x, float y, float width, float height);

    /** A part of a texture, from its corner at the lower left of the quad to the one at the upper right. */
    void draw(Texture texture, float x, float y, float width, float height, float u, float v, float u2, float v2);

    /** Texels of a texture, scaled and turned by {@code rotation} degrees about an origin within the quad. */
    void draw(Texture texture, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation, int sourceX, int sourceY, int sourceWidth, int sourceHeight,
          boolean flipX, boolean flipY);

    void draw(TextureRegion region, float x, float y, float width, float height);

    void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation);
}
