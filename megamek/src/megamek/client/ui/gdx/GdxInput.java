/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import megamek.client.ui.widgets.InputProcessor;

/** A window's input receiver as a libGDX input processor, for the windows whose events libGDX routes. */
final class GdxInput implements com.badlogic.gdx.InputProcessor {
    final InputProcessor receiver;

    GdxInput(InputProcessor receiver) {
        this.receiver = receiver;
    }

    @Override public boolean keyDown(int key) { return receiver.keyDown(key); }
    @Override public boolean keyUp(int key) { return receiver.keyUp(key); }
    @Override public boolean keyTyped(char character) { return receiver.keyTyped(character); }
    @Override public boolean touchDown(int x, int y, int pointer, int button) { return receiver.touchDown(x, y, pointer, button); }
    @Override public boolean touchUp(int x, int y, int pointer, int button) { return receiver.touchUp(x, y, pointer, button); }
    @Override public boolean touchDragged(int x, int y, int pointer) { return receiver.touchDragged(x, y, pointer); }
    @Override public boolean mouseMoved(int x, int y) { return receiver.mouseMoved(x, y); }
    @Override public boolean scrolled(float amountX, float amountY) { return receiver.scrolled(amountX, amountY); }

    @Override
    public boolean touchCancelled(int x, int y, int pointer, int button) {
        return receiver.touchCancelled(x, y, pointer, button);
    }
}
