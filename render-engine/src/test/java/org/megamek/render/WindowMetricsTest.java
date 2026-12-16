/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class WindowMetricsTest {
    @Test
    void sameDisplayInWindowAndFramebufferCoordinates() {
        var logical = new WindowMetrics(1600, 1000, 3200, 2000, 2);
        var physical = new WindowMetrics(3200, 2000, 3200, 2000, 2);
        assertEquals(1, logical.uiScale(1));
        assertEquals(2, physical.uiScale(1));
        assertEquals(1.5f, logical.framebufferScale(.75f));
        assertEquals(physical.framebufferScale(.75f), logical.framebufferScale(.75f));
        assertEquals(physical.pixelX(101), logical.pixelX(50.5));
        assertEquals(physical.pixelY(145), logical.pixelY(72.5));
    }

    @Test
    void independentAxesAndHalfOpenEdges() {
        var frame = new WindowMetrics(801, 599, 1202, 898, 1.5f);
        assertEquals(601, frame.pixelX(400.5));
        assertEquals(449, frame.pixelY(299.5));
        assertEquals(1201, frame.pixelX(Math.nextDown(801.0)));
        assertEquals(897, frame.pixelY(Math.nextDown(599.0)));
        assertEquals(-1, frame.pixelX(801));
        assertEquals(-1, frame.pixelY(-.01));
        assertEquals(-1, frame.pixelX(Double.NaN));
        var minimized = new WindowMetrics(801, 599, 0, 0, 1.5f);
        assertFalse(minimized.drawable());
        assertEquals(-1, minimized.pixelX(0));
    }
}
