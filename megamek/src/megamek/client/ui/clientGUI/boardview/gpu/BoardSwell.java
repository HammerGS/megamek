/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.common.units.EntityMovementType;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** Vertical motion of a hull at the surface. Only short chop responds immediately to passing gusts. */
final class BoardSwell {
    private static final float SWELL = MathUtils.PI2 / 8;
    private final Vector3 wind = new Vector3();
    private float clock, gravity, peak, height, chop, turn;

    static boolean canFloat(BoardScene.Unit unit, UnitMotion.Sample sample) {
        return !unit.sensorContact() && !sample.airborne(unit)
              && !(sample.moving() && sample.type() == EntityMovementType.MOVE_JUMP);
    }

    static boolean afloat(BoardScene.Tile under, Vector3 position) {
        return under != null && under.waterDepth() > 0 && under.liquid().present() && !under.liquid().molten()
              && !under.frozen() && Math.abs(position.z - BoardGeometry.waterZ(under)) <= BoardRelief.metres(2);
    }

    /**
     * Keep wave numbers and frequencies independent of gusts. Multiplying a changing bearing or
     * frequency by an absolute position or time would send the wave racing through distant units.
     */
    boolean update(Vector3 prevailing, Vector3 breeze, float acceleration, float seconds) {
        boolean changed = gravity != acceleration || !wind.equals(prevailing);
        if (!changed && clock == seconds) { return false; }
        boolean active = acceleration > 0 || gravity > 0;
        if (acceleration > 0 && (gravity != acceleration || wind.z != prevailing.z)) {
            peak = GpuOcean.sea(prevailing.z, acceleration)[0];
        }
        wind.set(prevailing);
        gravity = acceleration;
        clock = seconds;
        height = .12f + .6f * wind.z * wind.z;
        chop = .4f * wind.z * breeze.z;
        turn = wind.x * breeze.y - wind.y * breeze.x;
        return active;
    }

    float offset(Vector3 position) {
        if (gravity <= 0) { return 0; }
        float along = (position.x * wind.x + position.y * wind.y) / BoardRelief.metres(1);
        float slow = MathUtils.sin(SWELL * SWELL / gravity * along - SWELL * clock);
        float fast = MathUtils.sin(peak * peak / gravity * along - peak * clock + 1.3f + turn);
        return BoardRelief.metres(height * slow + chop * fast);
    }
}
