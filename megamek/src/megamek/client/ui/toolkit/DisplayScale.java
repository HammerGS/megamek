/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import megamek.client.ui.widgets.Host;
import org.megamek.render.WindowMetrics;

/**
 * The one logical-pixel scale of every native window: stage units per logical pixel, so that a unit is one CSS pixel of
 * the hud-v3 mock at the same physical size on every monitor.
 */
public final class DisplayScale {
    private DisplayScale() {
    }

    /** A window's scale, on its GPU thread: {@code preference} is the window's own UI scale, captured on the EDT. */
    public static float read(Host window, float preference) {
        float pixelRatio = window.pixelWidth() / (float) Math.max(1, window.width());
        return calculate(window.width(), window.height(), window.contentScale(), pixelRatio, preference);
    }

    /**
     * The scale for a window of {@code width} x {@code height} logical pixels: the monitor's DPI or the window's
     * resolution, whichever asks for more, but never so large that 960 x 640 units do not fit, times the preference.
     * The preference is a share of that fitted scale, so each of its steps shows; it never enlarges past the fit.
     */
    public static float calculate(int width, int height, float dpiScale, float pixelRatio, float preference) {
        return WindowMetrics.uiScale(width, height, dpiScale, pixelRatio, preference);
    }
}
