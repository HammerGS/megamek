/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;

/** The desktop input bridge maps Command to SYM. */
public final class Modifiers {
    private Modifiers() {
    }

    private static boolean pressed(int key) {
        return Gdx.input != null && Gdx.input.isKeyPressed(key);
    }

    public static boolean ctrl() {
        return pressed(Keys.CONTROL_LEFT) || pressed(Keys.CONTROL_RIGHT) || pressed(Keys.SYM);
    }

    public static boolean shift() {
        return pressed(Keys.SHIFT_LEFT) || pressed(Keys.SHIFT_RIGHT);
    }

    public static boolean alt() {
        return pressed(Keys.ALT_LEFT) || pressed(Keys.ALT_RIGHT);
    }
}
