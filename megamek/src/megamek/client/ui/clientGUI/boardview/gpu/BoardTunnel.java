/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import megamek.common.board.Coords;
import megamek.common.board.RailRoute;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** Cosmetic portals at authored road exits blocked by a tall wall. Never adds a game connection. */
record BoardTunnel(Coords road, int direction, Vector3 origin, Vector3 along, BoardRoad.Kind kind, boolean bridge,
      float widthScale, Bore bore) {
    static final String ASSET = "scenery/road/road-tunnel";
    static final String BRIDGE_ASSET = "scenery/road/road-tunnel-bridge";
    // Asset contract: mm-data tools/board-models/road-tunnel.md. +Y points into the cliff, Z is up.
    /** The opening's half width; its elliptical arch rises ARCH_RISE above the piers' SPRING. */
    static final float HALF_WIDTH = 17.5f, SPRING = 6.9f, ARCH_RISE = 10.925f;
    /** Authored GLBs have a road's 30px carriageway; only their lateral dimension follows a wider carried route. */
    static final float ASSET_ROAD_HALF = 15;
    /** The portal's shell, its half width and roof. */
    static final float SHELL_HALF = 22.25f, ROOF = 22.1f;
    /** The headwall on the shell's front (mm-data road_tunnel.py): its cap's top, and its back in from the opening. */
    static final float HEADWALL = 26, HEADWALL_BACK = 1.75f;
    static final float DEPTH = 36;
    /** How far the opening stands in front of the hex's edge, in tile pixels. */
    static final float SETBACK = 3;
    static final int ARCH_SEGMENTS = 16;
    /** Ground portals have six-pixel wing walls that flare out and drop towards the road (mm-data road_tunnel.py). */
    private static final float WING_ROOT = 21.4f, WING_END = 27.4f, WING_LENGTH = 6, WING_HIGH = 9.2f, WING_LOW = 4;
    /** Over how far the ground eases back to its own shape above the wings, and over how far their ends sink into it. */
    static final float WING_EASE = 6, WING_BURY = 3;

    static List<BoardTunnel> entrances(BoardScene scene, BoardScene.Tile tile) {
        var result = mouths(scene, tile);
        for (int i = 0; i < result.size(); i++) { result.set(i, result.get(i).connect(scene)); }
        return List.copyOf(result);
    }

    private static List<BoardTunnel> mouths(BoardScene scene, BoardScene.Tile tile) {
        List<BoardTunnel> result = new ArrayList<>();
        if (BoardRoad.rendered(tile)) {
            entrances(scene, tile, tile.roadExits(), BoardRoadGrade.ground(tile), tile.road(), false, result);
        }
        // A deck's road continues into the wall on its own sides.
        var feature = BoardBridge.feature(tile);
        if (feature != null && tile.deckRoad() != BoardRoad.Kind.NONE) {
            entrances(scene, tile, tile.deckRoadExits(), tile.elevation() + feature.elevation(), tile.deckRoad(), true, result);
        }
        return result;
    }

    private static void entrances(BoardScene scene, BoardScene.Tile tile, int exits, float elevation,
          BoardRoad.Kind kind, boolean bridge, List<BoardTunnel> result) {
        for (int d = 0; d < 6; d++) {
            if ((exits & 1 << d) == 0) { continue; }
            var next = scene.tile(tile.coords().translated(d));
            if (next == null || next.liquid().present()
                  || (bridge && BoardBridge.connected(tile, next, d))
                  || (next.elevation() - elevation) * BoardGeometry.level() < 20 * BoardGeometry.hexScale()) { continue; }
            // Ground roads keep their existing two-hex grading. A suspended deck instead meets the cliff at deck height.
            if (!bridge && (next.elevation() - elevation <= 2 || BoardSurface.hasRoadApproach(tile, next, d))) { continue; }
            Vector3 center = BoardGeometry.center(tile.coords(), elevation);
            Vector3 neighbor = BoardGeometry.center(next.coords(), elevation);
            Vector3 along = new Vector3(neighbor).sub(center).nor();
            Vector3 origin = center.lerp(neighbor, .5f).mulAdd(along, -SETBACK * BoardGeometry.hexScale());
            origin.z += GpuRoads.SURFACE_LIFT * BoardGeometry.hexScale();
            int rails = bridge ? tile.features().stream().map(BoardScene.Feature::decoration)
                  .filter(route -> RailRoute.kind(route) == RailRoute.Kind.RAIL && RailRoute.onDeck(route))
                  .mapToInt(route -> route.connections()).reduce(0, (a, b) -> a | b) : tile.railExits();
            float half = (rails & 1 << d) != 0 ? BoardRoad.CORRIDOR_HALF : kind.halfWidth;
            result.add(new BoardTunnel(tile.coords(), d, origin, along, kind, bridge, half / ASSET_ROAD_HALF, Bore.CLOSED));
        }
    }

    /** Half the span the face a portal is set into keeps flat: its shell's, or to just past its wings' ends. */
    private float span() { return bridge ? SHELL_HALF : WING_END + .6f; }

    String asset() { return bridge ? BRIDGE_ASSET : ASSET; }

    /** The closest facing road across one or two intervening hexes. A deck and ground may share an edge. */
    private BoardTunnel opposite(BoardScene scene) {
        int reverse = (direction + 3) % 6;
        for (int distance = 2; distance <= 3; distance++) {
            var tile = scene.tile(road.translated(direction, distance));
            if (tile == null) { break; }
            if (((tile.roadExits() | tile.deckRoadExits()) & (1 << reverse)) != 0) {
                BoardTunnel best = null;
                for (var candidate : mouths(scene, tile)) {
                    if (candidate.direction != reverse) { continue; }
                    if (best == null || Math.abs(candidate.origin.z - origin.z) < Math.abs(best.origin.z - origin.z)) {
                        best = candidate;
                    }
                }
                if (best != null) { return best; }
            }
            if (tile.liquid().present()) { break; }
        }
        return null;
    }

    private BoardTunnel connect(BoardScene scene) {
        var other = opposite(scene);
        // A lower road and a bridge can both face the same mouth. Only join a reciprocal pair.
        if (other == null || !equals(other.opposite(scene))) { return this; }
        float scale = BoardGeometry.hexScale();
        // Use the lattice spacing, independent of world-coordinate rounding, so equivalent portals share a mesh.
        int span = road.distance(other.road) - 1;
        float spacing = direction % 3 == 0 ? BoardGeometry.height()
              : (float) Math.hypot(BoardGeometry.width() * .75f, BoardGeometry.height() * .5f);
        float rise = (other.origin.z - origin.z) / scale;
        if (span == 2) {
            // The roof must fit under both high hexes at the hidden seam, even when the exits differ in level.
            float cover = Math.min(scene.tile(road.translated(direction)).elevation(),
                  scene.tile(other.road.translated(other.direction)).elevation()) * BoardGeometry.level();
            if (cover < (origin.z + other.origin.z) * .5f + (SPRING + ARCH_RISE) * scale) { return this; }
        }
        var half = new Bore(SETBACK + spacing * span / (2 * scale), rise * .5f,
              (widthScale + other.widthScale) * .5f / widthScale, HALF_WIDTH * widthScale > BoardGeometry.TILE_WIDTH / 4);
        return new BoardTunnel(road, direction, origin, along, kind, bridge, widthScale, half);
    }

    /** Each approach owns half of a through tunnel, in local model units. Its headwall and wings stay put. */
    record Bore(float depth, float rise, float endWidth, boolean wide) {
        static final Bore CLOSED = new Bore(DEPTH, 0, 1, false);

        boolean open() { return depth > DEPTH; }

        /** Light from the two mouths meets at the midpoint. An isolated portal still fades to complete black. */
        float light(float distance) {
            float t = Math.clamp((distance - SETBACK) / (depth - SETBACK), 0, 1);
            float ambient = open() ? .24f * DEPTH / depth : 0;
            return ambient + (1 - ambient) * (float) Math.pow(1 - t, 2.2);
        }

        RigidGlb.Data model(File root, String asset) {
            // Only the near mesh contains the road floor. Keep the complete shell at every distance.
            var model = (RigidGlb.Data) RigidGlb.loadLods(RigidGlb.source(root, asset), root.toPath()).getFirst();
            for (var mesh : model.meshes) {
                var vertices = mesh.vertices;
                var fitted = new BitSet();
                for (int p = 0; p < mesh.parts.length; p++) {
                    var part = mesh.parts[p];
                    boolean lining = part.id.equals("tunnel-lining");
                    if (lining && open()) {
                        part = new ModelMeshPart(part.id, withoutEndWall(vertices, part.indices));
                        mesh.parts[p] = part;
                    }
                    boolean floor = part.id.equals("tunnel-floor");
                    if (!lining && !floor) { continue; }
                    for (short index : part.indices) {
                        int vertex = Short.toUnsignedInt(index);
                        if (fitted.get(vertex)) { continue; }
                        fitted.set(vertex);
                        int i = vertex * RigidGlb.STRIDE;
                        // The shoulder starts .02 below the approach. Continue an uphill grade under the apron
                        // at the first pier too, or its lower edge rises above the shoulder before the road does.
                        if (vertices[i + 2] == 0 && Math.abs(vertices[i + 3]) > .99f) {
                            float drop = Math.max(0, SETBACK - vertices[i + 1]) * Math.max(0, rise) / (depth - SETBACK);
                            vertices[i + 2] = -.08f - drop;
                        }
                        if (open()) { extend(vertices, i, floor); }
                    }
                }
            }
            return model;
        }

        private static short[] withoutEndWall(float[] vertices, short[] indices) {
            int count = 0;
            for (int i = 0; i < indices.length; i += 3) {
                if (vertices[Short.toUnsignedInt(indices[i]) * RigidGlb.STRIDE + 1] == DEPTH
                      && vertices[Short.toUnsignedInt(indices[i + 1]) * RigidGlb.STRIDE + 1] == DEPTH
                      && vertices[Short.toUnsignedInt(indices[i + 2]) * RigidGlb.STRIDE + 1] == DEPTH) { continue; }
                System.arraycopy(indices, i, indices, count, 3);
                count += 3;
            }
            return Arrays.copyOf(indices, count);
        }

        private void extend(float[] v, int i, boolean floor) {
            float y = v[i + 1];
            if (y <= SETBACK) {
                // A rail corridor overhangs the hex corners. Bring the floor and shoulders under the approach.
                if (wide && v[i + 5] > .99f) {
                    v[i + 1] = -1.25f;
                    v[i + 2] = -.065f;
                } else if (endWidth > 1 && v[i + 5] > .99f && Math.abs(v[i]) == HALF_WIDTH) {
                    v[i] *= 1 + (endWidth - 1) * SETBACK / (depth - SETBACK);
                }
                return;
            }
            float t = (y - SETBACK) / (DEPTH - SETBACK);
            float width = 1 + (endWidth - 1) * t;
            float shift = v[i] * (endWidth - 1);
            // The lining wraps around the arch, with one repeat every 24 model units along the wall.
            if (!floor && v[i + 5] < .5f) { v[i + 10] += (depth - DEPTH) * t / 24; }
            v[i] *= width;
            v[i + 1] = SETBACK + (depth - SETBACK) * t;
            v[i + 2] += rise * t;
            // Inverse transpose of the local taper, grade and longitudinal stretch.
            v[i + 3] /= width;
            v[i + 4] = (v[i + 4] * (DEPTH - SETBACK) - shift * v[i + 3] - rise * v[i + 5]) / (depth - SETBACK);
            float shade = light(v[i + 1]) * (floor ? 1 : .39f);
            v[i + 6] = v[i + 7] = v[i + 8] = shade;
        }
    }

    /** How far a world point lies in from the opening, in tile pixels. */
    float depth(float x, float y) { return ((x - origin.x) * along.x + (y - origin.y) * along.y) / BoardGeometry.hexScale(); }

    Matrix4 transform() {
        float turn = (float) Math.toDegrees(Math.atan2(-along.x, along.y));
        float scale = BoardGeometry.hexScale();
        return new Matrix4().setToTranslation(origin).rotate(Vector3.Z, turn).scale(scale * widthScale, scale, scale);
    }

    private Vector3 local(Vector3 p) {
        float scale = BoardGeometry.hexScale(), x = (p.x - origin.x) / scale, y = (p.y - origin.y) / scale;
        return new Vector3((x * along.y - y * along.x) / widthScale, x * along.x + y * along.y, (p.z - origin.z) / scale);
    }

    /** How far ahead of the face the flat face's span reaches, in tile pixels: past the wing walls' ends. */
    private float reach() { return bridge ? 8 : WING_LENGTH + 2; }

    /** Over how many tile pixels the rock round a portal eases back to its natural face, above and beside it. */
    private static final float RELIEF_RISE = 36, RELIEF_SIDE = 16;

    /**
     * The share of a cliff's rock relief that stands at (x, y, z) round the portal: none on the face it is set into,
     * up to just above its roof, all of it {@link #RELIEF_SIDE} beside the flat span and {@link #RELIEF_RISE} above.
     */
    float relief(float x, float y, float z) {
        Vector3 p = local(new Vector3(x, y, z));
        float beside = Math.max((Math.abs(p.x) - span()) * widthScale, Math.max(-reach() - p.y, p.y - DEPTH - 2));
        return Math.max(BoardRelief.smooth(beside / RELIEF_SIDE), BoardRelief.smooth((p.z - ROOF - 3) / RELIEF_RISE));
    }

    /**
     * Moves a point of the ground ahead of a ground portal sideways out of its wing walls' span, up to their tops: the
     * slopes beside the approach stand behind the walls, which retain them, instead of burying them.
     */
    void clearWings(Vector3 point) {
        if (bridge) { return; }
        Vector3 p = local(point);
        if (p.y >= 0 || p.y <= -WING_LENGTH) { return; }
        float progress = Math.clamp(-p.y / WING_LENGTH, 0, 1);
        float outer = WING_ROOT + (WING_END - WING_ROOT) * progress, top = WING_HIGH + (WING_LOW - WING_HIGH) * progress;
        float share = (1 - BoardRelief.smooth((p.z - top) / WING_EASE))
              * BoardRelief.smooth((p.y + WING_LENGTH) / WING_BURY);
        float move = (outer - Math.abs(p.x)) * widthScale * BoardGeometry.hexScale() * share;
        if (move <= 0) { return; }
        float side = p.x < 0 ? -1 : 1;
        point.x += along.y * side * move;
        point.y -= along.x * side * move;
    }

    /** Keep whole decorative rocks clear of the shell, wing walls and the road approaching the mouth. */
    boolean obstructs(Vector3 base, float radius, float height) {
        Vector3 p = local(base);
        float scale = BoardGeometry.hexScale(), r = radius / scale;
        // Above the roof slab only the headwall, along the front, still stands in the way.
        if (p.z >= (p.y < HEADWALL_BACK + r ? HEADWALL : ROOF) + 1 || p.z + height / scale <= -1) { return false; }
        boolean shell = Math.abs(p.x) < span() + r / widthScale
              && p.y > (bridge ? -.1f : -7) - r && p.y < DEPTH + r;
        boolean approach = Math.abs(p.x) < HALF_WIDTH + 1 + r / widthScale && p.y > -36 - r && p.y < r;
        return shell || approach;
    }

    /** Remove only the portal's arch prism from the existing cliff mesh; its surrounding slope stays native. */
    void cut(List<BoardSurface.Face> faces, BoardRelief relief) {
        BoardSurface.subtract(faces, planes().stream()
              .<BoardSurface.Boundary>map(plane -> point -> distance(local(point), plane)).toList(), relief);
    }

    /** The portal's arch prism in its own frame (#local): per plane its normal and offset, positive outside. */
    private static List<float[]> planes() {
        List<float[]> planes = new ArrayList<>();
        planes.add(new float[] { 1, 0, 0, HALF_WIDTH });
        planes.add(new float[] { -1, 0, 0, HALF_WIDTH });
        planes.add(new float[] { 0, 1, 0, DEPTH });
        planes.add(new float[] { 0, -1, 0, .1f });
        planes.add(new float[] { 0, 0, -1, .1f });
        for (int i = 0; i < ARCH_SEGMENTS; i++) {
            double a = i * Math.PI / ARCH_SEGMENTS, b = (i + 1) * Math.PI / ARCH_SEGMENTS;
            float ax = HALF_WIDTH * (float) Math.cos(a), az = SPRING + ARCH_RISE * (float) Math.sin(a);
            float bx = HALF_WIDTH * (float) Math.cos(b), bz = SPRING + ARCH_RISE * (float) Math.sin(b);
            float nx = bz - az, nz = ax - bx;
            planes.add(new float[] { nx, 0, nz, nx * ax + nz * az });
        }
        return planes;
    }

    private static float distance(Vector3 p, float[] plane) {
        return p.x * plane[0] + p.y * plane[1] + p.z * plane[2] - plane[3];
    }
}
