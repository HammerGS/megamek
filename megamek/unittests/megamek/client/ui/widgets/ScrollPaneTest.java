/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.math.Rectangle;
import org.junit.jupiter.api.Test;

class ScrollPaneTest {
    private final Stage stage = StageTest.stage();
    private final WidgetGroup rows = new WidgetGroup() {
        @Override public float getPrefWidth() { return 400; }
        @Override public float getPrefHeight() { return 600; }
    };

    private ScrollPane pane() {
        var skin = new Skin();
        var style = new ScrollPane.ScrollPaneStyle();
        style.vScrollKnob = new TextureRegionDrawable(new TextureRegion(mock(Texture.class)));
        style.vScrollKnob.setMinWidth(8);
        style.vScrollKnob.setMinHeight(12);
        style.hScrollKnob = style.vScrollKnob;
        skin.add("list", style);
        var pane = new ScrollPane(rows, skin, "list");
        stage.addActor(pane);
        pane.setSize(100, 100);
        pane.setFadeScrollBars(false);
        pane.validate();
        return pane;
    }

    @Test
    void wheelMovesVirtualRowsAndPickingTogetherWithinTheViewport() {
        var pane = pane();
        assertEquals(92, rows.getWidth());
        assertEquals(new Rectangle(0, 500, 92, 100), rows.getCullingArea());
        stage.setScrollFocus(rows);
        assertTrue(stage.scrolled(0, 1));
        assertEquals(22.5f, pane.getScrollY());
        pane.act(.02f);
        assertEquals(4, pane.getVisualScrollY());
        assertEquals(-496, rows.getY());
        assertEquals(496, rows.getCullingArea().y);
        pane.updateVisualScroll();
        assertEquals(-477, rows.getY());
        assertSame(rows, pane.hit(33, 0, true));
        assertNull(pane.hit(33, -1, true));
        assertNull(pane.hit(33, 101, true));
    }

    @Test
    void pressingContentRevealsTheOverlayUntilItFades() {
        var pane = pane();
        pane.setScrollbarsOnTop(true);
        pane.setFadeScrollBars(true);
        assertSame(rows, stage.hit(95, 95, true));
        assertFalse(stage.touchDown(10, 50, 0, 0), "the row still receives its press");
        stage.touchDragged(10, 4, 0);
        pane.act(.55f);
        assertSame(pane, stage.hit(95, 95, true));
        assertFalse(pane.isDragging());
        stage.touchUp(10, 4, 0, 0);
        pane.act(2);
        assertSame(rows, stage.hit(95, 95, true));
    }

    @Test
    void overlaidThumbCapturesPressAndDragOutsideTheClip() {
        var pane = pane();
        pane.setScrollbarsOnTop(true);
        pane.validate();
        assertEquals(100, rows.getWidth());
        assertSame(pane, stage.hit(95, 95, true));
        assertTrue(stage.touchDown(95, 95, 0, 0));
        assertSame(pane, stage.getScrollFocus());
        assertTrue(pane.isDragging());
        stage.touchDragged(120, -20, 0);
        assertEquals(500, pane.getScrollY());
        assertEquals(0, rows.getY());
        stage.cancelTouchFocus();
        assertFalse(pane.isDragging());
        assertTrue(stage.touchDown(95, 86, 0, 0));
        assertEquals(400, pane.getScrollY());
        stage.touchUp(95, 86, 0, 0);
    }

    @Test
    void aShorterListClearsTheThumbAndResetsBothPositions() {
        var pane = pane();
        pane.setScrollPercentY(1);
        pane.updateVisualScroll();
        assertEquals(500, pane.getVisualScrollY());
        var replacement = new WidgetGroup();
        pane.setActor(replacement);
        pane.validate();
        assertNull(rows.getStage());
        assertEquals(0, pane.getScrollY());
        assertEquals(0, pane.getVisualScrollY());
        assertFalse(pane.isScrollY());
        assertEquals(new Rectangle(0, 0, 100, 100), replacement.getCullingArea());
    }

    @Test
    void horizontalStripKeepsItsOwnRailAndAcceptsBothWheelDirections() {
        var pane = pane();
        pane.setAxis(ScrollPane.Axis.HORIZONTAL);
        pane.validate();
        assertEquals(12, rows.getY());
        assertEquals(88, rows.getHeight());
        stage.setScrollFocus(pane);
        stage.scrolled(0, 1);
        stage.scrolled(1, 0);
        assertEquals(45, pane.getScrollX());
        pane.scrollTo(120, 0, 2, 8, true, false);
        pane.updateVisualScroll();
        assertEquals(-71, rows.getX());
        assertEquals(new Rectangle(71, 0, 100, 88), rows.getCullingArea());
    }
}
