/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Progress over HUD frames. Start values are sampled when a queued action first runs. */
public abstract class TemporalAction implements Action {
    private final float duration;
    private float elapsed;
    protected Actor actor;

    protected TemporalAction(float seconds) {
        duration = seconds;
    }

    @Override
    public final boolean act(Actor owner, float seconds) {
        if (actor == null) {
            actor = owner;
            start();
        }
        elapsed += seconds;
        if (elapsed >= duration) {
            update(1);
            end();
            return true;
        }
        update(elapsed / duration);
        return false;
    }

    protected void start() { }

    protected abstract void update(float progress);

    protected void end() { }
}
