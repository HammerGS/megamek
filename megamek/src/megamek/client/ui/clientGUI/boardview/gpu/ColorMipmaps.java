/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;

/** RGBA8 material filtering for Vulkan texture arrays and model cutouts. */
final class ColorMipmaps {
    private ColorMipmaps() { }

    enum Kind {
        COLOR, CANOPY, CONIFER, FROND, PAINT;

        /** Materials with fine needles or fronds need their own coverage correction at small mip levels. */
        static Kind albedo(String material, float cutoff, RigidGlb.Image image) {
            boolean canopy = "canopy-cutout".equals(material);
            if (cutoff == .30f && BoardFeatures.canopyCard(material)) { return CANOPY; }
            if (cutoff != .5f || image == null || image.file() == null
                  || !BoardFeatures.canopyCard(material)) { return COLOR; }
            return switch (new File(image.file()).getName()) {
                case "conifer-cutout_albedo.png", "conifer-snow-cutout_albedo.png" -> CONIFER;
                case "palm-frond-cutout_albedo.png", "date-palm-frond-cutout_albedo.png" -> canopy ? FROND : COLOR;
                default -> COLOR;
            };
        }
    }

    static int levelCount(int width, int height) { return 32 - Integer.numberOfLeadingZeros(Math.max(width, height)); }

    private static final float[] DECODE = new float[256], ENCODE = new float[255];
    static {
        for (int i = 0; i < DECODE.length; i++) { DECODE[i] = GpuColor.linear(i / 255f); }
        // Each code's upper bound in linear light lets the filter round to sRGB without a power per texel.
        for (int i = 0; i < ENCODE.length; i++) { ENCODE[i] = GpuColor.linear((i + .5f) / 255f); }
    }

