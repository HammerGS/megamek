/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import java.awt.image.BufferedImage;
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
         * @param kept       mutable pages share their pixels with the caller. For a one-shot page the renderer owns
         *                   the supplied storage until the first upload, which may be several frames later.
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

    /** Decode straight ARGB on a worker, leaving only the page upload for the window thread. */
    public static ByteBuffer rgba(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] row = new int[width];
        ByteBuffer pixels = ByteBuffer.allocateDirect(width * height * Integer.BYTES);
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            putRgba(pixels, row);
        }
        return pixels.flip();
    }

    /** Convert a tightly packed snapshot of straight ARGB pixels, in row order. */
    public static ByteBuffer rgba(int[] argb) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(argb.length * Integer.BYTES);
        putRgba(pixels, argb);
        return pixels.flip();
    }

    private static void putRgba(ByteBuffer pixels, int[] argb) {
        for (int value : argb) { pixels.putInt(Integer.rotateLeft(value, 8)); }
    }

    /** Upload a decoded picture to the active window. */
    public static Texture rgba(BufferedImage image, Texture.Filter filter) {
        return rgba(image.getWidth(), image.getHeight(), rgba(image), filter);
    }

    /**
     * Transfers the current range of an immutable RGBA image. The caller may reuse the buffer's position and limit,
     * but must leave the underlying pixels untouched. A mipmapped page gets the full chain.
     */
    public static Texture rgba(int width, int height, ByteBuffer pixels, Texture.Filter filter) {
        return maker().page(width, height, Format.RGBA, pixels, filter, filter == Texture.Filter.MIPMAP ? ALL_LEVELS : 0,
              1, false);
    }

    /** A page of kept pixels, sampled smoothly through up to {@code levels} smaller copies. */
    public static Page page(int width, int height, ByteBuffer pixels, int levels) {
        return maker().page(width, height, Format.RGBA, pixels,
              levels > 0 ? Texture.Filter.MIPMAP : Texture.Filter.LINEAR, levels, 1, true);
    }

    /**
     * A page of kept glyph coverage. The board text's pages use trilinear and anisotropic sampling through three
     * smaller copies: deeper ones would average unrelated glyphs together across even their wider margins.
     */
    public static Page coverage(int width, int height, ByteBuffer pixels, boolean boardText) {
        return maker().page(width, height, Format.COVERAGE, pixels,
              boardText ? Texture.Filter.MIPMAP : Texture.Filter.LINEAR, boardText ? 3 : 0, boardText ? 8 : 1, true);
    }
}
