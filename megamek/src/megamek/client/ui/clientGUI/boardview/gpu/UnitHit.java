/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Map;

import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.Vector3;

/** The last hit's direction and cause, used by detached figures and the unit's death. */
record UnitHit(Vector3 push, float clock, UnitAttack cause) {
    /** A later death without a recent hit bursts out evenly. */
    static final float MEMORY_SECONDS = 10;
    private static final float NUCLEAR_DAMAGE = 200;

    /**
     * How the hits playing against {@code unit} drive it, horizontal: away from each attacker, from an artillery round
     * landing in its hex or from a nuclear blast's centre, each by the damage it dealt; null when none is playing.
     */
    static UnitHit track(Map<Integer, UnitHit> hits, UnitPlayback playback,
          Map<String, ? extends ModelInstance> unitInstances, BoardScene.Unit unit, float clock) {
        var recent = hits.get(unit.id());
        if (recent != null && clock - recent.clock() > MEMORY_SECONDS) {
            hits.remove(unit.id());
            recent = null;
        }
        if (playback.attacks().isEmpty() && playback.detonation() == null) { return recent; }
        var at = BoardGeometry.center(unit.location().coords(), unit.location().elevation());
        var push = new Vector3();
        UnitAttack cause = null;
        for (var attack : playback.attacks()) {
            var target = attack.event.target();
            boolean blast = attack.event.result().shot() != null && attack.event.result().shot().artillery();
            var landing = attack.event.destination();
            boolean affected = blast ? landing.coords().equals(unit.location().coords())
                  : target != null && target.id() == unit.id();
            if (affected && blast) {
                push.mulAdd(away(at, BoardGeometry.center(landing.coords(), landing.elevation())), attack.damage());
            } else if (affected) {
                var attacker = attack.event.attacker();
                var source = GpuUnitInstance.pose(unitInstances.get(attacker.id() + ":" + attacker.part()));
                push.mulAdd(away(at, UnitAttack.center(source, attacker.location(), new Vector3())), attack.damage());
            }
            if (affected && !attack.death() && !attack.defensive() && attack.event.result().hit()
                  && attack.seconds >= attack.contactSeconds
                  && (cause == null || attack.seconds - attack.contactSeconds <= cause.seconds - cause.contactSeconds)) {
                cause = attack;
            }
        }
        var detonation = playback.detonation();
        if (push.isZero() && detonation != null) {
            var blast = detonation.result();
            // A strike throws everyone; a conventional explosion only those its damage reaches, as hard as it is there.
            float damage = blast.kind() != megamek.common.NuclearDetonation.Kind.EXPLOSION ? NUCLEAR_DAMAGE
                  : blast.baseDamage() - blast.coords().distance(unit.location().coords()) * (float) blast.degradation();
            if (damage > 0) {
                push.mulAdd(away(at, BoardGeometry.center(blast.coords(), blast.elevation())), damage);
            }
        }
        if (push.isZero(1e-6f) && cause == null) { return recent; }
        var hit = new UnitHit(push.isZero(1e-6f) ? null : push, clock,
              cause != null ? cause : recent == null ? null : recent.cause());
        hits.put(unit.id(), hit);
        return hit;
    }

    /** The horizontal direction from {@code source} to {@code at}; none where they coincide. */
    private static Vector3 away(Vector3 at, Vector3 source) {
        var away = new Vector3(at.x - source.x, at.y - source.y, 0);
        return away.len2() < 1e-4f ? away.setZero() : away.nor();
    }
}
