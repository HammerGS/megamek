/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.badlogic.gdx.Input;
import org.junit.jupiter.api.Test;

class SplitPaneTest {
    private SplitPane split(Actor top, Actor bottom) {
        Drawable handle = mock(Drawable.class);
        when(handle.getMinHeight()).thenReturn(9f);
        var skin = new Skin();
        skin.add("split", new SplitPane.SplitPaneStyle(handle));
        var pane = new SplitPane(top, bottom, skin, "split");
        pane.setSize(111, 100);
        pane.setMinSplitAmount(.15f);
        pane.setMaxSplitAmount(.75f);
        return pane;
    }

    @Test
    void sharesShortfallWhenMinimumsConflict() {
        var top = new Actor();
        top.setSize(60, 42);
        var bottom = new Actor();
        bottom.setSize(75, 50);
        var pane = split(top, bottom);
        assertEquals(101, pane.getMinHeight());
        assertEquals(75, pane.getPrefWidth());
        pane.setSplitAmount(.3f);
        pane.validate();
        assertEquals(41, top.getHeight());
        assertEquals(59, top.getY());
        assertEquals(50, bottom.getHeight());
    }

    @Test
    void draggingStartsOnDividerAndClampsEvenOutsideThePanel() {
        var stage = StageTest.stage();
        var pane = split(new Widget(), new Widget());
        stage.addActor(pane);
        assertFalse(stage.touchDown(32, 60, 0, Input.Buttons.LEFT));
        assertTrue(stage.touchDown(32, 50, 0, Input.Buttons.LEFT));
        stage.touchDragged(32, -100, 0);
        pane.validate();
        assertEquals(.75f, pane.getSplitAmount());
        assertEquals(68, pane.getChild(0).getHeight());
        stage.cancelTouchFocus();
        assertTrue(stage.touchDown(32, 26, 0, Input.Buttons.LEFT));
        stage.touchDragged(32, 120, 0);
        pane.validate();
        assertEquals(.15f, pane.getSplitAmount());
    }
}
