/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Disableable;

/** A settings row. GpuTuningPanel owns the visible button and popup. */
final class TuningChoice<T> extends Actor implements Disableable {
    private final List<T> items;
    private final Runnable apply;
    private int index;
    private boolean disabled;

    TuningChoice(String name, T[] items, Runnable apply) {
        setName(name);
        this.items = List.of(items);
        this.apply = apply;
    }

    List<T> items() { return items; }
    T getSelected() { return items.get(index); }
    int getSelectedIndex() { return index; }
    @Override public boolean isDisabled() { return disabled; }
    @Override public void setDisabled(boolean disabled) { this.disabled = disabled; }

    void setSelected(T item) {
        setSelectedIndex(Math.max(0, items.indexOf(item)));
    }

    void setSelectedIndex(int next) {
        if (index != next) {
            index = next;
            apply.run();
        }
    }
}
