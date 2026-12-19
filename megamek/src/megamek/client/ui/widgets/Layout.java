/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Intrinsic sizes and invalidation shared by leaf controls and layout groups. */
public sealed interface Layout permits Widget, WidgetGroup {
    default float getPrefWidth() { return 0; }
    default float getPrefHeight() { return 0; }
    default float getMinWidth() { return getPrefWidth(); }
    default float getMinHeight() { return getPrefHeight(); }
    default float getMaxWidth() { return 0; }
    default float getMaxHeight() { return 0; }

    private Actor node() {
        return (Actor) this;
    }

    default void invalidate() {
        node().layoutDirty = true;
    }

    default void invalidateHierarchy() {
        invalidate();
        if (node().getParent() instanceof Layout parent) {
            parent.invalidateHierarchy();
        }
    }

    default boolean needsLayout() {
        return node().layoutDirty;
    }

    default void setFillParent(boolean fill) {
        node().fillParent = fill;
        invalidate();
    }

    /** Width-dependent measurements such as wrapped captions can change during layout. */
    default void validate() {
        Actor actor = node();
        Group parent = actor.getParent();
        if (actor.fillParent && parent != null) {
            Stage stage = actor.getStage();
            if (stage != null && parent == stage.getRoot()) {
                actor.setSize(stage.getWidth(), stage.getHeight());
            } else {
                actor.setSize(parent.getWidth(), parent.getHeight());
            }
        }
        // Only the outer layout retries. If a child changes a preferred size the
        // whole enclosing layout needs the new measurement, not just the child.
        int passes = parent instanceof Layout ? 1 : 5;
        while (actor.layoutDirty && passes-- > 0) {
            actor.layoutDirty = false;
            layout();
        }
    }

    default void layout() {
    }

    default void pack() {
        Actor actor = node();
        actor.setSize(getPrefWidth(), getPrefHeight());
        validate();
        actor.setSize(getPrefWidth(), getPrefHeight());
        validate();
    }
}
