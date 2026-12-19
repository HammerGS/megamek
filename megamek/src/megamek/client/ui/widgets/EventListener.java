/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Return true to handle an event. Handling a press also captures that pointer until release. */
@FunctionalInterface
public interface EventListener {
    boolean handle(Event event);
}
