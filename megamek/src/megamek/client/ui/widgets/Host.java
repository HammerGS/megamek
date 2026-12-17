/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** The window behind a stage: its held keys, clipboard and pointer shape. Each renderer supplies its own. */
public interface Host {
    /** Whether a {@link Keys} key is down, whichever view received its press. */
    boolean keyPressed(int key);

    /** Null or empty when the clipboard holds no text. */
    String clipboard();

    void clipboard(String text);

    void cursor(Cursor shape);

    /** The window's size in the pixels of its pointer events. A new stage covers it. */
    int width();

    int height();

    /** Command on macOS arrives as {@link Keys#SYM}. */
    default boolean ctrl() {
        return keyPressed(Keys.CONTROL_LEFT) || keyPressed(Keys.CONTROL_RIGHT) || keyPressed(Keys.SYM);
    }

    default boolean shift() {
        return keyPressed(Keys.SHIFT_LEFT) || keyPressed(Keys.SHIFT_RIGHT);
    }

    default boolean alt() {
        return keyPressed(Keys.ALT_LEFT) || keyPressed(Keys.ALT_RIGHT);
    }
}
