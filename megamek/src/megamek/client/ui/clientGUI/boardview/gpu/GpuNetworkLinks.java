/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/**
 * C3 networks as faint light over the board (View > Unit Links): an arc from each C3 unit to its master, and over a
 * network whose members all link to one another (C3i, naval C3, Nova CEWS) a small relay with one arc to each member,
 * which reads as one network where every pair's arc would be a web. A slow pulse runs along each arc toward the master
 * or the relay. The arcs go into the effects pass with the beams' shader (beams.frag), depth-tested, so terrain and
 * buildings hide them; their colour is the units' side's.
 */
final class GpuNetworkLinks {
    /** The beam shader's looks: a link's arc, a member's node, a network's relay. */
    static final int LINK = 6, NODE = 7, RELAY = 8;
    /** Quads a frame draws at most: a few networks of a few units each need a few hundred. */
    static final int CAPACITY = 2048;
    /** Pieces of an arc. The pulse lights a few at a time. */
    static final int SEGMENTS = 20;
    /** How high an arc rises at its middle, per unit of its length over the ground; a spoke rises less. */
    private static final float ARCH = .16f, SPOKE_ARCH = .10f;
    /** The relay floats this many levels over its network's highest member. */
    private static final float RELAY_RISE = 1.4f;
    /** Where a link leaves a unit: this share of the way up its posed model. */
    private static final float MOUNT = .8f;
    /** In hex widths: a link's half width, a node's and the relay's radius. */
    private static final float LINK_WIDTH = .02f, NODE_RADIUS = .04f, RELAY_RADIUS = .085f;
    /** A link's least half width on screen, so a far link keeps a thread of light. */
    private static final float LINK_PIXELS = 2.2f;
    /** Below this many pixels a hex the links fade out; at the second they are whole. */
    private static final float FADE_PIXELS = 18, WHOLE_PIXELS = 40;
    /** The arcs' strength, and the pulse's on top of it, its length along the arc and its speed in hexes a second. */
    private static final float ALPHA = .5f, PULSE = 1.1f, PULSE_LENGTH = .06f, PULSE_SPEED = .4f;

    /** Where a shown unit's link leaves it, as {@code anchor} finds it on its posed model; false while not shown. */
    interface Anchors {
        boolean anchor(int unitId, Vector3 result);
    }

    private final Vector3 a = new Vector3(), b = new Vector3(), from = new Vector3(), to = new Vector3();

    /**
     * Fills {@code batch} with the links of {@code status} between the units {@code anchors} places, pulsing at
     * {@code seconds}.
     *
     * @return the quads filled
     */
    int collect(GpuEffectBatch batch, Camera camera, GpuBattleStatus.Snapshot status, Anchors anchors, float seconds) {
        batch.begin();
        if (status.links().stream().noneMatch(GpuBattleStatus.Link::network)) {
            return 0;
        }
        Map<Integer, GpuBattleStatus.Side> sides = new HashMap<>();
        status.units().forEach(unit -> sides.put(unit.id(), unit.side()));
        Map<Integer, Integer> networks = new HashMap<>();
        Set<Integer> nodes = new LinkedHashSet<>();
        for (GpuBattleStatus.Link link : status.links()) {
            if (link.kind() == GpuBattleStatus.Link.Kind.C3_NETWORK) {
                join(networks, link.fromId(), link.toId());
            } else if (link.kind() == GpuBattleStatus.Link.Kind.C3 && anchors.anchor(link.fromId(), a)
                  && anchors.anchor(link.toId(), b)) {
                arc(batch, camera, a, b, ARCH, tint(sides, link.fromId()), phase(link.fromId(), link.toId()), seconds);
                nodes.add(link.fromId());
                nodes.add(link.toId());
            }
        }
        Map<Integer, List<Integer>> members = new LinkedHashMap<>();
        for (int id : networks.keySet()) {
            members.computeIfAbsent(root(networks, id), ignored -> new ArrayList<>()).add(id);
        }
        Vector3 relay = new Vector3();
        for (List<Integer> network : members.values()) {
            Map<Integer, Vector3> shown = new LinkedHashMap<>();
            for (int id : network) {
                Vector3 point = new Vector3();
                if (anchors.anchor(id, point)) {
                    shown.put(id, point);
                }
            }
            if (shown.size() < 2) {
                continue;
            }
            relay.setZero();
            float top = -Float.MAX_VALUE;
            for (Vector3 point : shown.values()) {
                relay.add(point);
                top = Math.max(top, point.z);
            }
            relay.scl(1f / shown.size());
            relay.z = top + RELAY_RISE * BoardGeometry.level();
            float tint = tint(sides, network.getFirst());
            shown.forEach((id, point) -> {
                arc(batch, camera, point, relay, SPOKE_ARCH, tint, phase(id, network.size()), seconds);
                nodes.add(id);
            });
            batch.billboard(camera, relay, RELAY_RADIUS * BoardGeometry.width(), RELAY, fade(camera, relay), tint);
        }
        for (int id : nodes) {
            if (anchors.anchor(id, a)) {
                batch.billboard(camera, a, NODE_RADIUS * BoardGeometry.width(), NODE, ALPHA * fade(camera, a),
                      tint(sides, id));
            }
        }
        return batch.size();
    }

