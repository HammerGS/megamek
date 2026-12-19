/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Shared shadow projection sizing. Keep the texel grid stable through small pans and zoom changes. */
final class ShadowGrid {
    /** Scene pixels per near shadow texel at the focus. */
    static final float NEAR_PIXELS = 1.6f;
    /** How far the focus can move from the centre as a fraction of the map side. */
    static final float NEAR_KEEP = .1f;
    static final float MAX_SCALE = 1.2f;
    private static final float KEEP_SCALE = 1.02f;
    private static final float GUARD_SCALE = 1.1f;
    /** Quantize the texel size in fixed steps per octave. */
    private static final int LADDER = 32;

    private ShadowGrid() { }

    /** Whether the light's extent across one axis still serves a fit needing {@code required} there. */
    static boolean keepsTexel(float current, float required) {
        return current >= required * KEEP_SCALE && current <= required * MAX_SCALE;
    }

    /** Round the guarded fit up to the next texel size, safely inside the retention band. */
    static float ladderExtent(float required, int resolution) {
        double steps = Math.ceil(Math.log(required * GUARD_SCALE / resolution) / Math.log(2) * LADDER);
        return (float) Math.pow(2, steps / LADDER) * resolution;
    }
}
