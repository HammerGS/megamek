/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

/** A window and its framebuffer in the same frame. Pointer positions use top-left window coordinates. */
public record WindowMetrics(int width, int height, int pixelWidth, int pixelHeight, float contentScale) {
    public boolean drawable() {
        return width > 0 && height > 0 && pixelWidth > 0 && pixelHeight > 0;
    }

    public float ratioX() { return (float) pixelWidth / Math.max(1, width); }
    public float ratioY() { return (float) pixelHeight / Math.max(1, height); }

    /** A pixel index, or -1 outside the window. Scale each axis separately for fractional monitor scales. */
    public int pixelX(double x) { return pixel(x, width, pixelWidth); }
    public int pixelY(double y) { return pixel(y, height, pixelHeight); }

    private int pixel(double value, int extent, int pixels) {
        if (!drawable() || !(value >= 0 && value < extent)) { return -1; }
        return Math.min(pixels - 1, (int) (value * pixels / extent));
    }

    public float uiScale(float preference) {
        return uiScale(width, height, contentScale, ratioX(), preference);
    }

    public float framebufferScale(float preference) {
        return ratioX() * uiScale(preference);
    }

    /** Fit a 960 by 640 UI to the available logical area and honor the user's share of the fitted size. */
    public static float uiScale(int width, int height, float dpiScale, float pixelRatio, float preference) {
        // Retina already scales logical pixels; Windows commonly reports framebuffer-sized window coordinates.
        float dpi = Math.max(1, dpiScale) / Math.max(1, pixelRatio);
        float resolution = Math.min(width / 1600f, height / 1000f);
        float available = Math.min(width / 960f, height / 640f);
        float fitted = Math.min(Math.max(dpi, resolution), available);
        return Math.max(0.01f, Math.min(fitted * preference, available));
    }
}
