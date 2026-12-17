/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** How far a change has come at a part of its time, both from 0 to 1. */
@FunctionalInterface
public interface Interpolation {
    Interpolation LINEAR = part -> part;
    /** Slow at both ends. */
    Interpolation SMOOTH = part -> part * part * (3 - 2 * part);
    /** Fast at first, settling at the end. */
    Interpolation POW2_OUT = part -> (float) Math.pow(part - 1, 2) * -1 + 1;
    /** As {@link #POW2_OUT}, settling longer. */
    Interpolation POW3_OUT = part -> (float) Math.pow(part - 1, 3) + 1;

    float apply(float part);

    /** The value between {@code start} and {@code end} at a part of the time. */
    default float apply(float start, float end, float part) {
        return start + (end - start) * apply(part);
    }
}
