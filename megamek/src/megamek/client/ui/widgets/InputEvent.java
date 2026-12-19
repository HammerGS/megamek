/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Stage-space input. A single event can reach listeners in several local coordinate systems. */
public final class InputEvent extends Event {
    public enum Type {
        touchDown, touchUp, touchDragged, mouseMoved, enter, exit, scrolled, keyDown, keyUp, keyTyped
    }

    private Type type;
    private float stageX;
    private float stageY;
    int pointer = -1;
    int button;
    int keyCode;
    char character;
    float scrollX;
    float scrollY;
    Actor related;
    boolean cancelledPress;

    public InputEvent() {
    }

    InputEvent(Type type, Stage stage) {
        this.type = type;
        setStage(stage);
    }

    InputEvent at(float x, float y, int pointer, int button) {
        stageX = x;
        stageY = y;
        this.pointer = pointer;
        this.button = button;
        return this;
    }

    public Type getType() { return type; }
    public void setType(Type type) { this.type = type; }
    public void setPointer(int pointer) { this.pointer = pointer; }
    public float getStageX() { return stageX; }
    public float getStageY() { return stageY; }
    public boolean isTouchFocusCancel() { return cancelledPress; }
}
