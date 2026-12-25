/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.IdentityHashMap;
import java.util.Map;

import org.megamek.render.math.Vector2;

/** One active drag per roster. The closest registered ancestor under the pointer owns the drop. */
public final class DragAndDrop<T> {
    /** The visual is positioned by its bottom right relative to the pointer. */
    public record Payload<T>(T value, Actor visual, float offsetX, float offsetY) {
    }

    public abstract static class Source<T> {
        private final Actor actor;

        protected Source(Actor actor) {
            this.actor = actor;
        }

        public Actor getActor() { return actor; }
        public abstract Payload<T> dragStart(InputEvent event, float x, float y, int pointer);

        public void dragStop(InputEvent event, float x, float y, int pointer, Payload<T> payload, Target<T> target) {
        }
    }

    public abstract static class Target<T> {
        private final Actor owner;

        protected Target(Actor owner) {
            this.owner = owner;
        }

        public abstract boolean drag(Source<T> source, Payload<T> payload, float x, float y, int pointer);
        public abstract void reset(Source<T> source, Payload<T> payload);
        public abstract void drop(Source<T> source, Payload<T> payload, float x, float y, int pointer);
    }

    private final Map<Actor, Target<T>> targets = new IdentityHashMap<>();
    private final Map<Actor, Handle> handles = new IdentityHashMap<>();
    private Handle active;

    public boolean isDragging() {
        return active != null;
    }

    public void clear() {
        if (active != null) {
            Actor actor = active.source.actor;
            if (actor.getStage() != null) {
                actor.getStage().cancelTouchFocus(actor);
            }
        }
        handles.forEach(Actor::removeCaptureListener);
        handles.clear();
        targets.clear();
    }

    public void addTarget(Target<T> target) {
        targets.put(target.owner, target);
    }

    public void addSource(Source<T> source) {
        Handle listener = new Handle(source);
        handles.put(source.actor, listener);
        source.actor.addCaptureListener(listener);
    }

    private Target<T> targetAt(Stage stage, float x, float y) {
        for (Actor hit = stage.hit(x, y, true); hit != null; hit = hit.getParent()) {
            Target<T> target = targets.get(hit);
            if (target != null) {
                return target;
            }
        }
        return null;
    }

    private final class Handle extends DragListener {
        private final Source<T> source;
        private Payload<T> payload;
        private Target<T> target;
        private boolean accepted;

        Handle(Source<T> source) {
            this.source = source;
            setTapSquareSize(8);
        }

        @Override
        public void dragStart(InputEvent event, float x, float y, int pointer) {
            if (active != null) {
                cancel();
                return;
            }
            var stage = event.getStage();
            stage.cancelTouchFocusExcept(this, source.actor);
            // Keep the grab point even when the first drag event is already over another row.
            payload = source.dragStart(event, getTouchDownX(), getTouchDownY(), pointer);
            if (payload == null) {
                cancel();
                return;
            }
            active = this;
            payload.visual.setTouchable(Touchable.disabled);
            stage.addActor(payload.visual);
        }

        private Vector2 local(InputEvent event) {
            return target.owner.stageToLocalCoordinates(new Vector2(event.getStageX(), event.getStageY()));
        }

        @Override
        public void drag(InputEvent event, float x, float y, int pointer) {
            Stage stage = event.getStage();
            Actor ghost = payload.visual;
            float left = event.getStageX() - ghost.getWidth() + payload.offsetX;
            float bottom = event.getStageY() + payload.offsetY;
            ghost.setPosition(Math.max(0, Math.min(left, stage.getWidth() - ghost.getWidth())),
                  Math.max(0, Math.min(bottom, stage.getHeight() - ghost.getHeight())));
            var next = targetAt(stage, event.getStageX(), event.getStageY());
            if (target != null && target != next) {
                target.reset(source, payload);
            }
            target = next;
            accepted = false;
            if (target != null) {
                Vector2 point = local(event);
                accepted = target.drag(source, payload, point.x, point.y, pointer);
            }
        }

        @Override
        public void dragStop(InputEvent event, float x, float y, int pointer) {
            // A drop may rebuild the entire roster, including its drag sources.
            active = null;
            boolean drop = accepted && !event.isTouchFocusCancel();
            try {
                if (drop) {
                    Vector2 point = local(event);
                    target.drop(source, payload, point.x, point.y, pointer);
                }
                source.dragStop(event, x, y, pointer, payload, drop ? target : null);
            } finally {
                if (target != null) {
                    target.reset(source, payload);
                }
                payload.visual.remove();
                target = null;
                payload = null;
            }
        }
    }
}
