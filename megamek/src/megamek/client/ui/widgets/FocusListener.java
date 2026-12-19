/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Keyboard and wheel focus can move independently, including within a modal. */
public abstract class FocusListener implements EventListener {
    public static final class FocusEvent extends Event {
        private final boolean keyboard;
        private final boolean focused;

        FocusEvent(boolean keyboard, boolean focused) {
            this.keyboard = keyboard;
            this.focused = focused;
        }
    }

    @Override
    public boolean handle(Event event) {
        if (event instanceof FocusEvent focus) {
            if (focus.keyboard) {
                keyboardFocusChanged(focus, event.getTarget(), focus.focused);
            } else {
                scrollFocusChanged(focus, event.getTarget(), focus.focused);
            }
        }
        return false;
    }

    public void keyboardFocusChanged(FocusEvent event, Actor actor, boolean focused) {
    }

    public void scrollFocusChanged(FocusEvent event, Actor actor, boolean focused) {
    }
}
