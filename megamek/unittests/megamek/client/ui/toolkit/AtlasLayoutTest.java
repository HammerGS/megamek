/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import megamek.client.ui.toolkit.AtlasLayout.Slot;
import org.junit.jupiter.api.Test;

class AtlasLayoutTest {
    @Test
    void fillsShortColumnBeforeUsingTheFullHeightBesideIt() {
        var atlas = new AtlasLayout(32, 26, 2);
        assertEquals(new Slot(0, 2, 2), atlas.pack(12, 10));
        assertEquals(new Slot(0, 2, 14), atlas.pack(12, 8));
        assertEquals(new Slot(0, 16, 2), atlas.pack(12, 20));
        assertEquals(new Slot(1, 2, 2), atlas.pack(26, 20));
    }

    @Test
    void equalRemaindersKeepTheFullWidthBelowTheFirstRow() {
        var atlas = new AtlasLayout(26, 26, 2);
        assertEquals(new Slot(0, 2, 2), atlas.pack(8, 8));
        assertEquals(new Slot(0, 12, 2), atlas.pack(10, 8));
        assertEquals(new Slot(0, 2, 12), atlas.pack(20, 10));
    }

    @Test
    void anOversizedImageDoesNotAbandonTheCurrentPage() {
        var atlas = new AtlasLayout(32, 26, 2);
        assertEquals(new Slot(0, 2, 2), atlas.pack(12, 10));
        assertThrows(IllegalArgumentException.class, () -> atlas.pack(27, 1));
        assertThrows(IllegalArgumentException.class, () -> atlas.pack(1, 21));
        assertEquals(new Slot(0, 16, 2), atlas.pack(12, 20));
    }
}
