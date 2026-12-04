/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.design.DesignTokens.Mode;
import megamek.client.ui.design.swing.TokenButtons.Size;
import org.junit.jupiter.api.Test;

class TokenSegmentedTest {

    @Test
    void arrowKeysMoveTheSelectionAndNotify() {
        TokenSegmented segmented = new TokenSegmented(Size.COMPACT, "One", "Two");
        List<String> heard = new ArrayList<>();
        segmented.addActionListener(event -> heard.add(event.getActionCommand()));

        move(segmented, 0, "nextSegment");

        assertEquals(1, segmented.getSelectedIndex());
        assertEquals(List.of("Two"), heard);
    }

    @Test
    void arrowKeysSkipADisabledSegment() {
        TokenSegmented segmented = new TokenSegmented(Size.COMPACT, "One", "Two");
        segmented.segment(1).setEnabled(false);
        List<String> heard = new ArrayList<>();
        segmented.addActionListener(event -> heard.add(event.getActionCommand()));

        move(segmented, 0, "nextSegment");

        assertEquals(0, segmented.getSelectedIndex());
        assertEquals(List.of(), heard);
    }

    @Test
    void setSelectedIndexIsSilentWithAFixedMode() {
        TokenSegmented segmented = new TokenSegmented(Size.COMPACT, "One", "Two");
        segmented.setMode(Mode.DARK);
        List<String> heard = new ArrayList<>();
        segmented.addActionListener(event -> heard.add(event.getActionCommand()));

        segmented.setSelectedIndex(1);

        assertEquals(1, segmented.getSelectedIndex());
        assertEquals(List.of(), heard);
    }

    private static void move(TokenSegmented segmented, int from, String action) {
        segmented.segment(from).getActionMap().get(action)
              .actionPerformed(new ActionEvent(segmented.segment(from), ActionEvent.ACTION_PERFORMED, action));
    }
}
