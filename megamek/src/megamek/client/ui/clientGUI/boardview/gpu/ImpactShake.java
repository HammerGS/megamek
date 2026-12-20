/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** The strongest visible impulse this frame. Its age always belongs to the attack or blast it came from. */
record ImpactShake(float strength, float age, int seed) {
    static final ImpactShake NONE = new ImpactShake(0, 0, 0);
    static final float MIN_DAMAGE = 10;
    static final float MAX_SECONDS = .32f;

    ImpactShake stronger(BoardProjectionCamera camera, Vector3 center, float damage, float seconds, int key) {
        if (damage < MIN_DAMAGE || seconds < 0 || seconds >= MAX_SECONDS) { return this; }
        // About 1.7 pixels at 10 damage, 4 at 20, approaching 9 for very large blasts at 1080p.
        float peak = .2f + .8f * (damage - MIN_DAMAGE) / (damage - MIN_DAMAGE + 20);
        float duration = .13f + (MAX_SECONDS - .13f) * peak;
        float remaining = Math.max(0, 1 - seconds / duration);
        float power = peak * remaining * remaining;
        return power > strength && camera.frustum.pointInFrustum(center)
              ? new ImpactShake(power, seconds, key) : this;
    }

    boolean apply(BoardProjectionCamera camera) {
        if (strength == 0) { return false; }
        float pixels = strength * Math.min(9, camera.viewportHeight * .008f);
        float sign = (seed & 1) == 0 ? 1 : -1;
        camera.update(true, sign * .6f * pixels * MathUtils.cos(age * 83),
              -.8f * pixels * MathUtils.cos(age * 107));
        return true;
    }
}
