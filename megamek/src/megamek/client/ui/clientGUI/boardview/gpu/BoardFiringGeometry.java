/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.board.Coords;

/** Presentation geometry only: attack legality and the range edges arrive from the Swing board. */
final class BoardFiringGeometry {
    /** Hide all declared firing arrows while combat is playing, regardless of selection. */
    static final boolean HIDE_TARGET_ARROWS_DURING_ATTACKS = true;
    /** Contour height above the highest adjoining surface, in board elevation levels. */
    static final float RANGE_HEIGHT = 1;
    /** Clearance above the surface, in tactical units. */
    static final float RANGE_CLEARANCE = 0.6f;
    /** tan(30 degrees), for joins between inset edges of the hex contour. */
    private static final float MITER = 0.5774f;
    /** Beam width as a fraction of its offset from the hex edge. */
    private static final float FRAME_RATIO = 0.6f;
    /** Scale both the firing line and its arrowhead together. */
    private static final float TARGET_ARROW_SIZE = 1f;

    private BoardFiringGeometry() { }

    /** Keep the lowest corner of a camera-facing letter a third of a level above the surface, including over water. */
    static void rangeLabelCenter(Vector3 out, Camera camera, BoardScene.Tile tile) {
        float[] view = camera.view.val;
        float halfHeight = (BoardGeometry.width() * Math.abs(view[Matrix4.M02])
              + BoardGeometry.height() * Math.abs(view[Matrix4.M12])) / 2;
        out.set(BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
              (tile.elevation() + 1f / 3) * BoardGeometry.level() + halfHeight);
    }

    record RangeEdge(Vector3 bottomA, Vector3 bottomB, Vector3 topA, Vector3 topB) { }

    record RangeSide(BoardScene.RangeBorder border, int edge) { }

    private record RangeVertex(int x, int y, String label, int rgb) { }

    /** Follow each directed boundary once, so texture coordinates continue across hexes and close at the seam. */
    static List<List<RangeSide>> rangeContours(BoardScene scene) {
        Map<RangeVertex, RangeSide> remaining = new LinkedHashMap<>();
        for (BoardScene.RangeBorder border : scene.rangeBorders()) {
            if (scene.tile(border.coords()) == null) {
                continue;
            }
            for (int edge = 0; edge < 6; edge++) {
                if ((border.edges() & (1 << BoardGeometry.edgeDirection(edge))) != 0) {
                    remaining.put(rangeVertex(border, edge), new RangeSide(border, edge));
                }
            }
        }
        List<List<RangeSide>> contours = new ArrayList<>();
        while (!remaining.isEmpty()) {
            List<RangeSide> contour = new ArrayList<>();
            RangeSide side = remaining.values().iterator().next();
            remaining.remove(rangeVertex(side.border(), side.edge()));
            do {
                contour.add(side);
                side = remaining.remove(rangeVertex(side.border(), side.edge() + 1));
            } while (side != null);
            contours.add(contour);
        }
        return contours;
    }

    private static RangeVertex rangeVertex(BoardScene.RangeBorder border, int corner) {
        Vector3 point = BoardGeometry.corner(border.coords(), 0, corner);
        // Integer lattice coordinates avoid floating-point mismatches at shared hex corners.
        return new RangeVertex(Math.round(point.x / (BoardGeometry.width() / 4)),
              Math.round(point.y / (BoardGeometry.height() / 2)), border.label(), border.rgb());
    }

    /** Inset adjoining walls meet at convex and reflex corners without sharing the terrain's edge plane. */
    static RangeEdge rangeWall(BoardScene scene, RangeSide side) {
        RangeEdge wall = rangeEdge(scene, side.border().coords(), side.edge());
        Vector3 along = new Vector3(wall.bottomB().x - wall.bottomA().x,
              wall.bottomB().y - wall.bottomA().y, 0).nor();
        Vector3 inward = new Vector3(Vector3.Z).crs(along);
        float offset = BoardGeometry.MARKER_INSET * BoardGeometry.width() / 2;
        float miter = offset * MITER;
        int mask = side.border().edges();
        boolean convexStart = (mask & (1 << BoardGeometry.edgeDirection(side.edge() - 1))) != 0;
        boolean convexEnd = (mask & (1 << BoardGeometry.edgeDirection(side.edge() + 1))) != 0;
        Vector3 start = new Vector3(inward).scl(offset).mulAdd(along, convexStart ? miter : -miter);
        Vector3 end = new Vector3(inward).scl(offset).mulAdd(along, convexEnd ? -miter : miter);
        return new RangeEdge(wall.bottomA().add(start), wall.bottomB().add(end),
              wall.topA().add(start), wall.topB().add(end));
    }

