/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;

import com.badlogic.gdx.Input;
import org.junit.jupiter.api.Test;

class KeysTest {
    /** The OpenGL fallback's LWJGL3 input hands its codes to the stage and the board without a translation. */
    @Test
    void codesMatchTheOpenGlFallbacksInput() throws ReflectiveOperationException {
        for (Class<?>[] pair : new Class<?>[][] { { Keys.class, Input.Keys.class }, { Buttons.class, Input.Buttons.class } }) {
            for (Field own : pair[0].getFields()) {
                assertEquals(pair[1].getField(own.getName()).getInt(null), own.getInt(null), own.getName());
            }
        }
    }

    @Test
    void letterKeysShowTheirCap() {
        assertEquals("A", Keys.letter(Keys.A));
        assertEquals("Z", Keys.letter(Keys.Z));
    }
}
