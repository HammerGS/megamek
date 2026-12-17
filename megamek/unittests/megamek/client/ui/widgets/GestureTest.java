/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.widgets.DragAndDrop.Payload;
import megamek.client.ui.widgets.DragAndDrop.Source;
import megamek.client.ui.widgets.DragAndDrop.Target;
import org.junit.jupiter.api.Test;

class GestureTest {
    @Test
    void clicksCountPerButtonAndAreCancelledByDraggingOffOrOpeningAModal() {
        Stage stage = StageTest.stage();
        Actor control = new Actor();
        control.setSize(80, 20);
        stage.addActor(control);
        ClickListener clicks = new ClickListener();
        control.addListener(clicks);
        clicks.setTapCountInterval(20);
        for (int i = 0; i < 2; i++) {
            assertFalse(stage.touchDown(5, 5, 0, 1));
            assertTrue(stage.touchDown(5, 5, 0, 0));
            assertTrue(clicks.isPressed());
            stage.touchUp(5, 5, 0, 0);
        }
        assertEquals(2, clicks.getTapCount());
        stage.touchDown(5, 5, 0, 0);
        stage.touchDragged(5, 80, 0);
        stage.touchUp(5, 80, 0, 0);
        stage.touchDown(5, 5, 0, 0);
        stage.cancelTouchFocus();
        assertFalse(clicks.isPressed());
        assertEquals(2, clicks.getTapCount());
    }

    @Test
    void liftingARowPreservesCaptureAndOnlyDropsOnTheInnerTarget() {
        var stage = StageTest.stage();
        when(stage.getViewport().getWorldWidth()).thenReturn(400f);
        when(stage.getViewport().getWorldHeight()).thenReturn(90f);
        var drag = new DragAndDrop<String>();
        var events = new ArrayList<String>();
        Group panel = new Group();
        panel.setSize(400, 90);
        stage.addActor(panel);
        Actor row = new Actor();
        row.setSize(100, 40);
        panel.addActor(row);
        Actor next = new Actor();
        next.setBounds(130, 5, 100, 40);
        panel.addActor(next);
        drag.addTarget(target(panel, "panel", events));
        drag.addTarget(target(next, "next", events));
        drag.addSource(new Source<>(row) {
            @Override
            public Payload<String> dragStart(InputEvent event, float x, float y, int pointer) {
                Group ghost = new Group();
                ghost.setSize(100, 40);
                stage.addActor(ghost);
                ghost.addActor(row);
                return new Payload<>("row", ghost, row.getWidth() - x, -y);
            }

            @Override
            public void dragStop(InputEvent event, float x, float y, int pointer, Payload<String> payload,
                  Target<String> target) {
                panel.addActor(row);
            }
        });
        ClickListener clicks = new ClickListener();
        row.addListener(clicks);
        stage.touchDown(3, 3, 0, 0);
        stage.touchDragged(5, 3, 0);
        assertFalse(drag.isDragging());
        stage.touchDragged(110, 25, 0);
        assertTrue(drag.isDragging());
        assertEquals(107, row.getParent().getX());
        assertEquals(22, row.getParent().getY());
        assertFalse(clicks.isPressed());
        stage.touchDragged(145, 25, 0);
        stage.touchUp(145, 25, 0, 0);
        assertFalse(drag.isDragging());
        assertSame(panel, row.getParent());
        assertEquals(List.of("panel reset", "next row 15.0 20.0", "next reset"), events);
        assertEquals(1, stage.getActors().size());
        stage.touchDown(3, 3, 0, 0);
        stage.touchDragged(145, 25, 0);
        drag.clear();
        assertFalse(drag.isDragging());
        assertEquals("next reset", events.getLast());
        assertEquals(4, events.size());
        assertEquals(0, clicks.getTapCount());
    }

    private Target<String> target(Actor actor, String name, List<String> events) {
        return new Target<>(actor) {
            @Override
            public boolean drag(Source<String> source, Payload<String> payload, float x, float y, int pointer) {
                return true;
            }

            @Override
            public void reset(Source<String> source, Payload<String> payload) {
                events.add(name + " reset");
            }

            @Override
            public void drop(Source<String> source, Payload<String> payload, float x, float y, int pointer) {
                events.add(name + " " + payload.value() + " " + x + " " + y);
            }
        };
    }
}