    /** The selected actor's order traces already come from the board labels. Color other lines by attacker. */
    static List<BoardScene.FiringLine> lines(List<BoardScene.FiringLine> lines,
          GpuBattleStatus.Snapshot status, GpuFireOrders.Snapshot fire) {
        if (lines.isEmpty()) { return List.of(); }
        List<BoardScene.FiringLine> shown = new ArrayList<>(lines.size());
        for (BoardScene.FiringLine line : lines) {
            if (line.attackerId() == fire.actorId()
                  && fire.targets().stream().anyMatch(target -> target.key().equals(line.targetKey()))) {
                continue;
            }
            GpuBattleStatus.UnitStatus attacker = GpuHudState.unit(status, line.attackerId());
            int rgb = attacker == null ? line.rgb()
                  : Color.rgb888(GpuColor.gdx(attacker.side() == GpuBattleStatus.Side.ENEMY ? UiTheme.CORAL
                        : UiTheme.MINT));
            shown.add(rgb == line.rgb() ? line : new BoardScene.FiringLine(line.source(), line.target(), rgb,
                  line.indirect(), line.attackerId(), line.targetKey()));
        }
        return shown;
    }

    static void arrow(BoardScene scene, BoardScene.FiringLine line, GpuBoardMarks.Triangle sink) {
        Color color = new Color((line.rgb() << 8) | 255);
        List<Vector3> path = trajectory(scene, line);
        float radius = .725f * BoardGeometry.hexScale() * TARGET_ARROW_SIZE;
        for (int i = 1; i < path.size(); i++) {
            tube(sink, path.get(i - 1), path.get(i), radius, color, 1);
        }
        Vector3 end = path.getLast();
        Vector3 direction = new Vector3(end).sub(path.get(path.size() - 2)).nor();
        float length = Math.min(12 * BoardGeometry.hexScale(), path.getFirst().dst(end) * .2f) * TARGET_ARROW_SIZE;
        Vector3 base = new Vector3(end).mulAdd(direction, -length);
        Vector3[] ring = ring(base, end, length * .2f);
        for (int i = 0; i < ring.length; i++) {
            sink.triangle(new Vector3(base).add(ring[i]), new Vector3(base).add(ring[(i + 1) % ring.length]),
                  end, color, 1);
        }
    }

    static Vector3 thickness(RangeEdge edge) {
        Vector3 along = new Vector3(edge.bottomB().x - edge.bottomA().x,
              edge.bottomB().y - edge.bottomA().y, 0).nor();
        return new Vector3(Vector3.Z).crs(along)
              .scl(BoardGeometry.MARKER_INSET * BoardGeometry.width() / 2 * FRAME_RATIO);
    }

    /** The frame uses a translucent skirt, a brighter cap and a nearly opaque top rail. */
    static void range(RangeEdge edge, Color color, GpuBoardMarks.Triangle sink) {
        Vector3 a = edge.bottomA(), b = edge.bottomB(), c = edge.topB(), d = edge.topA();
        Vector3 shift = thickness(edge);
        Vector3 innerA = new Vector3(a).add(shift), innerB = new Vector3(b).add(shift);
        Vector3 innerC = new Vector3(c).add(shift), innerD = new Vector3(d).add(shift);
        float opacity = 0.18f;
        if (!BoardTactical.SCROLLING_RANGE_LABELS) {
            sink.quad(a, b, c, d, color, opacity);
            sink.quad(innerB, innerA, innerD, innerC, color, opacity);
        }
        sink.quad(a, innerA, innerB, b, color, opacity);
        sink.quad(a, d, innerD, innerA, color, opacity);
        sink.quad(b, innerB, innerC, c, color, opacity);
        sink.quad(d, c, innerC, innerD, color, opacity * 1.5f);
        tube(sink, d, c, .65f * BoardGeometry.hexScale(), color, .85f);
    }

