/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import javax.swing.UIManager;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SpecialButtonTest {
    private static String previous;

    @BeforeAll
    static void installTheme() throws Exception {
        previous = UIManager.getLookAndFeel() == null ? null : UIManager.getLookAndFeel().getClass().getName();
        UIManager.setLookAndFeel(new MegaMekDarkLaf());
    }

    @AfterAll
    static void restoreTheme() throws Exception {
        if (previous != null) {
            UIManager.setLookAndFeel(previous);
        }
    }

    @Test
    void newlinesSplitTheLabel() {
        assertArrayEquals(new String[] { "Roleplay", "Engine &", "Journal" },
              TokenButtons.special("Roleplay\nEngine &\nJournal", TokenButtons.Size.REGULAR).lines());
        assertArrayEquals(new String[] { "GM Mode" },
              TokenButtons.special("GM Mode", TokenButtons.Size.REGULAR).lines());
        assertArrayEquals(new String[] { "" }, TokenButtons.special(null, TokenButtons.Size.REGULAR).lines());
    }

    @Test
    void stackedLabelSizesToItsWidestLineAndAllLines() {
        SpecialButton single = TokenButtons.special("Engine &", TokenButtons.Size.REGULAR);
        SpecialButton stacked = TokenButtons.special("Roleplay\nEngine &\nJournal", TokenButtons.Size.REGULAR);
        FontMetrics metrics = stacked.getFontMetrics(stacked.getFont());
        Dimension one = single.getPreferredSize();
        Dimension three = stacked.getPreferredSize();
        int widest = Math.max(metrics.stringWidth("Roleplay"),
              Math.max(metrics.stringWidth("Engine &"), metrics.stringWidth("Journal")));

        assertEquals(one.width - metrics.stringWidth("Engine &") + widest, three.width);
        assertTrue(three.height >= 3 * metrics.getHeight(), "three lines fit: " + three);
        assertTrue(three.height > one.height, "taller than one line: " + one + " vs " + three);
    }

    @Test
    void stackedLinesPaintOnSeparateRowsAndTheBaselineIsTheFirst() {
        SpecialButton button = TokenButtons.special("A\nB", TokenButtons.Size.REGULAR);
        button.setSize(120, 120);
        FontMetrics metrics = button.getFontMetrics(button.getFont());
        int top = (120 - 2 * metrics.getHeight()) / 2;
        assertEquals(top + metrics.getAscent(), button.getBaseline(120, 120));

        BufferedImage image = new BufferedImage(120, 120, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        button.paint(g);
        g.dispose();
        int face = image.getRGB(60, 3);
        assertTrue(rowHasInk(image, face, top, top + metrics.getHeight()), "first line painted");
        assertTrue(rowHasInk(image, face, top + metrics.getHeight(), top + 2 * metrics.getHeight()),
              "second line painted");
    }

    private static boolean rowHasInk(BufferedImage image, int face, int fromY, int toY) {
        for (int y = Math.max(fromY, 8); y < Math.min(toY, image.getHeight() - 8); y++) {
            for (int x = 8; x < image.getWidth() - 8; x++) {
                if (image.getRGB(x, y) != face) {
                    return true;
                }
            }
        }
        return false;
    }
}
