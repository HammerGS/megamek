/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.InputProcessor;
import megamek.client.ui.widgets.Stage;

/** A stage as a libGDX input processor, for the windows whose events libGDX still routes. */
public final class GdxInput implements InputProcessor {
    private final Stage stage;

    public GdxInput(Stage stage) {
        this.stage = stage;
    }

    public Stage stage() { return stage; }

    @Override public boolean keyDown(int key) { return stage.keyDown(key); }
    @Override public boolean keyUp(int key) { return stage.keyUp(key); }
    @Override public boolean keyTyped(char character) { return stage.keyTyped(character); }
    @Override public boolean touchDown(int x, int y, int pointer, int button) { return stage.touchDown(x, y, pointer, button); }
    @Override public boolean touchUp(int x, int y, int pointer, int button) { return stage.touchUp(x, y, pointer, button); }
    @Override public boolean touchDragged(int x, int y, int pointer) { return stage.touchDragged(x, y, pointer); }
    @Override public boolean mouseMoved(int x, int y) { return stage.mouseMoved(x, y); }
    @Override public boolean scrolled(float amountX, float amountY) { return stage.scrolled(amountX, amountY); }

    @Override
    public boolean touchCancelled(int x, int y, int pointer, int button) {
        return stage.touchCancelled(x, y, pointer, button);
    }
}
