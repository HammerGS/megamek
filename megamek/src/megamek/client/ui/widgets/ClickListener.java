/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Input.Buttons;

/** A click belongs to the original pointer, button and control, even on a shared row. */
public class ClickListener extends InputListener {
    public static final float PRESSED_SECONDS = .1f;
    private static final float SLOP = 14;
    private final int button;
    private int pointer = -1;
    private float downX;
    private float downY;
    private boolean inSlop;
    private boolean pressed;
    private boolean over;
    private int taps;
    private long lastTap;
    private long tapInterval = 400_000_000L;
    private long pressedUntil;

    public ClickListener() {
        this(Buttons.LEFT);
    }

    public ClickListener(int button) {
        this.button = button;
    }

    public boolean isPressed() { return pressed; }
    public boolean isOver() { return over || pressed; }
    public int getTapCount() { return taps; }
    public void setTapCount(int count) { taps = count; }
    public void setTapCountInterval(float seconds) { tapInterval = (long) (seconds * 1_000_000_000L); }

    boolean showPressed() {
        return pressed || System.nanoTime() < pressedUntil;
    }

    @Override
    public boolean touchDown(InputEvent event, float x, float y, int pointer, int pressedButton) {
        if (this.pointer != -1 || (button != -1 && button != pressedButton)) {
            return false;
        }
        this.pointer = pointer;
        downX = x;
        downY = y;
        inSlop = true;
        pressed = true;
        pressedUntil = System.nanoTime() + (long) (PRESSED_SECONDS * 1_000_000_000L);
        return true;
    }

    private boolean inside(InputEvent event, float x, float y) {
        inSlop &= Math.abs(x - downX) < SLOP && Math.abs(y - downY) < SLOP;
        Actor owner = event.getListenerActor();
        return inSlop || (owner != null && owner.isAscendantOf(owner.hit(x, y, true)));
    }

    @Override
    public void touchDragged(InputEvent event, float x, float y, int pointer) {
        if (pointer == this.pointer) {
            pressed = inside(event, x, y);
        }
    }

    @Override
    public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
        if (pointer != this.pointer) {
            return;
        }
        this.pointer = -1;
        pressed = false;
        if (event.isTouchFocusCancel() || !inside(event, x, y)) {
            pressedUntil = 0;
            return;
        }
        long now = System.nanoTime();
        taps = now - lastTap > tapInterval ? 1 : taps + 1;
        lastTap = now;
        clicked(event, x, y);
    }

    public void clicked(InputEvent event, float x, float y) {
    }

    @Override
    public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
        if (pointer == -1) {
            over = true;
        }
    }

    @Override
    public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
        if (pointer == -1) {
            over = false;
        }
    }
}
