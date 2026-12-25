/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;

import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

class KeysTest {
    @Test
    void keyCodesAreDistinctAndCanIndexTheHostsKeyState() throws IllegalAccessException {
        var codes = new HashSet<Integer>();
        for (var field : Keys.class.getFields()) {
            int code = field.getInt(null);
            assertTrue(code >= Keys.ANY_KEY && code <= Keys.MAX_KEYCODE, field.getName());
            assertTrue(codes.add(code), field.getName());
        }
        assertEquals(-1, Keys.ANY_KEY);
        assertEquals(0, Keys.UNKNOWN);
    }

    @Test
    void buttonsUseTheGlfwCodes() {
        assertEquals(GLFW.GLFW_MOUSE_BUTTON_LEFT, Buttons.LEFT);
        assertEquals(GLFW.GLFW_MOUSE_BUTTON_RIGHT, Buttons.RIGHT);
        assertEquals(GLFW.GLFW_MOUSE_BUTTON_MIDDLE, Buttons.MIDDLE);
    }

    @Test
    void letterKeysShowTheirCap() throws ReflectiveOperationException {
        for (char letter = 'A'; letter <= 'Z'; letter++) {
            String cap = Character.toString(letter);
            assertEquals(cap, Keys.letter(Keys.class.getField(cap).getInt(null)));
        }
        assertThrows(IllegalArgumentException.class, () -> Keys.letter(Keys.SPACE));
    }
}
