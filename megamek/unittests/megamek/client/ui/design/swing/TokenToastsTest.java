/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertNull;

import javax.swing.JLabel;
import javax.swing.JPanel;

import org.junit.jupiter.api.Test;

class TokenToastsTest {
    @Test
    void ofFindsNothingWithoutAComponent() {
        assertNull(TokenToasts.of(null));
    }

    @Test
    void ofFindsNothingOutsideToasts() {
        JPanel panel = new JPanel();
        JLabel label = new JLabel("Ready");
        panel.add(label);
        assertNull(TokenToasts.of(label));
    }

    @Test
    void ofIgnoresToastsThatArentShowing() {
        JLabel label = new JLabel("Ready");
        JPanel view = new JPanel();
        view.add(label);
        new TokenToasts(view);
        assertNull(TokenToasts.of(label));
    }
}
