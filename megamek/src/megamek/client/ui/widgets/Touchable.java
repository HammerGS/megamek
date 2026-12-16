/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Which part of a widget subtree participates in pointer hit testing. */
public enum Touchable {
    enabled, childrenOnly, disabled
}
