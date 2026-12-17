/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;

import megamek.common.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HudFontsTest {
    @Test
    void imageIconsUseOnlyAlphaInTopDownOrder(@TempDir Path directory) throws IOException {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x000000FF);
        image.setRGB(1, 0, 0x40123456);
        image.setRGB(0, 1, 0x80FFFFFF);
        image.setRGB(1, 1, 0xFF000000);
        var file = directory.resolve("icon.png").toFile();
        ImageIO.write(image, "png", file);
        var mask = HudFonts.Mask.fromImage(file);
        assertEquals(2, mask.width());
        assertEquals(2, mask.height());
        assertArrayEquals(new byte[] { 0, 64, (byte) 128, (byte) 255 }, mask.coverage());
    }

    @Test
    void supplementaryCharactersUseTheShippedSymbolFaceAsOneGlyph() {
        var fonts = new HudFonts(Configuration.fontsDir());
        int globe = 0x1F30D;
        assertFalse(fonts.face(HudFonts.Face.REGULAR.path).canDisplay(globe));
        assertTrue(fonts.face(HudFonts.SYMBOLS).canDisplay(globe));
        var raster = fonts.new Raster(HudFonts.Face.REGULAR.path, 12, 0, 0, 1);
        var symbol = raster.glyph(globe);
        assertNotNull(symbol);
        assertNotNull(symbol.mask());
        assertTrue(symbol.advance() > 0);
    }

    @Test
    void nativeAndBitmapShortcutsShareTheShippedReplacements() {
        var fonts = new HudFonts(Configuration.fontsDir());
        var atlas = fonts.atlas();
        String original = "⌃+Enter \uE000";
        String replacement = "^+Enter ?";
        for (float scale : new float[] { 1, 1.5f, 2 }) {
            var small = fonts.at(HudFonts.SMALL, scale);
            var expected = atlas.layout(small, replacement);
            long revision = atlas.revision();
            var actual = atlas.layout(small, original);
            assertTrue(actual.width() > 0);
            assertEquals(expected.width(), actual.width());
            assertEquals(revision, atlas.revision(), "Substituted shortcuts must reuse the same glyph masks");
            assertEquals(List.of(original), atlas.wrap(small, original, expected.width() + 1));
            var raster = fonts.new Raster(HudFonts.Face.REGULAR.path, HudFonts.SMALL.size(), 0, 0, scale);
            assertEquals(raster.glyph('^').advance(), raster.glyph('⌃').advance());
        }
    }

    @Test
    void aMovedMaskShiftsItsInkAndKeepsTheLetterBox() {
        var fonts = new HudFonts(Configuration.fontsDir());
        var raster = fonts.new Raster(HudFonts.Face.CONDENSED_MEDIUM.path, 12.5f, .08f, 0, 1.5f);
        var letter = raster.glyph('I');
        var moved = raster.glyph('I', .5f);
        assertEquals(List.of(letter.advance(), letter.left(), letter.width()),
              List.of(moved.advance(), moved.left(), moved.width()));
        assertEquals(.5, centre(moved.mask()) - centre(letter.mask()), .05);
    }

    /** Horizontal centre of the ink, in screen pixels from the pen. */
    private static double centre(HudFonts.Mask mask) {
        double sum = 0;
        double weighted = 0;
        for (int i = 0; i < mask.coverage().length; i++) {
            int ink = mask.coverage()[i] & 255;
            sum += ink;
            weighted += ink * (mask.x() + i % mask.width() + .5);
        }
        return weighted / sum;
    }
}