    /**
     * Include level zero, then average each footprint in linear light. Transparent colours carry only their
     * covered share. Paint uses the alpha channel for the share of luminance to tint instead of coverage.
     */
    static byte[][] levels(byte[] bytes, int width, int height, Kind kind) {
        boolean paint = kind == Kind.PAINT;
        var levels = new byte[levelCount(width, height)][];
        levels[0] = bytes;
        float[] weighted = new float[width * height * 4], plain = new float[width * height * 3];
        for (int texel = 0; texel < width * height; texel++) {
            float alpha = (bytes[texel * 4 + 3] & 255) / 255f;
            for (int c = 0; c < 3; c++) {
                float value = DECODE[bytes[texel * 4 + c] & 255];
                plain[texel * 3 + c] = value;
                weighted[texel * 4 + c] = value * alpha;
            }
            weighted[texel * 4 + 3] = alpha;
        }
        int index = 1;
        while (width > 1 || height > 1) {
            int w = Math.max(1, width / 2), h = Math.max(1, height / 2);
            boolean halves = width == 2 * w && height == 2 * h;
            float[] nextWeighted = new float[w * h * 4], nextPlain = new float[w * h * 3];
            byte[] level = new byte[w * h * 4];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int texel = y * w + x;
                    if (halves) {
                        int a = 2 * y * width + 2 * x, b = a + 1, d = a + width, e = d + 1;
                        for (int c = 0; c < 4; c++) {
                            nextWeighted[texel * 4 + c] = .25f * (weighted[a * 4 + c] + weighted[b * 4 + c]
                                  + weighted[d * 4 + c] + weighted[e * 4 + c]);
                        }
                        for (int c = 0; c < 3; c++) {
                            nextPlain[texel * 3 + c] = .25f * (plain[a * 3 + c] + plain[b * 3 + c] + plain[d * 3 + c] + plain[e * 3 + c]);
                        }
                    } else {
                        double top = y * (double) height / h, bottom = (y + 1) * (double) height / h;
                        double left = x * (double) width / w, right = (x + 1) * (double) width / w;
                        for (int sy = (int) top; sy < Math.ceil(bottom); sy++) {
                            for (int sx = (int) left; sx < Math.ceil(right); sx++) {
                                int from = sy * width + sx;
                                float weight = (float) ((Math.min(bottom, sy + 1) - Math.max(top, sy))
                                      * (Math.min(right, sx + 1) - Math.max(left, sx)) / ((bottom - top) * (right - left)));
                                for (int c = 0; c < 4; c++) { nextWeighted[texel * 4 + c] += weighted[from * 4 + c] * weight; }
                                for (int c = 0; c < 3; c++) { nextPlain[texel * 3 + c] += plain[from * 3 + c] * weight; }
                            }
                        }
                    }
                    float alpha = nextWeighted[texel * 4 + 3];
                    if (paint) {
                        float whole = luminance(nextPlain, texel * 3), painted = luminance(nextWeighted, texel * 4);
                        if (whole > 1e-6f) { alpha = Math.min(1, painted / whole); }
                    }
                    for (int c = 0; c < 3; c++) {
                        if (alpha > 0 && !paint) { nextPlain[texel * 3 + c] = Math.min(1, nextWeighted[texel * 4 + c] / alpha); }
                        level[texel * 4 + c] = (byte) srgbCode(nextPlain[texel * 3 + c]);
                    }
                    level[texel * 4 + 3] = (byte) Math.round(alpha * 255);
                }
            }
            levels[index++] = level;
            weighted = nextWeighted;
            plain = nextPlain;
            width = w;
            height = h;
        }
        switch (kind) {
            case CANOPY -> sprays(levels, 3);
            case CONIFER -> conifer(levels);
            case FROND -> frond(levels);
            case COLOR, PAINT -> { }
        }
        return levels;
    }

    /** Box-filter four independent channels. Shrinking a non-even extent still includes the last row or column. */
    static byte[][] boxLevels(byte[] rgba, int width, int height, boolean srgb) {
        byte[][] levels = new byte[levelCount(width, height)][];
        levels[0] = rgba;
        for (int i = 1; i < levels.length; i++) {
            int w = Math.max(1, width / 2), h = Math.max(1, height / 2);
            if ((width > 1 && (width & 1) != 0) || (height > 1 && (height & 1) != 0)) {
                levels[i] = GpuLinearImage.resize(new MaterialPixels(width, height, levels[i - 1]), w, h, srgb, false);
            } else {
                levels[i] = halve(levels[i - 1], width, height, w, h, srgb);
            }
            width = w;
            height = h;
        }
        return levels;
    }

    private static byte[] halve(byte[] from, int width, int height, int w, int h, boolean srgb) {
        byte[] next = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            int y0 = Math.min(2 * y, height - 1) * width, y1 = Math.min(2 * y + 1, height - 1) * width;
            for (int x = 0; x < w; x++) {
                int x0 = Math.min(2 * x, width - 1), x1 = Math.min(2 * x + 1, width - 1);
                int a = (y0 + x0) * 4, b = (y0 + x1) * 4, c = (y1 + x0) * 4, d = (y1 + x1) * 4;
                int at = (y * w + x) * 4;
                for (int channel = 0; channel < 4; channel++) {
                    if (srgb && channel < 3) {
                        float sum = linearCode(from[a + channel])
                              + linearCode(from[b + channel])
                              + linearCode(from[c + channel])
                              + linearCode(from[d + channel]);
                        next[at + channel] = (byte) srgbCode(.25f * sum);
                    } else {
                        next[at + channel] = (byte) (((from[a + channel] & 255) + (from[b + channel] & 255)
                              + (from[c + channel] & 255) + (from[d + channel] & 255) + 2) >> 2);
                    }
                }
            }
        }
        return next;
    }

    /** The linear luminance of the colour at {@code at} in {@code values}. */
    private static float luminance(float[] values, int at) {
        return .2126f * values[at] + .7152f * values[at + 1] + .0722f * values[at + 2];
    }

    /**
     * A mesh card can stand for several overlapping sprays. Use the probability that at least one covers
     * a sample. Four sprays keep broad leaves visible and fine pine needles need five. Only the final
     * filtered alpha changes, so colour, source texels and the next average retain their original values.
     * The shader samples through mip 4.5, including both sides of its interpolation.
     */
    private static void sprays(byte[][] levels, int extra) {
        int count = levels.length - 1;
        for (int mip = 1; mip <= Math.min(5, count - 3); mip++) {
            int sprays = 1 + Math.min(mip, extra);
            byte[] pixels = levels[mip];
            for (int at = 3; at < pixels.length; at += 4) {
                int alpha = pixels[at] & 255;
                if (alpha != 0 && alpha != 255) {
                    pixels[at] = (byte) Math.round(255 * (1 - Math.pow(1 - alpha / 255.0, sprays)));
                }
            }
        }
    }

    private static void conifer(byte[][] levels) {
        sprays(levels, 4);
        int count = levels.length - 1;
        // Keep the final sample below the half-coverage cutoff on edge-on cards.
        if (count >= 3) { adjustCoverage(levels[count - 2], .24f); }
        if (count >= 2) { adjustCoverage(levels[count - 1], .72f); }
        if (count >= 1) { adjustCoverage(levels[count], .42f); }
    }

    /**
     * Tiny fronds average less than a quarter leaf per texel. Lift the coarse mips after filtering, preserving
     * the relative density of the four quadrants. Leave the final average below the half-coverage cutoff so
     * edge-on fronds disappear instead of turning into solid rectangles.
     */
    private static void frond(byte[][] levels) {
        int count = levels.length - 1;
        if (count >= 4) { adjustCoverage(levels[count - 3], .1f); }
        if (count >= 3) { adjustCoverage(levels[count - 2], .65f); }
        if (count >= 2) {
            int mean = levels[count][3] & 255;
            float gain = Math.clamp(.535f * 255 / Math.max(1, mean), 1f, 3f);
            byte[] quarters = levels[count - 1];
            for (int at = 3; at < quarters.length; at += 4) {
                int alpha = quarters[at] & 255;
                quarters[at] = (byte) Math.min(255, Math.round(alpha * gain));
            }
            int limit = Math.round(.43f * 255);
            levels[count][3] = (byte) Math.max(mean, Math.min(limit, mean * 3));
        }
    }

    private static void adjustCoverage(byte[] pixels, float strength) {
        for (int at = 3; at < pixels.length; at += 4) {
            int alpha = pixels[at] & 255;
            pixels[at] = (byte) Math.round(alpha + strength * alpha * (1 - alpha / 255f));
        }
    }

    /** The linear value of an sRGB code, as the sampler decodes it. */
    static float linearCode(byte code) { return DECODE[code & 255]; }

    /** Find the nearest sRGB code using the same rounding as GpuColor.display. */
    static int srgbCode(float linear) {
        int low = 0, high = ENCODE.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (linear < ENCODE[middle]) { high = middle; } else { low = middle + 1; }
        }
        return low;
    }
}
