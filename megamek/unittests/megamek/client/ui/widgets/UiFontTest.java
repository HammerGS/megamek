/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import megamek.client.ui.widgets.UiFont.Glyph;
import megamek.client.ui.widgets.UiFont.Ink;
import org.junit.jupiter.api.Test;

class UiFontTest {
    /** A face that counts the masks it makes between whole pixels. */
    private static final class Face extends UiFont {
        int shifted;

        Face() {
            super(14, 16, 0, 7, 1);
        }

        @Override protected Glyph load(int point) { return new Glyph(point, 11, 0, 8, mask(0)); }

        @Override
        protected Ink shift(Glyph glyph, float pixels) {
            shifted++;
            return mask(pixels);
        }

        @Override public List<Texture> textures() { return List.of(); }

        private Ink mask(float moved) { return new Ink(0, 0, 0, 8, 16, moved, 1, 1, 0); }
    }

    @Test
    void aReplacementFacePreparesTheMasksTheShownFaceHolds() {
        var shown = new Face();
        shown.ink(shown.glyph('A'), 1);
        shown.ink(shown.glyph('A'), 3);
        shown.glyph('B');
        var next = new Face();
        next.prepare('A', shown);
        next.prepare('B', shown);
        assertEquals(2, next.shifted);
        next.ink(next.glyph('A'), 1);
        next.ink(next.glyph('A'), 3);
        assertEquals(2, next.shifted, "drawing after the swap finds them ready");
        next.ink(next.glyph('A'), 2);
        assertEquals(3, next.shifted, "a mask the shown face never drew is still made when it is needed");
    }
}
