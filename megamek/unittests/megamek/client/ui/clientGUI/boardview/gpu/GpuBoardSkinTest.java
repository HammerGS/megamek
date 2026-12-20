/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import megamek.client.ui.design.HudFonts;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.UiFont;
import org.junit.jupiter.api.Test;
import org.megamek.render.GlyphAtlas;

/** The HUD skin's fonts as shipped: Roboto's named instances and the characters the HUD writes. */
class GpuBoardSkinTest {
    /**
     * HUD text beyond Latin: arrows, signs, stars and the Mac shortcut modifiers. Fallback faces supply several of
     * them, and the Control symbol is UiTheme's lookalike.
     */
    private static final String HUD_CHARACTERS = "AS7-D→←↑↓·—–−×"
          + "◂✕≥‹›…°“”’★☆⌃⌘⌥⇧";

    /** An 'M' of a hud font's face at 52 px: its advance and how much ink it holds. */
    private record Letter(int advance, long ink) {
        static Letter of(String font) {
            UiTheme.HudFont hud = UiTheme.HUD_FONTS.stream().filter(entry -> entry.name().equals(font)).findFirst()
                  .orElseThrow();
            var vector = GlyphAtlas.symbol(new HudFonts(UiTestStage.FONTS).face(hud.face().path).deriveFont(52f), 'M');
            var outline = vector.getOutline();
            long ink = 0;
            for (byte coverage : GlyphAtlas.coverage(outline, outline.getBounds(), 0)) {
                ink += coverage & 255;
            }
            return new Letter(Math.round(vector.getGlyphMetrics(0).getAdvanceX()), ink / 255);
        }
    }

    @Test
    void robotosNamedInstancesDifferInWidthAndWeight() {
        Letter regular = Letter.of("hud-body");
        Letter condensedBold = Letter.of("hud-name");
        assertTrue(condensedBold.advance() < regular.advance(), "Condensed Bold is narrower than Regular");
        assertTrue(condensedBold.ink() > regular.ink(), "Condensed Bold has more ink than Regular");
    }

    @Test
    void everyFontHasItsOwnGlyphForTheHudsCharactersAndTheSkinFreesItsPages() {
        // Closing the window fails when a page the skin made is left.
        try (GpuHudTestStage.Window window = new GpuHudTestStage.Window()) {
            var fonts = GpuBoardSkin.loadFonts();
            var loadingFace = fonts.face(HudFonts.Face.REGULAR.path);
            GpuBoardSkin theme = new GpuBoardSkin(false, fonts);
            try {
                assertSame(loadingFace, theme.uiTheme().face(HudFonts.Face.REGULAR));
                theme.skin.getAll(UiFont.class).forEach((name, font) -> {
                    font.layout(HUD_CHARACTERS);
                    for (char character : HUD_CHARACTERS.toCharArray()) {
                        UiFont.Glyph glyph = font.glyph(character);
                        String what = name + " U+" + Integer.toHexString(character);
                        assertEquals(character, glyph.codePoint(), what + " has its own glyph");
                        assertTrue(glyph.advance() > 0 && glyph.ink() != null && glyph.ink().width() > 0
                              && glyph.ink().height() > 0, what + " has ink and advances the pen");
                    }
                });
            } finally {
                theme.dispose();
            }
        }
    }
}
