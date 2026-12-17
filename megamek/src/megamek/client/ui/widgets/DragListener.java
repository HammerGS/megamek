/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Input.Buttons;

/** Start a drag only after moving beyond the handle's click tolerance. */
public class DragListener extends InputListener {
    private float threshold = 14;
    private float downX;
    private float downY;
    private int pointer = -1;
    private boolean dragging;

    public void setTapSquareSize(float size) { threshold = size; }
    public float getTouchDownX() { return downX; }
    public float getTouchDownY() { return downY; }

    @Override
    public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
        if (button != Buttons.LEFT || this.pointer != -1) {
            return false;
        }
        this.pointer = pointer;
        downX = x;
        downY = y;
        return true;
    }

    @Override
    public void touchDragged(InputEvent event, float x, float y, int pointer) {
        if (this.pointer != pointer) {
            return;
        }
        if (!dragging && (Math.abs(x - downX) > threshold || Math.abs(y - downY) > threshold)) {
            dragging = true;
            dragStart(event, x, y, pointer);
        }
        if (dragging) {
            drag(event, x, y, pointer);
        }
    }

    @Override
    public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
        if (this.pointer == pointer) {
            boolean drop = dragging;
            cancel();
            if (drop) {
                dragStop(event, x, y, pointer);
            }
        }
    }

    public void cancel() {
        pointer = -1;
        dragging = false;
    }

    public void dragStart(InputEvent event, float x, float y, int pointer) { }
    public void drag(InputEvent event, float x, float y, int pointer) { }
    public void dragStop(InputEvent event, float x, float y, int pointer) { }
}
