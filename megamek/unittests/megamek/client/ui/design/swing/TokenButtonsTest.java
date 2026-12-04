/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import javax.swing.JButton;
import javax.swing.JToggleButton;
import javax.swing.UIManager;
import javax.swing.plaf.metal.MetalLookAndFeel;

import com.formdev.flatlaf.FlatDarculaLaf;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenButtonsTest {
    private static String previous;

    @BeforeAll
    static void rememberTheme() {
        previous = UIManager.getLookAndFeel() == null ? null : UIManager.getLookAndFeel().getClass().getName();
    }

    @BeforeEach
    void installTheme() throws Exception {
        UIManager.setLookAndFeel(new MegaMekDarkLaf());
    }

    @AfterAll
    static void restoreTheme() throws Exception {
        if (previous != null) {
            UIManager.setLookAndFeel(previous);
        }
    }

    @Test
    void primaryStyleGivesTheMainActionThePrimaryFaceOnlyWithAMegaMekTheme() throws Exception {
        JButton plain = new JButton("OK");
        JButton primary = TokenButtons.primaryStyle(new JButton("OK"));
        assertNotEquals(plain.getBackground(), primary.getBackground());
        assertEquals(plain.getFont(), primary.getFont());
        assertEquals(plain.getPreferredSize(), primary.getPreferredSize());

        UIManager.setLookAndFeel(new FlatDarculaLaf());
        plain = new JButton("OK");
        primary = TokenButtons.primaryStyle(new JButton("OK"));
        assertEquals(plain.getBackground(), primary.getBackground());
        assertEquals(plain.getForeground(), primary.getForeground());
    }

    @Test
    void gameMasterStyleMarksTheButtonInTheGameMastersColor() {
        JToggleButton toggle = TokenButtons.gameMasterStyle(new JToggleButton("GM mode"));
        assertInstanceOf(TokenButtons.GameMasterIcon.class, toggle.getIcon());
        assertEquals(TokenDialogPane.token("status.gamemaster"), TokenButtons.GameMasterIcon.color(toggle));

        toggle.setSelected(true);
        assertEquals(UIManager.getColor("ToggleButton.selectedForeground"),
              TokenButtons.GameMasterIcon.color(toggle));
    }

    @Test
    void gameMasterStyleOnlyShowsWithAMegaMekTheme() throws Exception {
        JToggleButton toggle = TokenButtons.gameMasterStyle(new JToggleButton("GM mode"));

        UIManager.setLookAndFeel(new MetalLookAndFeel());
        toggle.updateUI();
        assertNull(toggle.getIcon());

        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        toggle.updateUI();
        assertInstanceOf(TokenButtons.GameMasterIcon.class, toggle.getIcon());

        UIManager.setLookAndFeel(new MetalLookAndFeel());
        assertNull(TokenButtons.gameMasterStyle(new JToggleButton("GM mode")).getIcon());
    }
}
