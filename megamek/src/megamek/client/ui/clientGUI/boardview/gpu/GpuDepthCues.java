/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.math.MathUtils;

/** The depth range and temporal response of the board's focus-based distance haze. */
final class GpuDepthCues {
    /** The Tuning panel's Depth cues: the haze's strength, from Crystalline Canyon reviews. */
    static final float STRENGTH = .08f;
    /** The least depth the view spans, in view heights: from straight above the only depth is the relief's. */
    private static final float MIN_VIEW_DEPTH = 1;
    /** The depth behind the focus over which the haze approaches its strength, as a share of the depth the view spans. */
    private static final float SPAN = 1;
    /** Seconds over which the focus moves about 63% of the way to a new distance. */
    private static final float FOCUS_EASING = .3f;

    private GpuDepthCues() { }

    /** Depth across level ground at this tilt, with at least a view height for overhead views. */
    static float inverseSpan(BoardProjectionCamera camera) {
        float down = MathUtils.clamp(-camera.direction.z, .05f, 1);
        float slope = (float) Math.sqrt(1 - down * down) / down;
        return 1 / (SPAN * camera.viewportHeight * camera.zoom * Math.max(MIN_VIEW_DEPTH, slope));
    }

    static float focusBlend(boolean focused, float delta) {
        return focused ? 1 - (float) Math.exp(-Math.max(0, delta) / FOCUS_EASING) : 1;
    }
}
