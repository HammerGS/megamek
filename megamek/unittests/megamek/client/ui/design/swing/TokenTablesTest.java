/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;

import megamek.client.ui.design.ColorMath;
import org.junit.jupiter.api.Test;

class TokenTablesTest {

    @Test
    void neutralRowsKeepTheSurfaceAndMuteTheirText() {
        assertEquals(TokenDialogPane.token("surface.input").getRGB(),
              TokenTables.statusBackground(TokenChips.Tone.NEUTRAL).getRGB());
        assertEquals(TokenDialogPane.token("text.secondary"), TokenTables.statusForeground(TokenChips.Tone.NEUTRAL));
    }

    @Test
    void flaggedRowsGetAFaintOpaqueWashOfTheirStatusColor() {
        int surface = TokenDialogPane.token("surface.input").getRGB();
        for (TokenChips.Tone tone : TokenChips.Tone.values()) {
            if (tone == TokenChips.Tone.NEUTRAL) {
                continue;
            }
            Color wash = TokenTables.statusBackground(tone);
            int status = tone.edge().getRGB();

            assertEquals(255, wash.getAlpha(), tone.name());
            assertNotEquals(surface, wash.getRGB(), tone.name());
            assertTrue(ColorMath.deltaE2000(ColorMath.lab(wash.getRGB()), ColorMath.lab(surface))
                  < ColorMath.deltaE2000(ColorMath.lab(wash.getRGB()), ColorMath.lab(status)), tone.name());
            assertEquals(TokenDialogPane.token("text.primary"), TokenTables.statusForeground(tone));
        }
    }
}
