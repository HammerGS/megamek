/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.concurrent.Executor;

/**
 * The window behind a stage: its keys, pointer, clipboard, size, frame clock and task queue. Each renderer supplies
 * its own.
 */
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

    /** The window's size in the pixels it draws, which a dense display has more of than {@link #width()}. */
    int pixelWidth();

    int pixelHeight();

    /** The monitor's content scale: how much larger than 96 dpi the system wants things drawn. */
    float contentScale();

    /** Seconds the last frame took. */
    float delta();

    /** Frames the window drew in the last second. */
    int framesPerSecond();

    /** The most frames the window draws in a second from now on; 0 leaves the pace to vertical sync. */
    void frameCap(int framesPerSecond);

    /** Asks the window system for a client area of this size, in its screen coordinates. */
    void resize(int width, int height);

    /** Closes the window once the frame in progress ends. */
    void exit();

    /** The pointer in the pixels of the window's pointer events, y down. */
    int pointerX();

    int pointerY();

    /** Whether a {@link Buttons} button is down. */
    boolean buttonPressed(int button);

    /** Whether any pointer button is down. */
    boolean touched();

    /** Who the window's keys and pointer go to from now on; null for no one. */
    void input(InputProcessor receiver);

    InputProcessor input();

    /**
     * The queue of the window's own thread, for any thread: work handed to it runs there before a later frame, in
     * order. Hold it to hand a result back from another thread; a window that has closed drops what it is handed.
     */
    Executor tasks();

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
