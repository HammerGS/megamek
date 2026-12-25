/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * A TAG's laser designator: a thin, pulsing deep-red line from the designating unit to the unit it marked, with a red
 * spot where it lands. The TAG shot draws it while it fires ({@link GpuAttackEffects}); after a hit it stays on, from
 * the scene's designations, until the end of the Firing phase, when semi-guided and homing rounds have used it.
 */
final class GpuDesignators {
    /** The beam shader's designator looks (beams.frag): its line and its spot. */
    static final int LINE = 3, SPOT = 4;
    /** About a weapon laser's width: any thinner falls between pixel rows at board zoom and vanishes. */
    static final float WIDTH = 1.15f;
    static final float SPOT_RADIUS = 8;
    static final float PULSES_PER_SECOND = 2.5f;
    /** Designations a frame draws at most; a round rarely has more than a few. */
    private static final int CAPACITY = 64;

    private final GpuEffectBatch beams = new GpuEffectBatch(CAPACITY * 2);
    private final Vector3 from = new Vector3(), to = new Vector3();

    /** The pulse at {@code seconds}: between {@code .2} and {@code 1}, {@link #PULSES_PER_SECOND} times a second. */
    static float pulse(float seconds) {
        return .6f + .4f * MathUtils.sin(seconds * PULSES_PER_SECOND * MathUtils.PI2);
    }

    /** Queues a designator from {@code start} to its spot at {@code target}, at {@code alpha} and {@code pulse}. */
    static void draw(GpuEffectBatch batch, Camera camera, Vector3 start, Vector3 target, float alpha, float pulse) {
        batch.ribbon(camera, start, target, WIDTH, LINE, alpha);
        batch.billboard(camera, target, SPOT_RADIUS * (.85f + .15f * pulse), SPOT, alpha);
    }

    /**
     * Queues every designation still in effect, pulsing at {@code seconds} on any steady clock; the Vulkan board draws
     * the queue ({@link #vertices}) in its own beam pass.
     *
     * @return the quads queued
     */
    int collect(Camera camera, List<BoardScene.Designation> designations, float seconds) {
        beams.begin();
        float pulse = pulse(seconds);
        for (BoardScene.Designation designation : designations) {
            UnitAttack.center(null, designation.source(), from);
            UnitAttack.center(null, designation.target(), to);
            draw(beams, camera, from, to, pulse, pulse);
        }
        return beams.size();
    }

    /** The quads {@link #collect} queued, borrowed until it next runs. */
    float[] vertices() { return beams.vertices(); }
}
