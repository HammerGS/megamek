/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.UIManager;

import com.formdev.flatlaf.FlatDarculaLaf;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenTabsTest {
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

    private static JTabbedPane tabs() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Log", new JPanel());
        tabs.addTab("Units", new JPanel());
        return tabs;
    }

    @Test
    void dotShowsAsTheTabsIconAndHides() {
        JTabbedPane tabs = tabs();
        assertTrue(TokenTabs.dot(tabs, 0, true));
        assertNotNull(tabs.getIconAt(0));
        assertNull(tabs.getIconAt(1));

        assertFalse(TokenTabs.dot(tabs, 0, false));
        assertNull(tabs.getIconAt(0));
    }

    @Test
    void dotGoesOnALabelTabComponent() {
        JTabbedPane tabs = tabs();
        JLabel label = new JLabel("Log");
        tabs.setTabComponentAt(0, label);
        assertTrue(TokenTabs.dot(tabs, 0, true));
        assertNotNull(label.getIcon());
        assertNull(tabs.getIconAt(0));
    }

    @Test
    void dotLeavesATabsOwnIcon() {
        JTabbedPane tabs = tabs();
        Icon own = new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
        tabs.setIconAt(0, own);
        assertFalse(TokenTabs.dot(tabs, 0, true));
        assertSame(own, tabs.getIconAt(0));
    }

    @Test
    void dotSkipsAnOtherTabComponent() {
        JTabbedPane tabs = tabs();
        tabs.setTabComponentAt(0, new JPanel());
        assertFalse(TokenTabs.dot(tabs, 0, true));
        assertNull(tabs.getIconAt(0));
    }

    @Test
    void dotDoesNothingWithAClassicTheme() throws Exception {
        JTabbedPane tabs = tabs();
        TokenTabs.dot(tabs, 0, true);

        UIManager.setLookAndFeel(new FlatDarculaLaf());
        assertFalse(TokenTabs.dot(tabs, 0, true));
        assertNull(tabs.getIconAt(0));
    }

    @Test
    void countShowsAPillAndHidesAtZero() {
        JTabbedPane tabs = tabs();
        assertTrue(TokenTabs.count(tabs, 1, 3, TokenBadge.Tone.WARNING));
        Icon pill = tabs.getIconAt(1);
        assertInstanceOf(TokenTabs.CountIcon.class, pill);
        assertEquals("3", ((TokenTabs.CountIcon) pill).shown());
        assertTrue(pill.getIconWidth() >= pill.getIconHeight());

        assertFalse(TokenTabs.count(tabs, 1, 0, TokenBadge.Tone.WARNING));
        assertNull(tabs.getIconAt(1));
    }

    @Test
    void countCapsWhatItShows() {
        JTabbedPane tabs = tabs();
        TokenTabs.count(tabs, 0, 250, TokenBadge.Tone.ACCENT);
        assertEquals("99+", ((TokenTabs.CountIcon) tabs.getIconAt(0)).shown());
    }

    @Test
    void countReplacesADotAndLeavesATabsOwnIcon() {
        JTabbedPane tabs = tabs();
        TokenTabs.dot(tabs, 0, true);
        assertTrue(TokenTabs.count(tabs, 0, 2, TokenBadge.Tone.ACCENT));
        assertInstanceOf(TokenTabs.CountIcon.class, tabs.getIconAt(0));

        Icon own = new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
        tabs.setIconAt(1, own);
        assertFalse(TokenTabs.count(tabs, 1, 2, TokenBadge.Tone.ACCENT));
        assertSame(own, tabs.getIconAt(1));
    }

    @Test
    void countDoesNothingWithAClassicTheme() throws Exception {
        JTabbedPane tabs = tabs();
        TokenTabs.count(tabs, 0, 4, TokenBadge.Tone.WARNING);

        UIManager.setLookAndFeel(new FlatDarculaLaf());
        assertFalse(TokenTabs.count(tabs, 0, 4, TokenBadge.Tone.WARNING));
        assertNull(tabs.getIconAt(0));
    }
}
