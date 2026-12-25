/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

/** Fractional coverage, edge pigment and independent numerical channels in Vulkan texture layers. */
class GpuLinearImageTest {
    @Test
    void fractionalFootprintsRetainTheWholeSource() {
        var source = new MaterialPixels(5, 1, new byte[] {
              0, 0, 0, -1, -1, -1, -1, -1, 0, 0, 0, -1, -1, -1, -1, -1, 0, 0, 0, -1 });
        // Each 2.5-pixel footprint contains exactly one white pixel. Bilinear centre sampling gives .75.
        assertArrayEquals(new byte[] { 102, 102, 102, -1, 102, 102, 102, -1 },
              GpuLinearImage.resize(source, 2, 1, false, false));
    }

    @Test
    void rgbaResizingSeparatesCoverageColourAndNumericalChannels() {
        var source = new MaterialPixels(2, 1, new byte[] { -1, 0, 0, 0, 0, 0, -1, -1 });
        assertSame(source.bytes(), GpuLinearImage.resize(source, 2, 1, true, true));
        assertArrayEquals(new byte[] { 0, 0, -1, -128 }, GpuLinearImage.resize(source, 1, 1, true, true));
        // Half-intensity linear light encodes to sRGB 188, while numerical channels average to 128.
        assertArrayEquals(new byte[] { -68, 0, -68, -128 }, GpuLinearImage.resize(source, 1, 1, true, false));
        assertArrayEquals(new byte[] { -128, 0, -128, -128 }, GpuLinearImage.resize(source, 1, 1, false, false));
    }

    @Test
    void bothShrinkingAxesRetainAnIsolatedCoveredTexel() {
        byte[] data = new byte[3 * 3 * 4];
        for (int i = 0; i < data.length; i += 4) { data[i] = -1; }
        data[16] = 0;
        data[18] = data[19] = -1;
        var source = new MaterialPixels(3, 3, data);
        assertArrayEquals(new byte[] { 0, 0, -1, 28 }, GpuLinearImage.resize(source, 1, 1, true, true));
        assertArrayEquals(new byte[] { -29, 0, 28, 28 }, GpuLinearImage.resize(source, 1, 1, false, false));
    }

    @Test
    void magnificationKeepsBilinearCoverageWithoutRevealingHiddenPigment() {
        var source = new MaterialPixels(2, 1, new byte[] { 0, 0, 0, 0, -1, -1, -1, -1 });
        assertArrayEquals(new byte[] { 0, 0, 0, 0, 64, 64, 64, 64, -65, -65, -65, -65, -1, -1, -1, -1 },
              GpuLinearImage.resize(source, 4, 1, false, false));
        var cutout = new MaterialPixels(2, 1, new byte[] { -1, 0, 0, 0, 0, 0, -1, -1 });
        assertArrayEquals(new byte[] { -1, 0, 0, 0, 0, 0, -1, 64, 0, 0, -1, -65, 0, 0, -1, -1 },
              GpuLinearImage.resize(cutout, 4, 1, true, true));
    }

    @Test
    void emptyCutoutsRetainTheirOwnEdgeColor() {
        var source = new MaterialPixels(2, 1, new byte[] { -1, 0, 0, 0, 0, 0, -1, 0 });
        assertArrayEquals(new byte[] { -68, 0, -68, 0 }, GpuLinearImage.resize(source, 1, 1, true, true));
    }
}
