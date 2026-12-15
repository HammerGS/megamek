/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;

/** Local pressure on a molten pool. The vertex pass visits only the pulses touching its own patch. */
final class GpuLavaMotion {
    private record Impact(GpuWaterfall.Landing landing, float radius, float weight, int[] slots) { }

    private static final class Pocket {
        final Vector3 anchor;
        final Vector3 point = new Vector3();
        final Vector3 launch = new Vector3();
        int[] slots;
        final float driftX, driftY;
        final float period, offset;
        final int seed;
        float size, age, phase;

        Pocket(Coords at, Vector3 anchor, float x, float y) {
            this.anchor = anchor;
            driftX = .60f * x;
            driftY = .60f * y;
            int i = at.getX(), j = at.getY();
            period = 8 + 9 * BoardRelief.hash(i - 25, j + 77);
            offset = period * BoardRelief.hash(i, j);
            seed = i * 73856093 ^ j * 19349663;
        }
    }

    private final List<Pocket> gas = new ArrayList<>();
    private final List<Pocket> ejecta = new ArrayList<>();
    private final Map<Coords, Integer> pools = new HashMap<>();
    private final List<Impact> impacts = new ArrayList<>();
    final List<Vector3> steam = new ArrayList<>();
    final FloatArray pulses = new FloatArray();

    int register(Coords owner) {
        int slot = pools.size();
        pools.put(owner, slot);
        return slot;
    }

    /** Choose a release site inside the actual pool, with clearance for the growing dome and its drift. */
    void seedGas(BoardSurface surface, GpuWaterShader.Pools field) {
        var tile = surface.tile;
        var at = tile.coords();
        int i = at.getX(), j = at.getY();
        float metre = BoardRelief.metres(1);
        float x = (BoardRelief.hash(i, j + 7) - .5f) * 9 * metre;
        float y = (BoardRelief.hash(i + 41, j) - .5f) * 9 * metre;
        var anchor = BoardGeometry.center(at, 0).add(x, y, 0);
        anchor.z = BoardSurface.sampleHeight(surface.waterFaces, anchor.x, anchor.y, Float.NaN);
        if (!Float.isFinite(anchor.z) || Math.abs(anchor.z - BoardGeometry.waterZ(tile)) > .05f * metre) { return; }
        float[] flow = new float[4];
        field.sample(anchor.x, anchor.y, flow);
        if (flow[0] * BoardGeometry.width() < 5 * metre) { return; }
        for (var feature : tile.features()) {
            if (feature.kind() != BoardScene.FeatureKind.BOULDER) { continue; }
            float dx = x - feature.x() * BoardGeometry.hexScale(), dy = y - feature.y() * BoardGeometry.hexScale();
            if (dx * dx + dy * dy < 25 * metre * metre) { return; }
        }
        gas.add(new Pocket(at, anchor, flow[1] * BoardGeometry.width(), flow[2] * BoardGeometry.width()));
    }

    void install(BoardScene scene, List<GpuGeysers.Emitter> vents) {
        float metre = BoardRelief.metres(1);
        // Include the full radius plus drift and cycle-to-cycle wander when a dome straddles a tile.
        for (var pocket : gas) { pocket.slots = touching(scene, pocket.anchor, 9.2f); }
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
        ejecta.clear();
        for (int i = 0; i < gas.size(); i++) { expand(gas.get(i), seconds); }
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

    private void expand(Pocket pocket, float seconds) {
        // Jitter the release inside its own interval, leaving room on both sides for a continuous replay.
        float clock = seconds + pocket.offset;
        int cycle = (int) Math.floor(clock / pocket.period);
        float age = clock - cycle * pocket.period - 1.5f
              - BoardRelief.hash(pocket.seed, cycle) * (pocket.period - 4);
        if (age < -1.35f || age > 2.4f) { return; }
        float size = .58f + .42f * BoardRelief.hash(pocket.seed + 1, cycle);
        float phase = BoardRelief.hash(pocket.seed + 2, cycle);
        float metre = BoardRelief.metres(1);
        float x = (phase - .5f) * 3 * metre;
        float y = (BoardRelief.hash(pocket.seed + 3, cycle) - .5f) * 3 * metre;
        var p = pocket.point.set(pocket.anchor).add(x, y, 0);
        pocket.phase = phase;
        pocket.size = size;
        pocket.age = age;
        if (age > 0) {
            pocket.launch.set(p);
            ejecta.add(pocket);
        }
        float rise = BoardRelief.smooth(1 + age / 1.35f);
        float burst = BoardRelief.smooth(age / .21f);
        float settle = BoardRelief.smooth(1 - age / 1.68f);
        float dome = rise * (1 - burst);
        float collapse = burst * settle;
        float drift = Math.clamp(age, -1.35f, 1.68f);
        p.add(pocket.driftX * drift, pocket.driftY * drift, 0);
        if (settle <= 0) { return; }
        float radius = (2.8f + 1.38f * rise + 1.6f * burst) * size;
        pulse(pocket.slots, p, radius, size * (1.10f * dome - .54f * collapse),
              .44f * size * collapse, .67f * dome * rise + 1.4f * collapse, .86f * dome + 1.68f * collapse);
    }

    void spatter(GpuGeysers geysers, Camera camera) {
        for (int i = 0; i < ejecta.size(); i++) {
            var event = ejecta.get(i);
            geysers.burst(camera, event.launch, event.driftX, event.driftY, event.size, event.age, event.phase);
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
