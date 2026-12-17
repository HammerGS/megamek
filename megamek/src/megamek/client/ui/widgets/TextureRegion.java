/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Texture;

/** A rectangle of a texture. Its coordinates count from the texture's top left corner, in parts of its size. */
public final class TextureRegion {
    private final Texture texture;
    private final int width;
    private final int height;
    private float u;
    private float v;
    private float u2;
    private float v2;

    /** The whole texture. */
    public TextureRegion(Texture texture) {
        this(texture, 0, 0, texture.getWidth(), texture.getHeight());
    }

    /** Texels counted from the texture's top left corner. */
    public TextureRegion(Texture texture, int x, int y, int width, int height) {
        this.texture = texture;
        this.width = width;
        this.height = height;
        float acrossTexel = 1f / texture.getWidth();
        float downTexel = 1f / texture.getHeight();
        u = x * acrossTexel;
        v = y * downTexel;
        u2 = (x + width) * acrossTexel;
        v2 = (y + height) * downTexel;
        if (width == 1 && height == 1) {
            // A single texel is sampled nearer its centre: stretched from its edges it bleeds on some drivers.
            u += .25f / texture.getWidth();
            u2 -= .25f / texture.getWidth();
            v += .25f / texture.getHeight();
            v2 -= .25f / texture.getHeight();
        }
    }

    public Texture getTexture() { return texture; }
    public float getU() { return u; }
    public float getV() { return v; }
    public float getU2() { return u2; }
    public float getV2() { return v2; }
    public int getRegionWidth() { return width; }
    public int getRegionHeight() { return height; }

    /** Mirrors what the region shows. An offscreen target's rows count up from the bottom: it shows flipped. */
    public void flip(boolean x, boolean y) {
        if (x) {
            float left = u;
            u = u2;
            u2 = left;
        }
        if (y) {
            float top = v;
            v = v2;
            v2 = top;
        }
    }
}
