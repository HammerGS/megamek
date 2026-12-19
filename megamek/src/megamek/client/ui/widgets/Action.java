/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** A task run during the HUD update. Return true to detach it from the actor. */
@FunctionalInterface
public interface Action {
    boolean act(Actor actor, float seconds);
}
