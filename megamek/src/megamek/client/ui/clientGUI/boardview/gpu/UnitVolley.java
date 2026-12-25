/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

/** Renderer-owned target passes on the playback clock. Grouping changes presentation, never resolution order. */
final class UnitVolley {
    static final float TARGET_SWITCH_SECONDS = .3f;
    /** Adjacent release points share a flight clock, independent of the length of a blast or a weapon's recovery. */
    static final float PASS_HEX_SECONDS = .48f;

    static final class Group {
        final List<UnitAttack> shots = new ArrayList<>();
        final Group previous;
        float start = Float.POSITIVE_INFINITY;
        float clock;

        Group(Group previous) { this.previous = previous; }

        UnitAttack first() { return shots.getFirst(); }

        float turnSeconds() {
            return previous == null || first().flightPass() ? UnitAttack.ANTICIPATION_SECONDS : TARGET_SWITCH_SECONDS;
        }

        float earliestStart() {
            if (previous == null) { return 0; }
            if (!first().flightPass()) { return previous.fireEnd(); }
            var from = previous.first().event.destination().coords();
            int distance = from.distance(first().event.destination().coords());
            return previous.start + Math.max(1, distance) * PASS_HEX_SECONDS;
        }

        float fireEnd() {
            float end = 0;
            for (var shot : shots) { end = Math.max(end, shot.delay + shot.firingEndSeconds()); }
            return end;
        }

        float recovery(float time) { return 1 - UnitAttack.smooth((time - fireEnd()) / UnitAttack.RECOVERY_SECONDS); }

        float turn() { return UnitAttack.smooth((clock - start) / turnSeconds()); }
    }

    private final List<Group> groups = new ArrayList<>();

    void add(UnitAttack shot, float clock) {
        Group previous = null, matching = null;
        for (var group : groups) {
            if (group.first().event.entityId() != shot.event.entityId()) { continue; }
            previous = group;
            // Never reopen an old target after its successor has begun turning/firing.
            if (group.start <= clock) { matching = null; }
            if (sameTarget(group.first(), shot) && (shot.flightPass() || clock <= group.fireEnd())) { matching = group; }
        }
        if (matching == null) {
            matching = new Group(previous);
            groups.add(matching);
        }
        shot.group = matching;
        shot.receivedAt = clock < UnitAttack.ANTICIPATION_SECONDS ? 0 : clock;
        shot.jitter = matching.shots.isEmpty() || shot.flightPass() ? 0
              : (shot.event.result().id().hashCode() & 0xFFFF) / 65535f * UnitPlayback.VOLLEY_JITTER_SECONDS;
        matching.shots.add(shot);
        schedule(clock);
    }

    private void schedule(float clock) {
        for (var group : groups) {
            if (clock <= group.start) {
                group.start = Math.max(ready(group.first()), group.earliestStart());
            }
            for (var shot : group.shots) {
                // Captured launch times are immutable once anticipation has begun.
                if (shot.seconds < 0 || clock == 0 || shot.receivedAt == clock) {
                    shot.delay = Math.max(ready(shot),
                          group.start + group.turnSeconds() - UnitAttack.ANTICIPATION_SECONDS) + shot.jitter;
                    shot.seconds = clock - shot.delay;
                }
            }
            group.clock = clock;
        }
        // Point defense accompanies the incoming target pass, including when its packet arrived first.
        for (var group : groups) {
            for (var counter : group.shots) {
                if (!counter.defensive() || counter.interception() == null) { continue; }
                for (var incoming : groups) {
                    for (var salvo : incoming.shots) {
                        if (salvo.defensive() || salvo.interception() == null
                              || !salvo.interception().id().equals(counter.interception().id())) { continue; }
                        counter.incoming = salvo;
                        counter.delay = salvo.delay;
                        counter.seconds = clock - counter.delay;
                    }
                }
            }
        }
        for (var group : groups) {
            if (!group.first().defensive() || group.first().interception() != null || clock > group.start) { continue; }
            for (var incoming : groups) {
                if (incoming.first().defensive() || incoming.first().event.entityId() != group.first().event.result().target().entityId()
                      || incoming.first().event.result().target().entityId() != group.first().event.entityId()) { continue; }
                float shift = Math.max(0, incoming.start - group.start);
                group.start += shift;
                for (var shot : group.shots) { shot.delay += shift; shot.seconds = clock - shot.delay; }
                break;
            }
        }
    }

    /** The aircraft is already moving. A packet arriving during approach need not restart anticipation. */
    private static float ready(UnitAttack shot) {
        if (!shot.flightPass() || shot.receivedAt == 0) { return shot.receivedAt; }
        return Math.nextUp(shot.receivedAt) - UnitAttack.ANTICIPATION_SECONDS;
    }

    private static boolean sameTarget(UnitAttack first, UnitAttack next) {
        if (first.flightPass() && next.flightPass()) {
            return first.event.destination().coords().equals(next.event.destination().coords());
        }
        return first.event.result().targetType() == next.event.result().targetType()
              && first.event.result().target().entityId() == next.event.result().target().entityId()
              && first.event.destination().coords().equals(next.event.destination().coords());
    }

    void advance(float clock) { groups.forEach(group -> group.clock = clock); }

    void clear() { groups.clear(); }
}
