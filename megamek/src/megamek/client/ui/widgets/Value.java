/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Resolve a size against the current cell content, including after a resize or a font change. */
@FunctionalInterface
public interface Value {
    Value ZERO = actor -> 0;
    Value MIN_WIDTH = actor -> actor instanceof Layout layout ? layout.getMinWidth() : width(actor);
    Value MIN_HEIGHT = actor -> actor instanceof Layout layout ? layout.getMinHeight() : height(actor);
    Value PREF_WIDTH = actor -> actor instanceof Layout layout ? layout.getPrefWidth() : width(actor);
    Value PREF_HEIGHT = actor -> actor instanceof Layout layout ? layout.getPrefHeight() : height(actor);
    Value MAX_WIDTH = actor -> actor instanceof Layout layout ? layout.getMaxWidth() : 0;
    Value MAX_HEIGHT = actor -> actor instanceof Layout layout ? layout.getMaxHeight() : 0;

    float get(Actor actor);

    private static float width(Actor actor) { return actor == null ? 0 : actor.getWidth(); }
    private static float height(Actor actor) { return actor == null ? 0 : actor.getHeight(); }

    static Value fixed(float size) {
        return size == 0 ? ZERO : actor -> size;
    }

    static Value percentWidth(float fraction, Actor reference) {
        return actor -> reference.getWidth() * fraction;
    }

    static Value percentHeight(float fraction, Actor reference) {
        return actor -> reference.getHeight() * fraction;
    }
}
