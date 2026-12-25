/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import megamek.client.ui.widgets.TestWindow;
import org.junit.jupiter.api.Test;

/** The desktop receives framebuffer pixels on both standard and high-density displays. */
class DisplayScaleTest {
    private static float scale(int width, int height, float contentScale, float preference) {
        var window = new TestWindow(width, height);
        window.contentScale = contentScale;
        return DisplayScale.read(window, preference);
    }

    @Test
    void followsMonitorDpiInFramebufferPixels() {
        assertEquals(1, scale(1600, 1000, 1, 1));
        assertEquals(1.5f, scale(2400, 1500, 1.5f, 1));
        assertEquals(2, scale(3200, 2000, 2, 1));
        assertEquals(2.5f, scale(3840, 2400, 2.5f, 1));
        assertEquals(2, scale(2560, 1600, 2, 1));
    }

    @Test
    void adaptsToResolutionAndHonorsManualScaleWithinAvailableSpace() {
        assertEquals(2, scale(3200, 2000, 1, 1));
        assertEquals(1.25f, scale(1600, 1000, 1, 1.25f));
        for (int[] size : new int[][] { { 900, 600 }, { 1280, 800 }, { 2048, 1200 }, { 3840, 2160 } }) {
            float scale = scale(size[0], size[1], 2.5f, 1.5f);
            assertTrue(size[0] / scale >= 959.99f);
            assertTrue(size[1] / scale >= 639.99f);
        }
    }

    @Test
    void theUiScaleIsAShareOfTheScaleTheWindowFits() {
        // 1280 x 800 at 200% fits only 1.25 of the monitor's 2: each share still shows.
        assertEquals(1.25f, scale(1280, 800, 2, 1));
        assertEquals(1.125f, scale(1280, 800, 2, .9f), 1e-6f);
        assertEquals(.625f, scale(1280, 800, 2, .5f));
    }
}
