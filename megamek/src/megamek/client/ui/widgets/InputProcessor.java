/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/**
 * Receives a window's keys and pointer, in the pixels of its pointer events, y down. Each method answers whether it
 * used the event; one that is not overridden uses none.
 */
public interface InputProcessor {
    /** A {@link Keys} key went down. */
    default boolean keyDown(int key) { return false; }

    default boolean keyUp(int key) { return false; }

    /** A character was typed, repeats included. */
    default boolean keyTyped(char character) { return false; }

    /** A {@link Buttons} button went down. */
    default boolean touchDown(int x, int y, int pointer, int button) { return false; }

    default boolean touchUp(int x, int y, int pointer, int button) { return false; }

    /** The press ended without a release, as when the window loses the pointer. */
    default boolean touchCancelled(int x, int y, int pointer, int button) { return false; }

    /** The pointer moved with a button down. */
    default boolean touchDragged(int x, int y, int pointer) { return false; }

    /** The pointer moved with no button down. */
    default boolean mouseMoved(int x, int y) { return false; }

    default boolean scrolled(float amountX, float amountY) { return false; }
}
