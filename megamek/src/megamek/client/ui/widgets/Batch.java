/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.nio.FloatBuffer;

import org.megamek.render.math.Color;

/**
 * Where a stage draws: tinted, textured quads in painter's order, between {@link #begin} and {@link #end}. Each
 * renderer supplies its own. Positions are in the units of the transform, with y up.
 */
public interface Batch {
    /** The floats of a quad: four vertices, each x, y, packed colour, u, v. */
    int QUAD = 20;

    void begin();

    void end();

    /** Add light without dimming what is behind it. Each begin starts in normal source-over mode. */
    void additive(boolean enabled);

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

    /**
     * Positions to the surface, which spans -1 to 1 each way from its centre. The returned transform is the
     * batch's own: change it with the setter.
     */
    Affine getProjection();

    void setProjection(Affine projection);

    /** Applied to positions before the projection. The returned transform is the batch's own. */
    Affine getTransform();

    void setTransform(Affine transform);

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

    /** One transmission portrait. Reception parameters are borrowed only for this call. */
    void drawSignal(TextureRegion region, float x, float y, float width, float height, FloatBuffer reception);

    void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation);
}
