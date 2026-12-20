/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Places an armed hex's weapons on the same kit as its terrain. Only the finished anchors survive assembly. */
final class BuildingMounts {
    /** Reach either side of the wall line through the deepest sloping armour. */
    private static final float PROBE = 10;

    /** Capture the selected kit and its links, without loading geometry on the Swing thread. */
    record Hull(String asset, float scale, float rotation, int facing, int height, long seed, List<Integer> reach, boolean stepped) {
        static Hull capture(BoardScene scene, Coords coords, int facing) {
            var tile = scene.tile(coords);
            var feature = tile == null ? null : KitDoors.building(tile);
            if (feature == null || !TilesetScenery.generatedKit(feature.asset())) { return null; }
            int height = Math.round(feature.height());
            int[] reach = ConnectedKit.reach(scene, tile, height);
            return new Hull(feature.asset(), feature.footprintScale(), feature.rotation(), facing, height,
                  GpuBuilding.seed(tile, feature), Arrays.stream(reach).boxed().toList(), HexAppearance.steppedBuilding(tile.appearance()));
        }
    }

    /** A position and normal in the unit's frame, with the width available along the wall in kit units. */
    record Seat(float x, float y, float angle, float width) { }

    private final Hull hull;
    private final ConnectedKit.Kit kit;
    private final List<ConnectedKit.Placement> pieces;
    private final Map<Integer, List<Vector3>> surfaces = new HashMap<>();
    private final Map<Integer, List<double[][]>> outlines = new HashMap<>();
    private final int base;
    private final boolean capped;

    BuildingMounts(UnitModelState.Building building) {
        hull = building.hull();
        // Count storeys down from the roof. A buried building has fewer visible storeys than floors.
        base = hull == null ? 0 : hull.height() - building.height();
        kit = hull == null ? null : GpuBuilding.kit(hull.asset(), hull.scale());
        capped = kit != null && ConnectedKit.capped(kit, hull.stepped());
        pieces = kit == null || building.walls().isEmpty() ? List.of()
              : ConnectedKit.placements(kit, 0, hull.height(), hull.reach().stream().mapToInt(Integer::intValue).toArray(),
                    0, hull.seed(), hull.stepped());
    }

    /** Linked walls close above a shorter neighbour. A stepped storey instead has a new outline there. */
    private int links(int floor) {
        int links = 0;
        for (int d = 0; d < 6; d++) { if (hull.reach().get(d) > floor) { links |= 1 << d; } }
        return links;
    }

    private static double[][] hexSide(int side) {
        return new double[][] { KitOutline.hexCorner(side), KitOutline.hexCorner(side + 5) };
    }

    /** The outside walls in board directions. A lone kit may have its own rotation independent of the unit. */
    private List<double[][]> walls(int floor) {
        int mask = links(capped ? 0 : floor);
        return outlines.computeIfAbsent(mask, key -> {
            var runs = KitDoors.runs(kit.doors(), key, key == links(0));
            if (hull.rotation() != 0) {
                for (var run : runs) {
                    for (int i = 0; i < 2; i++) { run[i] = KitOutline.turnPoint(run[i], -hull.rotation() / 60.0); }
                }
            }
            return runs;
        });
    }

    /** Share each face between its casemates, splitting a row at bends. Each next slot goes where it has most room. */
    List<Seat> seats(UnitModelState.Wall wall, int count) {
        int side = Math.floorMod(wall.face() + (hull == null ? 0 : hull.facing()), 6);
        int floor = Math.max(0, wall.floor() + base);
        var spans = hull == null ? List.<KitDoors.Span>of() : KitDoors.spans(walls(floor), side);
        if (spans.isEmpty()) {
            // A closing cap runs along the hexside itself, also the only reference for a preview without a kit.
            var edge = hexSide(side);
            spans = List.of(new KitDoors.Span(edge[0], edge[1], 0, 1, KitOutline.R, KitOutline.H, 0));
        }
        int[] slots = new int[spans.size()];
        for (int i = 0; i < count; i++) {
            int best = 0;
            for (int j = 1; j < spans.size(); j++) {
                if (spans.get(j).length() / (slots[j] + 1) > spans.get(best).length() / (slots[best] + 1)) { best = j; }
            }
            slots[best]++;
        }
        List<Seat> result = new ArrayList<>();
        for (int i = 0; i < spans.size(); i++) {
            var span = spans.get(i);
            var n = KitOutline.normal(span.p(), span.q());
            for (int j = 0; j < slots[i]; j++) {
                double[] at = span.at(span.from() + (j + .5) / slots[i] * (span.to() - span.from()));
                result.add(seat(at, n, floor, span.length() / slots[i]));
            }
        }
        return result;
    }

