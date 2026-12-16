/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class TooltipsTest {
    private Stage stage() {
        Stage stage = StageTest.stage();
        when(stage.getViewport().getWorldWidth()).thenReturn(400f);
        when(stage.getViewport().getWorldHeight()).thenReturn(250f);
        return stage;
    }

    @Test
    void pendingTooltipTracksMotionAndStaysInsideTheViewport() {
        Stage stage = stage();
        var owner = new Actor();
        stage.addActor(owner);
        Container<Actor> box = new Container<>(new Actor()).size(80, 30);
        var tips = stage.getTooltips();
        var enter = new InputEvent(InputEvent.Type.enter, stage).at(50, 60, -1, -1);
        tips.request(owner, box, enter, .5f);
        stage.act(.25f);
        assertFalse(box.hasParent());
        tips.move(box, enter.at(395, 5, -1, -1));
        stage.act(.25f);
        assertTrue(box.hasParent());
        assertEquals(300, box.getX());
        assertEquals(24, box.getY());
        assertFalse(box.isTouchable());
        owner.setVisible(false);
        stage.act(.1f);
        assertFalse(box.hasParent());
    }

    @Test
    void leavingBeforeTheDelayAndClosingAWindowCancelPendingTips() {
        var stage = stage();
        Actor owner = new Actor();
        stage.addActor(owner);
        Container<Actor> box = new Container<>(new Actor()).size(80, 30);
        var enter = new InputEvent(InputEvent.Type.enter, stage).at(50, 60, -1, -1);
        stage.getTooltips().request(owner, box, enter, .5f);
        stage.getTooltips().hide(box);
        stage.act(1);
        assertFalse(box.hasParent());
        stage.getTooltips().request(owner, box, enter, .5f);
        stage.dispose();
        stage.act(1);
        assertFalse(box.hasParent());
    }
}
