/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.math.Interpolation;

/**
 * One pending or visible tooltip per stage. The HUD clock drives the delay so a
 * closed window cannot receive a callback from a background timer.
 */
public final class Tooltips {
    private static final float EDGE = 7;
    private static final float OFFSET_X = 15;
    private static final float OFFSET_Y = 19;
    private static final float FOLLOW_UP_SECONDS = 1.5f;
    private final Stage stage;
    private Actor owner;
    private Container<?> box;
    private float delay;
    private float followUp;
    private float x;
    private float y;

    Tooltips(Stage stage) {
        this.stage = stage;
    }

    public void request(Actor control, Container<?> content, InputEvent event, float seconds) {
        if (box != null) {
            hide();
        }
        owner = control;
        box = content;
        box.setTouchable(Touchable.disabled);
        delay = followUp > 0 ? 0 : seconds;
        move(content, event);
        if (delay <= 0) {
            show();
        }
    }

    public void move(Container<?> content, InputEvent event) {
        if (box == content && !box.hasParent()) {
            x = event.getStageX();
            y = event.getStageY();
        }
    }

    void act(float delta) {
        followUp = Math.max(0, followUp - delta);
        if (box == null) {
            return;
        }
        if (owner.getStage() != stage || !owner.ascendantsVisible()) {
            hide();
        } else if (!box.hasParent()) {
            delay -= delta;
            if (delay <= 0) {
                show();
            }
        } else if (box.needsLayout()) {
            place();
        }
    }

    private void place() {
        box.pack();
        float left = x + OFFSET_X;
        float bottom = y - OFFSET_Y - box.getHeight();
        if (bottom < EDGE) {
            bottom = y + OFFSET_Y;
        }
        if (left + box.getWidth() > stage.getWidth() - EDGE) {
            left = x - OFFSET_X - box.getWidth();
        }
        box.setPosition(Math.max(EDGE, Math.min(left, stage.getWidth() - EDGE - box.getWidth())),
              Math.max(EDGE, Math.min(bottom, stage.getHeight() - EDGE - box.getHeight())));
    }

    private void show() {
        place();
        box.clearActions();
        box.getColor().a = .2f;
        box.addAction(Actions.fadeIn(.15f, Interpolation.pow2Out));
        stage.addActor(box);
    }

    public void hide(Container<?> content) {
        if (box == content) {
            hide();
        }
    }

    public void hide() {
        if (box == null) {
            return;
        }
        var old = box;
        owner = null;
        box = null;
        if (old.hasParent()) {
            old.clearActions();
            old.remove();
            followUp = FOLLOW_UP_SECONDS;
        }
    }
}