    /** The wall line gives the bearing. Its actual outer skin at this floor includes armour, slopes and recessed bays. */
    private Seat seat(double[] at, double[] n, int floor, double width) {
        if (hull != null) {
            var ray = new Ray(new Vector3((float) at[0], (float) at[1], (floor + .5f) * GpuBuilding.LEVEL_HEIGHT),
                  new Vector3((float) -n[0], (float) -n[1], 0));
            ray.origin.mulAdd(ray.direction, -PROBE);
            var triangles = surfaces.computeIfAbsent(floor, this::surface);
            // The exact middle often falls on a window sill or the seam between two panels. Straddle it.
            var offset = new Vector3(ray.direction.y, -ray.direction.x, 1).scl(.03f);
            ray.origin.add(offset);
            float distance = Intersector.meshDistance(ray, triangles);
            ray.origin.mulAdd(offset, -2);
            distance = Math.min(distance, Intersector.meshDistance(ray, triangles));
            if (distance <= 2 * PROBE) {
                at[0] += n[0] * (PROBE - distance);
                at[1] += n[1] * (PROBE - distance);
            }
            at = KitOutline.turnPoint(at, -hull.facing());
            n = KitOutline.turnPoint(n, -hull.facing());
        }
        return new Seat((float) at[0], (float) at[1], (float) Math.toDegrees(Math.atan2(n[0], n[1])), (float) width);
    }

    private List<Vector3> surface(int floor) {
        List<Vector3> triangles = new ArrayList<>();
        for (var piece : pieces) {
            if (piece.level() == floor && !piece.role().startsWith("roof")) {
                triangles.addAll(ConnectedKit.triangles(kit, 0, piece));
            }
        }
        if (hull.rotation() != 0) {
            var turn = new Quaternion(Vector3.Z, hull.rotation());
            triangles.forEach(turn::transform);
        }
        return triangles;
    }

    /** Centre a roof turret in the room between its exterior walls and the hexsides shared with neighbouring decks. */
    float[] roofSpot() {
        if (hull == null || links(0) == 0) { return new float[2]; }
        var runs = new ArrayList<>(walls(hull.height() - 1));
        int mask = links(capped ? 0 : hull.height() - 1);
        for (int d = 0; d < 6; d++) { if ((mask & 1 << d) != 0) { runs.add(hexSide(d)); } }
        List<double[]> limits = new ArrayList<>();
        for (var run : runs) {
            double[] n = KitOutline.normal(run[0], run[1]);
            limits.add(new double[] { -n[0], -n[1], n[0] * run[0][0] + n[1] * run[0][1] });
        }
        double[] best = { 0, 0 };
        double clearance = room(limits, 0, 0);
        for (int x = (int) -KitOutline.H; x <= KitOutline.H; x++) {
            for (int y = (int) -KitOutline.H; y <= KitOutline.H; y++) {
                double room = room(limits, x, y);
                if (room > clearance + 1e-6) { clearance = room; best[0] = x; best[1] = y; }
            }
        }
        best = KitOutline.turnPoint(best, -hull.facing());
        return new float[] { (float) best[0], (float) best[1] };
    }

    private static double room(List<double[]> limits, double x, double y) {
        double room = Double.MAX_VALUE;
        for (double[] limit : limits) { room = Math.min(room, limit[0] * x + limit[1] * y + limit[2]); }
        return room;
    }
}
