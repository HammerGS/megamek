/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import org.megamek.render.math.Vector2;

/** Dispatch pointer input in the listener's coordinates, even when a child was hit. */
public class InputListener implements EventListener {
    @Override
    public boolean handle(Event event) {
        if (!(event instanceof InputEvent input)) {
            return false;
        }
        return switch (input.getType()) {
            case keyDown -> keyDown(input, input.keyCode);
            case keyUp -> keyUp(input, input.keyCode);
            case keyTyped -> keyTyped(input, input.character);
            default -> pointer(input);
        };
    }

    private boolean pointer(InputEvent event) {
        Vector2 point = new Vector2(event.getStageX(), event.getStageY());
        Actor node = event.getListenerActor();
        if (node != null) {
            node.stageToLocalCoordinates(point);
        }
        float x = point.x;
        float y = point.y;
        switch (event.getType()) {
            case touchDown -> { return touchDown(event, x, y, event.pointer, event.button); }
            case touchUp -> touchUp(event, x, y, event.pointer, event.button);
            case touchDragged -> touchDragged(event, x, y, event.pointer);
            case mouseMoved -> { return mouseMoved(event, x, y); }
            case scrolled -> { return scrolled(event, x, y, event.scrollX, event.scrollY); }
            case enter -> enter(event, x, y, event.pointer, event.related);
            case exit -> exit(event, x, y, event.pointer, event.related);
            default -> { return false; }
        }
        return event.getType() == InputEvent.Type.touchUp || event.getType() == InputEvent.Type.touchDragged;
    }

    public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) { return false; }
    public void touchUp(InputEvent event, float x, float y, int pointer, int button) { }
    public void touchDragged(InputEvent event, float x, float y, int pointer) { }
    public boolean mouseMoved(InputEvent event, float x, float y) { return false; }
    public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY) { return false; }
    public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) { }
    public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) { }
    public boolean keyDown(InputEvent event, int keyCode) { return false; }
    public boolean keyUp(InputEvent event, int keyCode) { return false; }
    public boolean keyTyped(InputEvent event, char character) { return false; }
}
