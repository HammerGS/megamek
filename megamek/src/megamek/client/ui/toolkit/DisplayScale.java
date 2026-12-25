/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import megamek.client.ui.widgets.Host;
import org.megamek.render.WindowMetrics;

/** Framebuffer pixels per stage unit, shared by window layout, text and offscreen views. */
public final class DisplayScale {
    private DisplayScale() {
    }

    /** The window's UI preference is captured on the EDT and applied to the available framebuffer size. */
    public static float read(Host window, float preference) {
        return WindowMetrics.uiScale(window.width(), window.height(), window.contentScale(), 1, preference);
    }
}
