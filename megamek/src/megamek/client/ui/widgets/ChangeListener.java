/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** A model change bubbles so a composite control can observe changes to its children. */
public abstract class ChangeListener implements EventListener {
    public static final class ChangeEvent extends Event {
    }

    @Override
    public boolean handle(Event event) {
        if (event instanceof ChangeEvent change) {
            changed(change, event.getTarget());
        }
        return false;
    }

    public abstract void changed(ChangeEvent event, Actor actor);
}
