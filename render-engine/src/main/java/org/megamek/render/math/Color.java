/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/**
 * A colour a holder may change in place: straight red, green, blue and alpha from 0 to 1. A batch takes it packed
 * into one float, a byte for each of alpha, blue, green and red.
 */
public final class Color {
    public static final Color WHITE = new Color(1, 1, 1, 1);
    public static final Color BLACK = new Color(0, 0, 0, 1);
    public static final Color CLEAR = new Color(0, 0, 0, 0);
    public static final Color RED = new Color(1, 0, 0, 1);
    public static final Color GREEN = new Color(0, 1, 0, 1);
    public static final Color YELLOW = new Color(1, 1, 0, 1);
    public static final Color MAGENTA = new Color(1, 0, 1, 1);
    public static final Color LIGHT_GRAY = new Color(.75f, .75f, .75f, 1);
    public static final Color GRAY = new Color(.5f, .5f, .5f, 1);
    public static final float WHITE_FLOAT_BITS = WHITE.toFloatBits();

    public float r;
    public float g;
    public float b;
    public float a;

    public Color() {
    }

    public Color(float r, float g, float b, float a) {
        set(r, g, b, a);
    }

    public Color(Color color) {
        set(color);
    }

    /** From a byte each of red, green, blue and alpha, red in the highest. */
    public Color(int rgba) {
        rgba8888ToColor(this, rgba);
    }

    /** {@code RRGGBB} or {@code RRGGBBAA} in hexadecimal, with or without a leading {@code #}. */
    public static Color valueOf(String hex) {
        String digits = hex.charAt(0) == '#' ? hex.substring(1) : hex;
        Color color = new Color();
        color.r = Integer.parseInt(digits.substring(0, 2), 16) / 255f;
        color.g = Integer.parseInt(digits.substring(2, 4), 16) / 255f;
        color.b = Integer.parseInt(digits.substring(4, 6), 16) / 255f;
        color.a = digits.length() != 8 ? 1 : Integer.parseInt(digits.substring(6, 8), 16) / 255f;
        return color;
    }

    public Color set(Color color) {
        r = color.r;
        g = color.g;
        b = color.b;
        a = color.a;
        return this;
    }

    public Color set(float r, float g, float b, float a) {
        this.r = r;
        this.g = g;
        this.b = b;
        this.a = a;
        return clamp();
    }

    public Color set(int rgba) {
        rgba8888ToColor(this, rgba);
        return this;
    }

    public Color add(Color other) {
        return set(r + other.r, g + other.g, b + other.b, a + other.a);
    }

    public Color mul(float factor) {
        return mul(factor, factor, factor, factor);
    }

    public Color mul(Color color) {
        return mul(color.r, color.g, color.b, color.a);
    }

    public Color mul(float r, float g, float b, float a) {
        return set(this.r * r, this.g * g, this.b * b, this.a * a);
    }

    /** Moves each channel {@code t} of the way to {@code target}'s. */
    public Color lerp(Color target, float t) {
        return set(r + t * (target.r - r), g + t * (target.g - g), b + t * (target.b - b), a + t * (target.a - a));
    }

    public Color clamp() {
        r = Math.clamp(r, 0f, 1f);
        g = Math.clamp(g, 0f, 1f);
        b = Math.clamp(b, 0f, 1f);
        a = Math.clamp(a, 0f, 1f);
        return this;
    }

    public Color cpy() {
        return new Color(this);
    }

    /** Red, green and blue from a hue in degrees and a saturation and value from 0 to 1. The alpha stays. */
    public Color fromHsv(float hue, float saturation, float value) {
        float sector = (hue / 60f + 6) % 6;
        int whole = (int) sector;
        float part = sector - whole;
        float p = value * (1 - saturation);
        float q = value * (1 - saturation * part);
        float t = value * (1 - saturation * (1 - part));
        switch (whole) {
            case 0 -> set(value, t, p, a);
            case 1 -> set(q, value, p, a);
            case 2 -> set(p, value, t, a);
            case 3 -> set(p, q, value, a);
            case 4 -> set(t, p, value, a);
            default -> set(value, p, q, a);
        }
        return this;
    }

