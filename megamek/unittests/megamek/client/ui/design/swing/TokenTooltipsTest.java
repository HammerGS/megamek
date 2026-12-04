/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design.swing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.KeyStroke;

import org.junit.jupiter.api.Test;

class TokenTooltipsTest {
    @Test
    void keyTextJoinsModifiersAndKey() {
        String text = TokenTooltips.keyText(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK));
        assertEquals(InputEvent.getModifiersExText(InputEvent.CTRL_DOWN_MASK) + "+S", text);
    }

    @Test
    void keyTextShowsArrowsAsArrows() {
        String text = TokenTooltips.keyText(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK));
        assertTrue(text.endsWith("+←"), text);
    }

    @Test
    void keyTextOfABareKeyIsTheKey() {
        assertEquals(KeyEvent.getKeyText(KeyEvent.VK_DELETE),
              TokenTooltips.keyText(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0)));
    }

    @Test
    void withKeyKeepsThePlainTooltipText() {
        JButton button = TokenTooltips.withKey(new JButton("Save"), "Save the system",
              KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK));
        assertEquals("Save the system", button.getToolTipText());
        TokenTooltips.Card card = (TokenTooltips.Card) button.getClientProperty(TokenTooltips.CARD);
        assertEquals(TokenTooltips.keyText(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK)),
              card.key());
    }
}
