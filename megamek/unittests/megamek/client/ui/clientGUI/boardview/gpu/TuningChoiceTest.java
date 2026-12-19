/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.AtomicInteger;

import megamek.client.ui.widgets.Table;
import org.junit.jupiter.api.Test;

class TuningChoiceTest {
    @Test
    void thePopupAndTheSettingsRowShareOneSelection() {
        var changes = new AtomicInteger();
        var row = new TuningChoice<>("display", new String[] { "Windowed", "Fullscreen" }, changes::incrementAndGet);
        var page = new Table();
        page.add(row);
        assertSame(row, page.findActor("display"));
        assertEquals("Windowed", row.getSelected());
        row.setSelected("Fullscreen");
        row.setSelectedIndex(1);
        assertEquals(1, changes.get());
        assertEquals(row.items().get(1), row.getSelected());
        // An unavailable setting can still be synchronized with a preset.
        row.setDisabled(true);
        row.setSelectedIndex(0);
        assertEquals(2, changes.get());
        assertEquals("Windowed", row.getSelected());
    }
}