    /** Fills {@code hsv} with the hue in degrees and the saturation and value from 0 to 1. */
    public float[] toHsv(float[] hsv) {
        float max = Math.max(Math.max(r, g), b);
        float min = Math.min(Math.min(r, g), b);
        float range = max - min;
        if (range == 0) {
            hsv[0] = 0;
        } else if (max == r) {
            hsv[0] = (60 * (g - b) / range + 360) % 360;
        } else if (max == g) {
            hsv[0] = 60 * (b - r) / range + 120;
        } else {
            hsv[0] = 60 * (r - g) / range + 240;
        }
        hsv[1] = max > 0 ? 1 - min / max : 0;
        hsv[2] = max;
        return hsv;
    }

    /** The colour as a batch vertex carries it. */
    public float toFloatBits() {
        return toFloatBits(r, g, b, a);
    }

    public static float toFloatBits(float r, float g, float b, float a) {
        // The lowest bit of the alpha byte is dropped: with it a colour could read as a NaN, which a processor
        // may rewrite.
        return Float.intBitsToFloat(abgr8888(r, g, b, a) & 0xfeffffff);
    }

    public int toIntBits() {
        return abgr8888(r, g, b, a);
    }

    private static int abgr8888(float r, float g, float b, float a) {
        return (int) (255 * a) << 24 | (int) (255 * b) << 16 | (int) (255 * g) << 8 | (int) (255 * r);
    }

    public static int rgb888(Color color) {
        return (int) (color.r * 255) << 16 | (int) (color.g * 255) << 8 | (int) (color.b * 255);
    }

    public static int argb8888(Color color) {
        return (int) (color.a * 255) << 24 | rgb888(color);
    }

    public static int rgba8888(Color color) {
        return rgba8888(color.r, color.g, color.b, color.a);
    }

    public static int rgba8888(float r, float g, float b, float a) {
        return (int) (r * 255) << 24 | (int) (g * 255) << 16 | (int) (b * 255) << 8 | (int) (a * 255);
    }

    public static void rgba8888ToColor(Color color, int value) {
        color.r = (value >>> 24) / 255f;
        color.g = (value >>> 16 & 0xff) / 255f;
        color.b = (value >>> 8 & 0xff) / 255f;
        color.a = (value & 0xff) / 255f;
    }

    /** Leaves the alpha as it is. */
    public static void rgb888ToColor(Color color, int value) {
        color.r = (value >>> 16 & 0xff) / 255f;
        color.g = (value >>> 8 & 0xff) / 255f;
        color.b = (value & 0xff) / 255f;
    }

    public static void argb8888ToColor(Color color, int value) {
        color.a = (value >>> 24) / 255f;
        color.r = (value >>> 16 & 0xff) / 255f;
        color.g = (value >>> 8 & 0xff) / 255f;
        color.b = (value & 0xff) / 255f;
    }

    /** Unpacks a batch vertex's colour. Packing kept seven bits of alpha, which are spread over the range again. */
    public static void abgr8888ToColor(Color color, float packed) {
        int bits = Float.floatToRawIntBits(packed);
        bits |= (int) ((bits >>> 24) * (255f / 254f)) << 24;
        color.a = (bits >>> 24) / 255f;
        color.b = (bits >>> 16 & 0xff) / 255f;
        color.g = (bits >>> 8 & 0xff) / 255f;
        color.r = (bits & 0xff) / 255f;
    }

    /** Colours are equal when they pack to the same bytes. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Color color && toIntBits() == color.toIntBits();
    }

    @Override
    public int hashCode() {
        return toIntBits();
    }

    /** Eight hexadecimal digits, {@code rrggbbaa}. */
    @Override
    public String toString() {
        return String.format("%08x", rgba8888(this));
    }
}
