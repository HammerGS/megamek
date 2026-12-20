/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;

class UiPixelsTest {
    @Test
    void snapshotsAndCroppedPicturesUseTheSameStraightRgbaOrder() {
        int[] source = { 0x80010203, 0x00ABCDEF, 0xFFFEDCBA, 0x11224488 };
        var image = new BufferedImage(7, 5, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(3, 2, 2, 2, source, 0, 2);

        var pixels = UiPixels.rgba(image.getSubimage(3, 2, 2, 2));
        assertTrue(pixels.isDirect());
        assertEquals(UiPixels.rgba(source), pixels);
        assertEquals(0x01020380, pixels.getInt());
        assertEquals(0xABCDEF00, pixels.getInt());
        assertEquals(0xFEDCBAFF, pixels.getInt());
        assertEquals(0x22448811, pixels.getInt());
        assertEquals(0, pixels.remaining());
    }
}