    /** An arc rising from {@code start} to {@code end}, its pulse running toward {@code end}. */
    private void arc(GpuEffectBatch batch, Camera camera, Vector3 start, Vector3 end, float arch, float tint,
          float offset, float seconds) {
        float ground = Vector3.dst(start.x, start.y, 0, end.x, end.y, 0);
        float rise = arch * ground;
        float hexes = Math.max(start.dst(end) / BoardGeometry.width(), .5f);
        float pulse = (seconds * PULSE_SPEED / hexes + offset) % 1;
        point(start, end, rise, 0, from);
        for (int i = 1; i <= SEGMENTS; i++) {
            float t = i / (float) SEGMENTS;
            point(start, end, rise, t, to);
            float middle = t - .5f / SEGMENTS;
            float lit = (middle - pulse) / PULSE_LENGTH;
            float alpha = (ALPHA + PULSE * (float) Math.exp(-lit * lit)) * fade(camera, to);
            float width = Math.max(LINK_WIDTH * BoardGeometry.width(),
                  LINK_PIXELS * BoardCamera.worldUnitsPerPixel(camera, to));
            batch.ribbon(camera, from, to, width, LINK, alpha, tint);
            from.set(to);
        }
    }

    private static void point(Vector3 start, Vector3 end, float rise, float t, Vector3 result) {
        result.set(start).lerp(end, t).add(0, 0, 4 * t * (1 - t) * rise);
    }

    /** Links fade out where a hex shrinks to a few pixels, before they would crowd the whole board. */
    private static float fade(Camera camera, Vector3 at) {
        float pixels = BoardGeometry.width() / BoardCamera.worldUnitsPerPixel(camera, at);
        return MathUtils.clamp((pixels - FADE_PIXELS) / (WHOLE_PIXELS - FADE_PIXELS), 0, 1);
    }

    /** Where a unit's link leaves it, high on its {@code posed} model; false without one. */
    static boolean anchor(ModelInstance posed, Vector3 result) {
        if (posed == null) {
            return false;
        }
        BoundingBox bounds = UnitBounds.world(posed);
        bounds.getCenter(result);
        result.z = bounds.min.z + MOUNT * bounds.getHeight();
        return true;
    }

    private static float tint(Map<Integer, GpuBattleStatus.Side> sides, int id) {
        return GpuPhaseHeader.sideColor(sides.getOrDefault(id, GpuBattleStatus.Side.ALLY)).toFloatBits();
    }

    /** Arcs start their pulses apart, so a network never blinks in step. */
    private static float phase(int first, int second) {
        return (first * .618f + second * .382f) % 1;
    }

    private static void join(Map<Integer, Integer> networks, int first, int second) {
        networks.putIfAbsent(first, first);
        networks.putIfAbsent(second, second);
        networks.put(root(networks, first), root(networks, second));
    }

    private static int root(Map<Integer, Integer> networks, int id) {
        int parent = networks.get(id);
        return parent == id ? id : root(networks, parent);
    }
}