    private static Vector3[] ring(Vector3 start, Vector3 end, float radius) {
        Vector3 direction = new Vector3(end).sub(start).nor();
        Vector3 side = new Vector3(direction).crs(Math.abs(direction.z) > .95f ? Vector3.Y : Vector3.Z)
              .nor().scl(radius);
        Vector3 up = new Vector3(direction).crs(side).nor().scl(radius);
        return new Vector3[] { side, up, new Vector3(side).scl(-1), new Vector3(up).scl(-1) };
    }

    private static void tube(GpuBoardMarks.Triangle sink, Vector3 start, Vector3 end, float radius,
          Color color, float opacity) {
        if (start.dst2(end) < .0001f) { return; }
        Vector3[] ring = ring(start, end, radius);
        for (int i = 0; i < ring.length; i++) {
            Vector3 a = ring[i], b = ring[(i + 1) % ring.length];
            sink.quad(new Vector3(start).add(a), new Vector3(start).add(b),
                  new Vector3(end).add(b), new Vector3(end).add(a), color, opacity);
        }
    }

    static List<Vector3> trajectory(BoardScene scene, BoardScene.FiringLine line) {
        Vector3 start = BoardGeometry.center(line.source().coords(), line.source().elevation());
        Vector3 end = BoardGeometry.center(line.target().coords(), line.target().elevation());
        if (!line.indirect() || start.dst2(end) < 0.01f) {
            return List.of(start, end);
        }
        float lift = Math.max(3 * BoardGeometry.level(), start.dst(end) * 0.2f);
        for (Coords coords : Coords.intervening(line.source().coords(), line.target().coords())) {
            BoardScene.Tile tile = scene.tile(coords);
            if (tile == null || coords.equals(line.source().coords()) || coords.equals(line.target().coords())) {
                continue;
            }
            float[] interval = BoardGeometry.crossing(start, end, coords);
            if (interval == null) {
                continue;
            }
            float roof = tile.elevation();
            for (BoardScene.Feature feature : tile.features()) {
                roof = Math.max(roof, tile.elevation() + feature.elevation() + feature.height());
            }
            float clearance = (roof + 1) * BoardGeometry.level();
            // A concave parabola's lowest clearance over a flat hex is at entry or exit, not its centre.
            for (float t : interval) {
                if (t > 0 && t < 1) {
                    lift = Math.max(lift, (clearance - start.z - (end.z - start.z) * t) / (4 * t * (1 - t)));
                }
            }
        }
        // Bound tessellation error below the one-level clearance even beside a very tall, nearby ridge.
        int segments = Math.max(32, (int) Math.ceil(Math.sqrt(lift / (0.05f * BoardGeometry.level()))));
        segments = Math.max(segments, (int) Math.ceil(start.dst(end) / (BoardGeometry.height() / 4)));
        List<Vector3> result = new ArrayList<>(segments + 1);
        for (int i = 0; i <= segments; i++) {
            float t = i / (float) segments;
            result.add(new Vector3(start).lerp(end, t).add(0, 0, 4 * lift * t * (1 - t)));
        }
        return result;
    }

    static RangeEdge rangeEdge(BoardScene scene, Coords coords, int edge) {
        return new RangeEdge(ridgeCorner(scene, coords, edge, false), ridgeCorner(scene, coords, edge + 1, false),
              ridgeCorner(scene, coords, edge, true), ridgeCorner(scene, coords, edge + 1, true));
    }

    private static Vector3 ridgeCorner(BoardScene scene, Coords coords, int corner, boolean top) {
        // Tile elevation is the surface level, including over water; waterDepth only lowers the lakebed.
        float level = scene.tile(coords).elevation();
        // All three hexes touching a vertex use the same ridge height, so adjoining walls never jump apart.
        for (int edge : new int[] { corner - 1, corner }) {
            BoardScene.Tile neighbor = scene.tile(coords.translated(BoardGeometry.edgeDirection(edge)));
            if (neighbor != null) {
                level = top ? Math.max(level, neighbor.elevation()) : Math.min(level, neighbor.elevation());
            }
        }
        return BoardGeometry.corner(coords, level + (top ? RANGE_HEIGHT : 0), corner)
              .add(0, 0, RANGE_CLEARANCE * BoardGeometry.hexScale());
    }
}
