/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;

/** Local pressure on a molten pool. The vertex pass visits only the pulses touching its own patch. */
final class GpuLavaMotion {
    private record Impact(GpuWaterfall.Landing landing, float radius, float weight, int[] slots) { }

    private final Map<Coords, Integer> pools = new HashMap<>();
    private final List<Impact> impacts = new ArrayList<>();
    final FloatArray pulses = new FloatArray();

    int register(Coords owner) {
        int slot = pools.size();
        pools.put(owner, slot);
        return slot;
    }

    void install(BoardScene scene, List<GpuGeysers.Emitter> vents) {
        float metre = BoardRelief.metres(1);
        for (var vent : vents) {
            if (!vent.falling()) { continue; }
            var edge = vent.landings();
            float span = edge[0].point().dst(edge[edge.length - 1].point()) / metre;
            int count = Math.clamp(Math.round(span / 2.1f), 1, 8);
            float speed = (float) Math.sqrt(Math.max(0, vent.inlet().z - vent.origin().z) / BoardGeometry.level());
            float radius = Math.min(5.6f, 3.3f + .76f * speed);
            float weight = Math.min(1, (.36f + .24f * speed) * span / (2.1f * count));
            for (int i = 0; i < count; i++) {
                var landing = GpuWaterfall.Landing.at(edge, (i + .5f) / count);
                int[] slots = touching(scene, landing.point(), radius);
                if (slots.length > 0) { impacts.add(new Impact(landing, radius, weight, slots)); }
            }
        }
    }

    // A strike at a corner has one position and clock on every receiving patch. Reject the cliff above it.
    private int[] touching(BoardScene scene, Vector3 point, float radius) {
        var tile = BoardGeometry.tile(scene, point.x, point.y);
        if (tile == null) { return new int[0]; }
        int[] slots = new int[7];
        int size = 0;
        float range = .55f * BoardGeometry.width() + BoardRelief.metres(radius);
        for (int i = 0; i <= 6; i++) {
            var at = i == 6 ? tile.coords() : tile.coords().translated(i);
            Integer slot = pools.get(at);
            if (slot == null || Math.abs(point.z - BoardGeometry.waterZ(scene.tile(at))) > 2 * BoardGeometry.level()) {
                continue;
            }
            float x = point.x - BoardGeometry.centerX(at), y = point.y - BoardGeometry.centerY(at);
            if (x * x + y * y <= range * range) { slots[size++] = slot; }
        }
        return Arrays.copyOf(slots, size);
    }

    void update(float seconds) {
        // One head per molten patch, followed by pairs of vec4s. A zero head is an empty list.
        pulses.setSize((pools.size() + 3) & ~3);
        Arrays.fill(pulses.items, 0, pulses.size, 0);
        for (int i = 0; i < impacts.size(); i++) {
            var hit = impacts.get(i);
            var p = hit.landing();
            float pressure = p.load(seconds) * hit.weight();
            float rim = p.load(seconds - .32f) * hit.weight();
            if (pressure + rim <= .001f) { continue; }
            pulse(hit.slots(), p.point(), hit.radius(), -.32f * pressure, .24f * rim,
                  .62f * pressure + .26f * rim, 1.2f * rim);
        }
    }

    private void pulse(int[] slots, Vector3 p, float radius, float lift, float rim, float heat, float push) {
        float inverse = 1 / BoardRelief.metres(radius);
        for (int slot : slots) {
            int index = pulses.size / 4;
            pulses.add(p.x, p.y, inverse, pulses.items[slot]);
            pulses.add(lift, rim, heat, push);
            pulses.items[slot] = index;
        }
    }
}
