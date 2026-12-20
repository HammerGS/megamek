/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Resample packed RGBA texture layers directly between byte arrays, in linear light or as numerical data. */
final class GpuLinearImage {
    private GpuLinearImage() { }

    /** Integrate shrinking axes. A one-texel footprint on a growing axis produces bilinear filtering. */
    static byte[] resize(MaterialPixels image, int width, int height, boolean color, boolean cutout) {
        int sw = image.width(), sh = image.height();
        byte[] source = image.bytes();
        if (sw == width && sh == height) { return source; }
        byte[] rgba = new byte[width * height * 4];
        for (int y = 0; y < height; y++) {
            double top = sh > height ? y * (double) sh / height
                  : Math.clamp((y + .5) * sh / height - .5, 0, sh - 1);
            double bottom = sh > height ? (y + 1.0) * sh / height : top + 1;
            for (int x = 0; x < width; x++) {
                double left = sw > width ? x * (double) sw / width
                      : Math.clamp((x + .5) * sw / width - .5, 0, sw - 1);
                double right = sw > width ? (x + 1.0) * sw / width : left + 1;
                double r = 0, g = 0, b = 0, a = 0, ra = 0, ga = 0, ba = 0;
                for (int iy = (int) top; iy < bottom; iy++) {
                    double wy = Math.min(bottom, iy + 1) - Math.max(top, iy);
                    for (int ix = (int) left; ix < right; ix++) {
                        double weight = wy * (Math.min(right, ix + 1) - Math.max(left, ix));
                        int from = (iy * sw + ix) * 4;
                        double alpha = source[from + 3] & 255;
                        double red = decode(source[from], color) * weight;
                        double green = decode(source[from + 1], color) * weight;
                        double blue = decode(source[from + 2], color) * weight;
                        r += red;
                        g += green;
                        b += blue;
                        a += alpha * weight;
                        if (cutout) {
                            ra += red * alpha;
                            ga += green * alpha;
                            ba += blue * alpha;
                        }
                    }
                }
                double area = (right - left) * (bottom - top);
                int to = (y * width + x) * 4;
                // Weight straight RGB by coverage. Empty cutouts keep the original edge pigment.
                rgba[to] = encode(cutout && a > 0 ? ra / a : r / area, color);
                rgba[to + 1] = encode(cutout && a > 0 ? ga / a : g / area, color);
                rgba[to + 2] = encode(cutout && a > 0 ? ba / a : b / area, color);
                rgba[to + 3] = (byte) Math.round(a / area);
            }
        }
        return rgba;
    }

    private static float decode(byte value, boolean color) {
        return color ? ColorMipmaps.linearCode(value) : value & 255;
    }

    private static byte encode(double value, boolean color) {
        return (byte) (color ? ColorMipmaps.srgbCode((float) value) : Math.round(value));
    }
}
