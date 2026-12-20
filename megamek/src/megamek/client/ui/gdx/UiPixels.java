/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.nio.ByteBuffer;

import megamek.client.ui.widgets.Texture;

/**
 * Where HUD pages come from: tightly packed pixels, first row at the top, become a texture of the window's
 * renderer. The active window installs its own maker for the lifetime of its rendering context.
 */
public final class UiPixels {
    /** Every smaller copy of a page, down to a single texel. */
    public static final int ALL_LEVELS = Integer.MAX_VALUE;

    public enum Format {
        /** Four bytes a texel: red, green, blue, alpha. */
        RGBA(4),
        /** As {@link #RGBA}, with sRGB-encoded colour channels: scene artwork for the OpenGL board. */
        SCENE(4),
        /** One byte a texel: how much of it a white mark covers. */
        COVERAGE(1);

        public final int bytes;

        Format(int bytes) { this.bytes = bytes; }
    }

    /** A page that keeps the pixels it was made from, so that they can change. */
    public interface Page extends Texture {
        /** Whole rows of the kept pixels have changed. The GPU's copy follows, with its smaller copies. */
        void changed(int top, int rows);
    }

    /** A renderer's own pages. */
    public interface Maker {
        /**
         * @param levels     the smaller copies a {@link Texture.Filter#MIPMAP} sample may use, 0 with other filters
         * @param anisotropy the most texels a slanted sample may span, 1 for a plain one
         * @param kept       whether {@code pixels} stay with the caller as the page's content until it is disposed.
         *                   Pixels that are not kept may be released as soon as this returns.
         */
        Page page(int width, int height, Format format, ByteBuffer pixels, Texture.Filter filter, int levels,
              int anisotropy, boolean kept);
    }

    private static Maker maker;

    private UiPixels() { }

    /** Opening a window selects its renderer. Closing it clears the selection. */
    public static void maker(Maker own) { maker = own; }

    private static Maker maker() {
        if (maker == null) { throw new IllegalStateException("No window owns the UI textures"); }
        return maker;
    }

    /** A single upload. A {@link Texture.Filter#MIPMAP} page gets every smaller copy. */
    public static Texture rgba(int width, int height, ByteBuffer pixels, Texture.Filter filter) {
        return maker().page(width, height, Format.RGBA, pixels, filter, filter == Texture.Filter.MIPMAP ? ALL_LEVELS : 0,
              1, false);
    }

    /**
     * A page of kept pixels, sampled smoothly, through {@code levels} smaller copies when it has any. Only scene
     * artwork has sRGB-encoded colour channels.
     */
    public static Page page(int width, int height, ByteBuffer pixels, int levels, boolean sceneColors) {
        return maker().page(width, height, sceneColors ? Format.SCENE : Format.RGBA, pixels,
              levels > 0 ? Texture.Filter.MIPMAP : Texture.Filter.LINEAR, levels, 1, true);
    }

    /**
     * A page of kept glyph coverage. The board text's pages use trilinear and anisotropic sampling through three
     * smaller copies: deeper ones would average unrelated glyphs together across even their wider margins.
     */
    static Page coverage(int width, int height, ByteBuffer pixels, boolean boardText) {
        return maker().page(width, height, Format.COVERAGE, pixels,
              boardText ? Texture.Filter.MIPMAP : Texture.Filter.LINEAR, boardText ? 3 : 0, boardText ? 8 : 1, true);
    }
}
