/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.Configuration;
import org.junit.jupiter.api.Test;

class HudFontsTest {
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
}
