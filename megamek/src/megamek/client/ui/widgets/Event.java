/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;

/**
 * One dispatch through a snapshot of the target's ancestry. A listener can reparent
 * the target, close its popup, or open another popup without changing this route.
 */
public class Event {
    private Stage stage;
    private Actor target;
    private Actor listenerActor;
    private boolean handled;
    private boolean stopped;
    private boolean cancelled;

    public Stage getStage() { return stage; }
    public void setStage(Stage stage) { this.stage = stage; }
    public Actor getTarget() { return target; }
    public Actor getListenerActor() { return listenerActor; }
    public boolean isHandled() { return handled; }

    public void stop() {
        stopped = true;
    }

    /** Stop propagation and veto the proposed state change. */
    public void cancel() {
        stopped = true;
        handled = true;
        cancelled = true;
    }

    boolean dispatch(Actor to) {
        target = to;
        if (stage == null) {
            stage = to.getStage();
        }
        var route = new ArrayList<Actor>();
        for (Actor node = to; node != null; node = node.getParent()) {
            route.add(node);
        }
        for (int i = route.size() - 1; i >= 0 && !stopped; i--) {
            Actor node = route.get(i);
            for (EventListener listener : node.getCaptureListeners()) {
                deliver(node, listener);
            }
        }
        for (Actor node : route) {
            if (stopped) {
                break;
            }
            for (EventListener listener : node.getListeners()) {
                deliver(node, listener);
            }
        }
        return cancelled;
    }

    void deliver(Actor node, EventListener listener) {
        listenerActor = node;
        if (listener.handle(this)) {
            handled = true;
            if (stage != null && this instanceof InputEvent press && press.getType() == InputEvent.Type.touchDown) {
                stage.capture(press, listener);
            }
        }
    }

    void deliverCaptured(Actor to, Actor node, EventListener listener) {
        target = to;
        deliver(node, listener);
    }
}
