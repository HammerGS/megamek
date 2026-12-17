/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

import com.badlogic.gdx.math.Matrix4;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class StageTest {
    /** A window whose held keys and clipboard a test sets. */
    static final class Window implements Host {
        final Set<Integer> held = new HashSet<>();
        String clipboard;

        @Override public boolean keyPressed(int key) { return held.contains(key); }
        @Override public String clipboard() { return clipboard; }
        @Override public void clipboard(String text) { clipboard = text; }
        @Override public void cursor(Cursor shape) { }
        @Override public int width() { return 0; }
        @Override public int height() { return 0; }
        @Override public int pixelWidth() { return 0; }
        @Override public int pixelHeight() { return 0; }
        @Override public float contentScale() { return 1; }
        @Override public float delta() { return 0; }
        @Override public int framesPerSecond() { return 0; }
        @Override public void frameCap(int framesPerSecond) { }
        @Override public void resize(int width, int height) { }
        @Override public void exit() { }
        @Override public int pointerX() { return 0; }
        @Override public int pointerY() { return 0; }
        @Override public boolean buttonPressed(int button) { return false; }
        @Override public boolean touched() { return false; }
        @Override public void input(InputProcessor receiver) { }
        @Override public InputProcessor input() { return null; }
        @Override public Executor tasks() { return Runnable::run; }
    }

    /** Pointer positions are given in stage units. */
    static Stage stage() {
        return new Stage(mock(Batch.class), new Window()) {
            @Override
            public Vector2 screenToStageCoordinates(Vector2 point) {
                return point;
            }
        };
    }

    @Test
    void captureThenBubbleFollowsOriginalRouteWhenPopupCloses() {
        var stage = stage();
        Group popup = new Group();
        Actor item = new Actor();
        stage.addActor(popup);
        popup.addActor(item);
        var calls = new ArrayList<String>();
        stage.addCaptureListener(event -> calls.add("outer"));
        popup.addCaptureListener(event -> calls.add("inner"));
        item.addListener(event -> {
            assertSame(item, event.getTarget());
            assertTrue(event.isHandled());
            popup.remove();
            return calls.add("item");
        });
        popup.addListener(event -> calls.add("popup"));
        stage.addListener(event -> {
            event.cancel();
            return calls.add("stage");
        });
        assertTrue(item.fire(new Event()));
        assertEquals(List.of("outer", "inner", "item", "popup", "stage"), calls);
        assertNull(item.getStage());
    }

    @Test
    void childCoordinatesRoundTripThroughRotationAndScaleAndRespectZOrder() {
        var stage = stage();
        var group = new Group();
        group.setBounds(33, 24, 100, 100);
        group.setOrigin(50, 50);
        group.setRotation(90);
        group.setScaleY(.5f);
        stage.addActor(group);
        Actor first = new Actor();
        Actor last = new Actor();
        for (Actor child : List.of(first, last)) {
            child.setBounds(12, 30, 40, 15);
            group.addActor(child);
        }
        Vector2 point = last.localToStageCoordinates(new Vector2(4, 8));
        assertSame(last, stage.hit(point.x, point.y, true));
        first.toFront();
        assertSame(first, stage.hit(point.x, point.y, true));
        first.setTouchable(Touchable.disabled);
        assertSame(last, stage.hit(point.x, point.y, true));
        assertSame(first, stage.hit(point.x, point.y, false));
        Vector2 local = first.stageToLocalCoordinates(point);
        assertEquals(4, local.x, .001f);
        assertEquals(8, local.y, .001f);
    }

    @Test
    void captureFollowsThePressedPointerOutsideAndRemovalCancelsExactlyOnce() {
        Stage stage = stage();
        Group panel = new Group();
        Actor child = new Actor();
        panel.setPosition(30, 40);
        child.setBounds(5, 5, 20, 20);
        stage.addActor(panel);
        panel.addActor(child);
        List<String> calls = new ArrayList<>();
        panel.addListener(new InputListener() {
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
                assertSame(child, event.getTarget());
                assertEquals(10, x);
                assertEquals(10, y);
                return true;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer) {
                calls.add("drag " + x);
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
                calls.add(event.isTouchFocusCancel() ? "cancel" : "release");
            }
        });
        stage.setKeyboardFocus(child);
        stage.setScrollFocus(panel);
        assertTrue(stage.touchDown(40, 50, 1, 0));
        assertFalse(stage.touchDragged(101, 60, 2));
        assertTrue(stage.touchDragged(101, 60, 1));
        panel.remove();
        assertNull(stage.getKeyboardFocus());
        assertNull(stage.getScrollFocus());
        assertFalse(stage.touchUp(101, 60, 1, 0));
        assertEquals(List.of("drag 71.0", "cancel"), calls);
    }

    @Test
    void blurCanCloseAFieldWithoutASecondBlurOrStealingWheelFocus() {
        Stage stage = stage();
        Actor wheel = new Actor();
        Actor field = new Actor();
        stage.addActor(wheel);
        stage.addActor(field);
        List<Boolean> changes = new ArrayList<>();
        field.addListener(new FocusListener() {
            @Override
            public void keyboardFocusChanged(FocusEvent event, Actor actor, boolean focused) {
                changes.add(focused);
                if (!focused) {
                    actor.remove();
                }
            }
        });
        stage.setScrollFocus(wheel);
        stage.setKeyboardFocus(field);
        stage.setKeyboardFocus(wheel);
        assertEquals(List.of(true, false), changes);
        assertSame(wheel, stage.getKeyboardFocus());
        assertSame(wheel, stage.getScrollFocus());
    }

    @Test
    void closingAPanelKeepsFocusRestoredByItsBlurHandlers() {
        var stage = stage();
        var trigger = new Actor();
        var panel = new Group();
        var field = new Actor();
        stage.addActor(trigger);
        stage.addActor(panel);
        panel.addActor(field);
        field.addListener(new FocusListener() {
            @Override
            public void keyboardFocusChanged(FocusEvent event, Actor actor, boolean focused) {
                if (!focused) {
                    stage.setKeyboardFocus(trigger);
                }
            }

            @Override
            public void scrollFocusChanged(FocusEvent event, Actor actor, boolean focused) {
                if (!focused) {
                    stage.setScrollFocus(trigger);
                }
            }
        });
        stage.setKeyboardFocus(field);
        stage.setScrollFocus(field);
        panel.remove();
        assertSame(trigger, stage.getKeyboardFocus());
        assertSame(trigger, stage.getScrollFocus());
    }

    @Test
    void aBlurHandlerMayRemoveTheNextFieldBeforeItReceivesFocus() {
        var stage = stage();
        var first = new Actor();
        var next = new Actor();
        stage.addActor(first);
        stage.addActor(next);
        first.addListener(new FocusListener() {
            @Override
            public void keyboardFocusChanged(FocusEvent event, Actor actor, boolean focused) {
                if (!focused) {
                    next.remove();
                }
            }
        });
        stage.setKeyboardFocus(first);
        assertFalse(stage.setKeyboardFocus(next));
        assertNull(stage.getKeyboardFocus());
    }

    @Test
    void stationaryMouseRechecksTheTargetEveryFrame() {
        Stage stage = stage();
        Actor item = new Actor();
        item.setBounds(0, 0, 40, 40);
        stage.addActor(item);
        List<InputEvent.Type> events = new ArrayList<>();
        item.addListener(event -> events.add(((InputEvent) event).getType()));
        stage.mouseMoved(2, 2);
        stage.act(0);
        stage.act(0);
        item.moveBy(3, 0);
        stage.act(0);
        assertEquals(List.of(InputEvent.Type.mouseMoved, InputEvent.Type.enter, InputEvent.Type.exit), events);
    }

    @Test
    void actionCanRemoveASiblingAndDeferNewWorkUntilTheNextFrame() {
        var group = new Group();
        Actor first = new Actor();
        Actor second = new Actor();
        group.addActor(first);
        group.addActor(second);
        var calls = new ArrayList<Integer>();
        first.addAction((actor, dt) -> {
            second.remove();
            first.addAction((ignored, elapsed) -> calls.add(3));
            return calls.add(1);
        });
        second.addAction((actor, dt) -> calls.add(2));
        group.act(.1f);
        assertEquals(List.of(1), calls);
        group.act(.1f);
        assertEquals(List.of(1, 3), calls);
        assertFalse(first.hasActions());
    }

    @Test
    void theStageShowsItsUnitsAsACameraCentredOnItDid() {
        Batch batch = mock(Batch.class);
        var stage = new Stage(batch, new Window());
        stage.resize(2561, 1439, 1 / 1.5f);
        stage.draw();
        var shown = ArgumentCaptor.forClass(Affine.class);
        verify(batch).setProjection(shown.capture());
        float w = stage.getWidth();
        float h = stage.getHeight();
        var camera = new Matrix4().setToOrtho(-w / 2, w / 2, -h / 2, h / 2, 0, 100).translate(-(w / 2), -(h / 2), 0);
        assertEquals(camera.val[Matrix4.M00], shown.getValue().m00);
        assertEquals(camera.val[Matrix4.M03], shown.getValue().m02);
        assertEquals(camera.val[Matrix4.M11], shown.getValue().m11);
        assertEquals(camera.val[Matrix4.M13], shown.getValue().m12);
    }

    @Test
    void aNestedClipReachesTheBatchAsItsOverlapAndLeavingItRestoresTheOuterOne() {
        Batch batch = mock(Batch.class);
        when(batch.getTransform()).thenReturn(new Affine());
        var stage = new Stage(batch, new Window());
        // Two window pixels to a stage unit.
        stage.resize(400, 300, .5f);
        assertTrue(stage.clip(10, 20, 100, 50));
        assertTrue(stage.clip(50, 10, 100, 40));
        assertFalse(stage.clip(150, 0, 20, 20), "nothing of it lies inside the clips around it");
        stage.endClip();
        stage.endClip();
        assertFalse(stage.isClipped());
        InOrder calls = inOrder(batch);
        calls.verify(batch).clip(20, 40, 200, 100);
        calls.verify(batch).clip(100, 40, 120, 60);
        calls.verify(batch).clip(20, 40, 200, 100);
        calls.verify(batch).unclip();
        calls.verifyNoMoreInteractions();
    }
}
