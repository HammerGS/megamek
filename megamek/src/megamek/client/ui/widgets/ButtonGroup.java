/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Exclusive choices used by radio buttons and board display modes. */
public final class ButtonGroup<T extends Button> {
    private final List<T> buttons = new ArrayList<>();
    private T selected;

    public List<T> getButtons() {
        return Collections.unmodifiableList(buttons);
    }

    public T getChecked() {
        return selected;
    }

    @SafeVarargs
    public final void add(T... choices) {
        T preferred = null;
        for (T choice : choices) {
            buttons.add(choice);
            choice.group = this;
            if (choice.isChecked()) {
                if (preferred == null) {
                    preferred = choice;
                }
                choice.applyChecked(false, false);
            }
        }
        if (preferred != null) {
            select(preferred, false);
        } else if (selected == null && !buttons.isEmpty()) {
            select(buttons.getFirst(), false);
        }
    }

    void select(Button button, boolean notify) {
        if (selected == button) {
            return;
        }
        T old = selected;
        selected = buttons.get(buttons.indexOf(button));
        if (old != null) {
            old.applyChecked(false, false);
        }
        if (!selected.applyChecked(true, notify)) {
            selected = old;
            if (old != null) {
                old.applyChecked(true, false);
            }
        }
    }
}
