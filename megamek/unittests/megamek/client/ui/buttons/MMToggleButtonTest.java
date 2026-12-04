/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.buttons;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.UIManager;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.FlatDarculaLaf;
import megamek.client.ui.design.swing.MegaMekDarkLaf;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MMToggleButtonTest {
    private static String previous;

    @BeforeAll
    static void rememberTheme() {
        previous = UIManager.getLookAndFeel() == null ? null : UIManager.getLookAndFeel().getClass().getName();
    }

    @AfterAll
    static void restoreTheme() throws Exception {
        if (previous != null) {
            UIManager.setLookAndFeel(previous);
        }
    }

    @Test
    void classicThemeMarksTheSelection() throws Exception {
        UIManager.setLookAndFeel(new FlatDarculaLaf());
        MMToggleButton button = new MMToggleButton("Overtime");
        assertTrue(button.getText().contains("\u2717"));
        assertTrue(button.getText().endsWith("Overtime"));
        assertNotNull(button.getClientProperty(FlatClientProperties.STYLE));

        button.setSelected(true);
        assertTrue(button.getText().contains("\u2713"));
        assertTrue(button.getText().endsWith("Overtime"));
    }

    @Test
    void megaMekThemeShowsThePlainText() throws Exception {
        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        MMToggleButton button = new MMToggleButton("Overtime", true);
        assertEquals("Overtime", button.getText());
        assertNull(button.getClientProperty(FlatClientProperties.STYLE));
    }

    @Test
    void themeChangeAddsAndRemovesTheMarks() throws Exception {
        UIManager.setLookAndFeel(new FlatDarculaLaf());
        MMToggleButton button = new MMToggleButton("Overtime");
        String marked = button.getText();

        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        button.updateUI();
        assertEquals("Overtime", button.getText());

        UIManager.setLookAndFeel(new FlatDarculaLaf());
        button.updateUI();
        assertEquals(marked, button.getText());
    }

    @Test
    void themeChangeKeepsACallersStyle() throws Exception {
        UIManager.setLookAndFeel(new FlatDarculaLaf());
        MMToggleButton button = new MMToggleButton("Overtime");
        button.putClientProperty(FlatClientProperties.STYLE, "font: bold");

        UIManager.setLookAndFeel(new MegaMekDarkLaf());
        button.updateUI();
        assertEquals("font: bold", button.getClientProperty(FlatClientProperties.STYLE));
        assertNotEquals("", button.getText());
    }
}
