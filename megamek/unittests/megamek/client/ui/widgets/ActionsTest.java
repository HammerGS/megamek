/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.badlogic.gdx.math.Interpolation;
import org.junit.jupiter.api.Test;

class ActionsTest {
    @Test
    void queuedFadeStartsAtThePreviousStepsFinalAlphaAndThenRemovesTheToast() {
        Group parent = new Group();
        Actor toast = new Actor();
        parent.addActor(toast);
        toast.getColor().a = 0;
        toast.addAction(Actions.sequence(Actions.fadeIn(.5f), Actions.delay(.75f),
              Actions.fadeOut(1), Actions.removeActor()));
        parent.act(.25f);
        assertEquals(.5f, toast.getColor().a);
        parent.act(.25f);
        parent.act(.75f);
        assertEquals(1, toast.getColor().a);
        parent.act(.75f);
        assertEquals(.25f, toast.getColor().a);
        parent.act(.25f);
        assertEquals(0, toast.getColor().a);
        assertTrue(parent.hasChildren());
        parent.act(0);
        assertFalse(parent.hasChildren());
    }

    @Test
    void aDelayGivesOnlyTheRemainingFrameTimeToTheTransition() {
        Actor card = new Actor();
        card.setPosition(20, 10);
        card.addAction(Actions.delay(.5f, Actions.moveTo(60, 50, 1, Interpolation.linear)));
        card.act(.75f);
        assertEquals(30, card.getX());
        assertEquals(20, card.getY());
        card.act(2);
        assertEquals(60, card.getX());
        assertFalse(card.hasActions());
    }
}
