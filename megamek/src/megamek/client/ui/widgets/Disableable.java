/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** A control that can stay visible while refusing changes from user input. */
public interface Disableable {
    boolean isDisabled();
    void setDisabled(boolean disabled);
}
