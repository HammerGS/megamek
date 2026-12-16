/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Interpolation;

/** Frame-driven transitions used by dialogs, toasts and other HUD controls. */
public final class Actions {
    private Actions() {
    }

    /** Each step gets its own frame, including instantaneous changes to a visible control. */
    public static final class Sequence implements Action {
        private final List<Action> steps = new ArrayList<>();
        private int current;

        public void addAction(Action action) {
            steps.add(action);
        }

        @Override
        public boolean act(Actor actor, float delta) {
            if (current < steps.size() && steps.get(current).act(actor, delta)) {
                current++;
            }
            return current == steps.size();
        }
    }

    public static Sequence sequence(Action... steps) {
        var sequence = new Sequence();
        for (Action action : steps) {
            sequence.addAction(action);
        }
        return sequence;
    }

    public static Action run(Runnable callback) {
        return (actor, delta) -> {
            callback.run();
            return true;
        };
    }

    public static Action eachFrame(Runnable callback) {
        return (actor, delta) -> {
            callback.run();
            return false;
        };
    }

    public static Action spin(float degreesPerSecond) {
        return (actor, delta) -> {
            actor.setRotation((actor.getRotation() + delta * degreesPerSecond) % 360);
            return false;
        };
    }

    public static Action removeActor() {
        return (actor, delta) -> {
            actor.remove();
            return true;
        };
    }

    public static Action delay(float seconds) {
        return delay(seconds, null);
    }

    public static Action delay(float seconds, Action next) {
        return new Action() {
            private float left = seconds;

            @Override
            public boolean act(Actor actor, float delta) {
                float wait = Math.min(left, delta);
                left -= wait;
                return left <= 0 && (next == null || next.act(actor, delta - wait));
            }
        };
    }

    public static Action fadeIn(float seconds) {
        return fadeIn(seconds, Interpolation.linear);
    }

    public static Action fadeIn(float seconds, Interpolation curve) {
        return fade(seconds, curve, 1);
    }

    public static Action fadeOut(float seconds) {
        return fadeOut(seconds, Interpolation.linear);
    }

    public static Action fadeOut(float seconds, Interpolation curve) {
        return fade(seconds, curve, 0);
    }

    private static Action fade(float seconds, Interpolation curve, float endAlpha) {
        return new TemporalAction(seconds) {
            private float from;

            @Override
            protected void start() {
                from = actor.getColor().a;
            }

            @Override
            protected void update(float progress) {
                actor.getColor().a = curve.apply(from, endAlpha, progress);
            }
        };
    }

    public static Action moveTo(float x, float y, float seconds, Interpolation curve) {
        return new TemporalAction(seconds) {
            private float fromX;
            private float fromY;

            @Override
            protected void start() {
                fromX = actor.getX();
                fromY = actor.getY();
            }

            @Override
            protected void update(float progress) {
                actor.setPosition(curve.apply(fromX, x, progress), curve.apply(fromY, y, progress));
            }
        };
    }
}
