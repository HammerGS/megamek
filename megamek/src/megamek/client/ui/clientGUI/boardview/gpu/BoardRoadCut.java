/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.megamek.render.math.Vector3;

/**
 * The ground carriageways reserve. {@link #mesh} lays each reserved piece of a hex at its road's grade, beside the hex's
 * own level top where one is given; {@link #clip} removes any other terrain standing over the reserved ground and closes
 * what is left with vertical cut faces down (or up) to the road. Both share one plane sweep, so the two sides of every
 * boundary share its vertices and the cut faces meet them exactly.
 */
final class BoardRoadCut {
    /** A reserved piece: the ground of one grade inside the hex. */
    private record Piece(Area area, BoardRoadGrade grade) { }

    record Point(float x, float y) { }

    private record Segment(float ax, float ay, float bx, float by) {
        float x(float y) {
            return ay == by ? ax : ax + (bx - ax) * (y - ay) / (by - ay);
        }
        float low() { return Math.min(ay, by); }
        float high() { return Math.max(ay, by); }
    }

    /** Which ground a point of the plane lies on: a source index, or {@link #OUTSIDE} where nothing is meshed. */
    private interface Classifier { int source(float x, float y); }

    private interface Triangles { void triangle(Point a, Point b, Point c, int source); }

    /** The sweep's segments, split at every crossing, and its parts. */
    private record Sweep(List<Segment> segments, List<Part> parts) { }

    /** A part of a sweep row between two segments, all of one source, as classified at its middle. */
    private record Part(float bottom, float top, Segment left, Segment right, int source) {
        float x() { return (left.x(y()) + right.x(y())) / 2; }
        float y() { return (bottom + top) / 2; }
    }

    private static final int OUTSIDE = -2, TOP = -1;
    /** Barycentric probes of the centre and three edge midpoints of a replacement triangle. */
    private static final float[][] FLAT_PROBES = { { 1 / 3f, 1 / 3f }, { .5f, 0 }, { 0, .5f }, { .5f, .5f } };

    /** A cut face's two edges, its top and its foot, from a to b, facing (fx, fy) towards the lower side. */
    interface WallBuilder {
        void wall(Vector3 topA, Vector3 lowA, Vector3 topB, Vector3 lowB, float facingX, float facingY);
    }

    private final Area top;
    private final float level;
    private final List<Piece> pieces = new ArrayList<>();
    private final List<Segment> segments = new ArrayList<>();
    private final Area reserved = new Area();
    private Path2D reservedPath;
    /** The outline of all the ground the grades reserve: the road's edge, where natural ground meets it. */
    private final List<Segment> edge = new ArrayList<>();
    /**
     * Each edge segment's bounds, side by side: least and greatest x, then y. Every face of a hex near a road scans the
     * whole edge, which runs on through the neighbours' hexes.
     */
    private final float[] edgeBounds;
    private final List<BoardRoadGrade> grades;
    /** Snapping and probing tolerance: well above the float spacing of the board's coordinates here. */
    private final float epsilon;
    /** The middle of the hex's own ground, which faces standing on its outline are probed towards. */
    private final float cx, cy;
    /** The cell's edges that are the board's, by edge bit: the board's cut below them reaches a road's surface exactly. */
    private final int boardEdges;
    private RoadIndex index;
    /** Size of a road lookup cell, in tile pixels. */
    private static final float ROAD_CELL = 4;

    /**
     * {@code top} is the hex's level top (empty where the terrain is meshed elsewhere) and {@code cell} the ground the
     * hex owns; the grades in priority order, the hex's own first. Each grade's region inside the cell is reserved once.
     */
    BoardRoadCut(Area top, Area cell, float level, List<BoardRoadGrade> grades, int boardEdges) {
        this.top = top;
        this.boardEdges = boardEdges;
        this.level = level;
        this.grades = grades;
        Rectangle2D bounds = cell.getBounds2D();
        float magnitude = (float) Math.max(Math.max(Math.abs(bounds.getMinX()), Math.abs(bounds.getMaxX())),
              Math.max(Math.abs(bounds.getMinY()), Math.abs(bounds.getMaxY())));
        epsilon = Math.max(1e-4f * BoardGeometry.hexScale(), 16 * Math.ulp(magnitude));
        cx = (float) bounds.getCenterX();
        cy = (float) bounds.getCenterY();
        Area claimed = new Area();
        for (BoardRoadGrade grade : grades) {
            Area region = grade.region();
            reserved.add(region);
            region.intersect(cell);
            region.subtract(claimed);
            if (region.isEmpty()) { continue; }
            claimed.add(region);
            pieces.add(new Piece(region, grade));
        }
        // A hex owning no reserved piece still meets the road's edge, where its slopes reach into the neighbours'.
        outline(reserved, edge, epsilon);
        edgeBounds = new float[edge.size() * 4];
        for (int i = 0; i < edge.size(); i++) {
            Segment s = edge.get(i);
            edgeBounds[4 * i] = Math.min(s.ax(), s.bx());
            edgeBounds[4 * i + 1] = Math.max(s.ax(), s.bx());
            edgeBounds[4 * i + 2] = s.low();
            edgeBounds[4 * i + 3] = s.high();
        }
        if (pieces.isEmpty()) { return; }
        outline(top, segments, epsilon);
        for (Piece piece : pieces) {
            // The road's edge has a vertex where it crosses the world's grid, as the ground cut along it does
            // (BoardRoadBank splits the ground there), so the two meet vertex for vertex.
            List<Segment> sides = new ArrayList<>();
            outline(piece.area(), sides, epsilon);
            List<float[]> creases = piece.grade().creases();
            for (Segment side : sides) {
                boolean climbing = climbing(piece.grade(), side);
                for (float[] station : stations(side, segments)) {
                    if (climbing) { tie(piece, station[0], station[1], creases, sides); }
                }
            }
            for (float[] line : creases) { crease(piece.area(), line); }
        }
    }

    /** Whether a side of a piece runs level, along the sweep's rows, while the grade climbs along it. */
    private boolean climbing(BoardRoadGrade grade, Segment side) {
        return Math.abs(side.by() - side.ay()) <= epsilon && Math.abs(grade.height(side.ax(), side.ay())
              - grade.height(side.bx(), side.by())) >= .001f * BoardGeometry.hexScale();
    }

    /**
     * The sweep's rows run level, so a grid vertex of a level side climbing across an eased ramp stands on the curved
     * grade with no partner on the rows beside it, where the mesh runs straight between the ramp's rows: the faces
     * between would fold. A run from it along the grade's fall into the piece, to the nearest of the ramp's rows or the
     * piece's sides, gives every row on the way a vertex there, on the grade.
     */
    private void tie(Piece piece, float x, float y, List<float[]> creases, List<Segment> sides) {
        float[] fall = piece.grade().fall(x, y);
        if (fall == null) { return; }
        float reach = BoardGeometry.TILE_WIDTH * BoardGeometry.hexScale(), probe = 4 * epsilon;
        float best = Float.POSITIVE_INFINITY, tx = 0, ty = 0;
        for (int sign = -1; sign <= 1; sign += 2) {
            float dx = sign * fall[0] * reach, dy = sign * fall[1] * reach;
            if (!piece.area().contains(x + dx / reach * probe, y + dy / reach * probe)) { continue; }
            float near = Float.POSITIVE_INFINITY;
            for (float[] line : creases) {
                float[] hit = intersection(x, y, x + dx, y + dy, line[0], line[1], line[2], line[3]);
                if (hit != null && hit[0] * reach > probe) { near = Math.min(near, hit[0]); }
            }
            for (Segment side : sides) {
                float[] hit = intersection(x, y, x + dx, y + dy, side.ax(), side.ay(), side.bx(), side.by());
                if (hit != null && hit[0] * reach > probe) { near = Math.min(near, hit[0]); }
            }
            if (near < best) {
                best = near;
                tx = x + dx * near;
                ty = y + dy * near;
            }
        }
        if (best < Float.POSITIVE_INFINITY) { segments.add(new Segment(x, y, tx, ty)); }
    }

    /**
     * A segment split where it crosses the world's grid (BoardRoadBank#GRID), into {@code into}: on the grid plane
     * exactly, where the bank puts its own vertex. Returns the points it was split at.
     */
    private List<float[]> stations(Segment s, List<Segment> into) {
        List<float[]> points = new ArrayList<>();
        float px = s.ax(), py = s.ay();
        for (float[] cut : crossings(s.ax(), s.ay(), s.bx(), s.by())) {
            float t = cut[0];
            float qx = cut[1] == 0 ? cut[2] : s.ax() + (s.bx() - s.ax()) * t;
            float qy = cut[1] == 1 ? cut[2] : s.ay() + (s.by() - s.ay()) * t;
            if (Math.hypot(qx - px, qy - py) > epsilon && Math.hypot(s.bx() - qx, s.by() - qy) > epsilon) {
                into.add(new Segment(px, py, qx, qy));
                points.add(new float[] { qx, qy });
                px = qx;
                py = qy;
            }
        }
        into.add(new Segment(px, py, s.bx(), s.by()));
        return points;
    }

    /**
     * The road's height at a point of its edge, the outline of all reserved ground: that of the first grade, in the order
     * every hex sorts them, whose own outline passes there, as the first claims the ground where grades overlap; so every
     * hex finds the same. NaN off the edge.
     */
    private float edgeHeight(float x, float y) {
        for (BoardRoadGrade grade : grades) {
            if (onOutline(grade, x, y)) { return grade.height(x, y); }
        }
        return Float.NaN;
    }

    private boolean onOutline(BoardRoadGrade grade, float x, float y) {
        float[] o = grade.outline();
        for (int i = 0; i < o.length; i += 4) {
            if (BoardRelief.distance(x, y, o[i], o[i + 1], o[i + 2], o[i + 3]) < 4 * epsilon) { return true; }
        }
        return false;
    }

    /** Whether a straight run from p to q lies along the road's edge. */
    private boolean alongEdge(Vector3 p, Vector3 q) {
        return onEdge(p.x, p.y) && onEdge(q.x, q.y) && onEdge((p.x + q.x) / 2, (p.y + q.y) / 2);
    }

    /** Whether a point lies on the road's edge. */
    private boolean onEdge(float x, float y) {
        float tolerance = 2 * epsilon, reach = 2 * tolerance;
        for (int i = 0; i < edge.size(); i++) {
            // Twice the tolerance beyond a segment's bounds, it lies farther than the tolerance, whatever the rounding.
            int b = 4 * i;
            if (x < edgeBounds[b] - reach || x > edgeBounds[b + 1] + reach || y < edgeBounds[b + 2] - reach
                  || y > edgeBounds[b + 3] + reach) { continue; }
            Segment s = edge.get(i);
            if (BoardRelief.distance(x, y, s.ax(), s.ay(), s.bx(), s.by()) < tolerance) { return true; }
        }
        return false;
    }

    /**
     * Where a straight run from a to b crosses the world's grid planes, sorted along it: each its parameter inside the
     * run, the plane's axis (0 for x) and the plane's coordinate.
     */
    private static List<float[]> crossings(float ax, float ay, float bx, float by) {
        float grid = BoardRoadBank.GRID * BoardGeometry.hexScale();
        List<float[]> cuts = new ArrayList<>();
        for (int axis = 0; axis < 2; axis++) {
            float a = axis == 0 ? ax : ay, b = axis == 0 ? bx : by;
            if (a == b) { continue; }
            for (long k = (long) Math.ceil(Math.min(a, b) / grid); k * grid <= Math.max(a, b); k++) {
                float t = (k * grid - a) / (b - a);
                if (t > 0 && t < 1) { cuts.add(new float[] { t, axis, k * grid }); }
            }
        }
        cuts.sort((p, q) -> Float.compare(p[0], q[0]));
        return cuts;
    }

    /** Whether any carriageway reserves ground in this hex. */
    boolean reserves() { return !pieces.isEmpty(); }

    /** Whether a reserved piece leaves the level of the top anywhere. */
    boolean graded() {
        return pieces.stream().anyMatch(piece -> piece.grade().graded()
              || BoardRoadGrade.ground(piece.grade().tile()) * BoardGeometry.level() != level);
    }

    /** Probe the merged polygon's straight sides directly. Keep the double coordinates of the original union. */
    private Path2D region() {
        if (reservedPath == null) { reservedPath = new Path2D.Double(reserved); }
        return reservedPath;
    }

    /** The grade reserving a point; null where none does. */
    private BoardRoadGrade grade(float x, float y) {
        for (BoardRoadGrade grade : grades) {
            if (grade.contains(x, y)) { return grade; }
        }
        return null;
    }

    private static void outline(Area area, List<Segment> into, float epsilon) {
        PathIterator path = area.getPathIterator(null, .02f * BoardGeometry.hexScale());
        float[] point = new float[6];
        float x = 0, y = 0, startX = 0, startY = 0;
        while (!path.isDone()) {
            int type = path.currentSegment(point);
            if (type == PathIterator.SEG_MOVETO) {
                startX = x = point[0];
                startY = y = point[1];
            } else {
                float nextX = type == PathIterator.SEG_CLOSE ? startX : point[0];
                float nextY = type == PathIterator.SEG_CLOSE ? startY : point[1];
                if (Math.hypot(nextX - x, nextY - y) > epsilon) { into.add(new Segment(x, y, nextX, nextY)); }
                x = nextX;
                y = nextY;
            }
            path.next();
        }
    }

    /** How near an outline's vertex, in tile pixels, a crease crossing the outline takes that vertex instead. */
    private static final float CREASE_SNAP = .05f;

    /** The parts of a crease line that lie inside its own piece. */
    private void crease(Area area, float[] line) {
        float ax = line[0], ay = line[1], bx = line[2], by = line[3];
        List<Segment> boundary = new ArrayList<>();
        outline(area, boundary, epsilon);
        // Each cut: its share of the crease, and its point taken on the boundary it crosses, which keeps it on that
        // boundary exactly (a long crease's own share puts it a little off an edge, and the sweep rows it from there).
        // A crossing a hair from the boundary's vertex is that vertex: beside it, it would add a row of slivers.
        List<float[]> cuts = new ArrayList<>(List.of(new float[] { 0, ax, ay }, new float[] { 1, bx, by }));
        float near = CREASE_SNAP * BoardGeometry.hexScale();
        for (Segment s : boundary) {
            float[] hit = intersection(ax, ay, bx, by, s.ax(), s.ay(), s.bx(), s.by());
            if (hit != null) {
                float length = (float) Math.hypot(s.bx() - s.ax(), s.by() - s.ay()), u = hit[1];
                cuts.add(u * length < near ? new float[] { hit[0], s.ax(), s.ay() }
                      : (1 - u) * length < near ? new float[] { hit[0], s.bx(), s.by() }
                      : new float[] { hit[0], s.ax() + (s.bx() - s.ax()) * u, s.ay() + (s.by() - s.ay()) * u });
            }
        }
        cuts.sort((p, q) -> Float.compare(p[0], q[0]));
        for (int i = 1; i < cuts.size(); i++) {
            float[] from = cuts.get(i - 1), to = cuts.get(i);
            float middle = (from[0] + to[0]) / 2;
            if (Math.hypot(to[1] - from[1], to[2] - from[2]) < epsilon
                  || !area.contains(ax + (bx - ax) * middle, ay + (by - ay) * middle)) { continue; }
            segments.add(new Segment(from[1], from[2], to[1], to[2]));
        }
    }

    /** Parameters along both segments where they cross, or null. Solved in double: board coordinates are large. */
    private static float[] intersection(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy) {
        double ex = (double) bx - ax, ey = (double) by - ay, fx = (double) dx - cx, fy = (double) dy - cy;
        double denominator = ex * fy - ey * fx;
        if (Math.abs(denominator) < 1e-12) { return null; }
        double t = (((double) cx - ax) * fy - ((double) cy - ay) * fx) / denominator;
        double u = (((double) cx - ax) * ey - ((double) cy - ay) * ex) / denominator;
        return t >= 0 && t <= 1 && u >= 0 && u <= 1 ? new float[] { (float) t, (float) u } : null;
    }

    /**
     * Meshes the top and its reserved pieces into {@code faces}, and a cut face along every boundary between two of them
     * at different heights.
     */
    void mesh(List<BoardSurface.Face> faces, WallBuilder wall) {
        if (pieces.isEmpty()) { return; }
        Map<Point, Vector3>[] vertices = vertexMaps(pieces.size() + 1);
        Classifier classifier = this::source;
        List<List<Point[]>> triangles = new ArrayList<>();
        for (int i = 0; i <= pieces.size(); i++) { triangles.add(new ArrayList<>()); }
        Sweep sweep = sweep(segments, epsilon, classifier, (a, b, c, source) -> triangles.get(source + 1).add(new Point[] { a, b, c }));
        Map<Float, List<Float>> ends = new HashMap<>();
        for (Segment s : sweep.segments()) {
            ends.computeIfAbsent(s.ay(), key -> new ArrayList<>()).add(s.ax());
            ends.computeIfAbsent(s.by(), key -> new ArrayList<>()).add(s.bx());
        }
        // A crossing where the grade bends along the side, for any source meeting there, holds the road's shape: it stays.
        Set<Point> keep = new HashSet<>(), tested = new HashSet<>();
        float[] endpoints = new float[2 * sweep.segments().size()];
        for (int source = 0; source < triangles.size(); source++) {
            if (triangles.get(source).isEmpty()) { continue; }
            // A crossing belongs to several triangles. Only the current source can share its test and endpoint
            // heights. A road, the track beside it and the ground may all meet here at different elevations.
            tested.clear();
            boolean graded = source > 0 && pieces.get(source - 1).grade().graded();
            if (graded) { Arrays.fill(endpoints, Float.NaN); }
            for (Point[] t : triangles.get(source)) {
                for (Point p : t) {
                    if (tested.add(p) && !keep.contains(p) && !end(p, ends)
                          && bends(p, source - 1, sweep.segments(), graded ? endpoints : null)) {
                        keep.add(p);
                    }
                }
            }
        }
        // A crossing whose rejoined faces would leave the grade, in any source, stays in every source.
        List<List<Point[]>> kept = new ArrayList<>();
        for (boolean again = true; again; ) {
            Set<Point> failed = new HashSet<>();
            kept.clear();
            for (int source = 0; source < triangles.size(); source++) {
                kept.add(withoutRowCrossings(triangles.get(source), ends, keep, source - 1, failed));
            }
            again = keep.addAll(failed);
        }
        for (int source = 0; source < triangles.size(); source++) {
            var map = vertices[source];
            for (Point[] t : kept.get(source)) {
                add(faces, vertex(map, t[0], source - 1), vertex(map, t[1], source - 1), vertex(map, t[2], source - 1));
            }
        }
        float probe = 4 * epsilon, tolerance = .001f * BoardGeometry.hexScale();
        for (Segment s : sweep.segments()) {
            float ax = s.ax(), ay = s.ay(), bx = s.bx(), by = s.by();
            float length = (float) Math.hypot(bx - ax, by - ay);
            float nx = -(by - ay) / length, ny = (bx - ax) / length, mx = (ax + bx) / 2, my = (ay + by) / 2;
            int left = source(mx + nx * probe, my + ny * probe), right = source(mx - nx * probe, my - ny * probe);
            if (left == right || left == OUTSIDE || right == OUTSIDE) { continue; }
            float la = height(left, ax, ay), lb = height(left, bx, by);
            float ra = height(right, ax, ay), rb = height(right, bx, by);
            if (Math.abs(la - ra) < tolerance && Math.abs(lb - rb) < tolerance) { continue; }
            boolean leftHigher = la + lb > ra + rb;
            wall.wall(new Vector3(ax, ay, Math.max(la, ra)), new Vector3(ax, ay, Math.min(la, ra)),
                  new Vector3(bx, by, Math.max(lb, rb)), new Vector3(bx, by, Math.min(lb, rb)),
                  leftHigher ? -nx : nx, leftHigher ? -ny : ny);
        }
    }

    /**
     * The sweep's triangles of one source without the points where a row crosses a side between the side's own ends: the
     * ground beside a road, cut along that side, has no vertex there. Such a point's triangles fan from one of its
     * neighbours along the side to the other; they are cut again ear by ear without it, in plan, where the road and the
     * top are height fields. A point the source surrounds keeps its triangles.
     */
    private List<Point[]> withoutRowCrossings(List<Point[]> triangles, Map<Float, List<Float>> ends, Set<Point> bends,
          int source, Set<Point> failed) {
        // Keep both the sweep's point order and the current face order. Replacing a fan only changes its neighbours.
        Map<Point, List<Point[]>> fans = new LinkedHashMap<>();
        for (Point[] t : triangles) {
            for (Point p : t) {
                if (!bends.contains(p) && !end(p, ends)) {
                    fans.computeIfAbsent(p, ignored -> new ArrayList<>()).add(t);
                }
            }
        }
        if (fans.isEmpty()) { return triangles; }
        Set<Point[]> result = new LinkedHashSet<>(triangles);
        for (var entry : fans.entrySet()) {
            Point v = entry.getKey();
            var fan = entry.getValue();
            Map<Point, Point> next = new HashMap<>();
            for (Point[] t : fan) {
                int i = t[0].equals(v) ? 0 : t[1].equals(v) ? 1 : 2;
                next.put(t[(i + 1) % 3], t[(i + 2) % 3]);
            }
            Point start = null;
            for (Point w : next.keySet()) {
                if (!next.containsValue(w)) { start = w; break; }
            }
            List<Point> ring = new ArrayList<>();
            for (Point w = start; w != null && ring.size() <= fan.size(); w = next.get(w)) { ring.add(w); }
            if (ring.size() != fan.size() + 1) {
                failed.add(v);
                continue;
            }
            List<Point[]> joined = new ArrayList<>();
            while (ring.size() > 2) {
                int size = ring.size(), ear = -1;
                for (int i = 0; i < size && ear < 0; i++) {
                    Point a = ring.get((i + size - 1) % size), b = ring.get(i), c = ring.get((i + 1) % size);
                    if (cross(a, b, c) <= 1e-9f * ((c.x() - a.x()) * (c.x() - a.x()) + (c.y() - a.y()) * (c.y() - a.y()))) { continue; }
                    boolean empty = true;
                    for (Point o : ring) {
                        empty &= o == a || o == b || o == c || cross(a, b, o) < 0 || cross(b, c, o) < 0 || cross(c, a, o) < 0;
                    }
                    if (empty) { ear = i; }
                }
                if (ear < 0) { break; }
                joined.add(new Point[] { ring.get((ear + size - 1) % size), ring.get(ear), ring.get((ear + 1) % size) });
                ring.remove(ear);
            }
            if (ring.size() != 2 || !flat(joined, source)) {
                failed.add(v);
                continue;
            }
            for (Point[] t : fan) {
                result.remove(t);
                for (Point p : t) {
                    var adjacent = fans.get(p);
                    if (adjacent != null && adjacent != fan) { adjacent.remove(t); }
                }
            }
            for (Point[] t : joined) {
                result.add(t);
                for (Point p : t) {
                    var adjacent = fans.get(p);
                    if (adjacent != null) { adjacent.add(t); }
                }
            }
        }
        return new ArrayList<>(result);
    }

    /** Whether faces lie on a source's surface: at their middles and the middles of their edges, within .001 of a hex. */
    private boolean flat(List<Point[]> faces, int source) {
        if (source == TOP || !pieces.get(source).grade().graded()) { return true; }
        float tolerance = .001f * BoardGeometry.hexScale();
        for (Point[] t : faces) {
            float ha = height(source, t[0].x(), t[0].y()), hb = height(source, t[1].x(), t[1].y());
            float hc = height(source, t[2].x(), t[2].y());
            for (float[] w : FLAT_PROBES) {
                float x = t[0].x() + w[0] * (t[1].x() - t[0].x()) + w[1] * (t[2].x() - t[0].x());
                float y = t[0].y() + w[0] * (t[1].y() - t[0].y()) + w[1] * (t[2].y() - t[0].y());
                if (Math.abs(height(source, x, y) - (ha + w[0] * (hb - ha) + w[1] * (hc - ha))) > tolerance) { return false; }
            }
        }
        return true;
    }

    /** Whether a point of the sweep is one of its segments' own ends (else a row's crossing of a side). */
    private boolean end(Point p, Map<Float, List<Float>> ends) {
        for (float x : ends.getOrDefault(p.y(), List.of())) {
            if (Math.abs(x - p.x()) <= 4 * epsilon) { return true; }
        }
        return false;
    }

    /**
     * Whether a source's surface bends along the side through a row's crossing: its height there departs from the straight
     * line between the side's own ends. Level sources need no endpoint heights, but even they retain a point
     * when no side through it was found.
     */
    private boolean bends(Point p, int source, List<Segment> sides, float[] endpoints) {
        for (int i = 0; i < sides.size(); i++) {
            Segment s = sides.get(i);
            if (s.ay() == s.by() || p.y() <= s.low() || p.y() >= s.high() || Math.abs(s.x(p.y()) - p.x()) > 4 * epsilon) {
                continue;
            }
            if (endpoints == null) { return false; }
            int start = 2 * i;
            if (Float.isNaN(endpoints[start])) {
                endpoints[start] = height(source, s.ax(), s.ay());
                endpoints[start + 1] = height(source, s.bx(), s.by());
            }
            float u = (p.y() - s.ay()) / (s.by() - s.ay());
            float straight = endpoints[start] + u * (endpoints[start + 1] - endpoints[start]);
            return Math.abs(height(source, p.x(), p.y()) - straight) > .001f * BoardGeometry.hexScale();
        }
        return true;
    }

    /** Twice the signed area of a triangle in plan: positive counter-clockwise, as the sweep emits. */
    private static float cross(Point a, Point b, Point c) {
        return (b.x() - a.x()) * (c.y() - a.y()) - (b.y() - a.y()) * (c.x() - a.x());
    }

    @SuppressWarnings("unchecked")
    private static Map<Point, Vector3>[] vertexMaps(int count) {
        Map<Point, Vector3>[] maps = new Map[count];
        for (int i = 0; i < count; i++) { maps[i] = new HashMap<>(); }
        return maps;
    }

    private Vector3 vertex(Map<Point, Vector3> vertices, Point p, int source) {
        return vertices.computeIfAbsent(p, k -> new Vector3(p.x(), p.y(), height(source, p.x(), p.y())));
    }

    private int source(float x, float y) {
        for (int i = 0; i < pieces.size(); i++) {
            if (pieces.get(i).area().contains(x, y)) { return i; }
        }
        return top.contains(x, y) ? TOP : OUTSIDE;
    }

    private float height(int source, float x, float y) {
        return source == TOP ? level : pieces.get(source).grade().height(x, y);
    }

    private static void add(List<BoardSurface.Face> faces, Vector3 a, Vector3 b, Vector3 c) {
        float area = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
        // A zero-area face has no plane: ray picking would report it hit at the ray's origin.
        if (Math.abs(area) <= 1e-5f * Math.max(a.dst2(b), Math.max(b.dst2(c), c.dst2(a)))) { return; }
        faces.add(area > 0 ? new BoardSurface.Face(a, b, c, BoardSurface.Finish.TOP)
              : new BoardSurface.Face(a, c, b, BoardSurface.Finish.TOP));
    }

    /** How far, in levels, poured ground may lie under a road's surface and still be taken as lying on it. */
    private static final float ON_SURFACE = .02f;
    /**
     * How far, in levels, natural ground may lie under a road's surface and still give way: the bank lays it onto the
     * road's grade, which the emitted road follows only to within this, and left there it would show through the road.
     */
    private static final float UNDER = .05f;

    /**
     * Removes every part of {@code faces} that stands on the reserved ground and keeps the rest, cut exactly along its
     * boundary. Each kept face's cut edge on that boundary gets a vertical face from the terrain to the road beside it,
     * where they do not meet. New vertices take their face's shading from {@code relief}. Loose rocks and dressing are
     * removed whole when their middle is reserved. A poured top gives way to the road wholly; a poured step only above
     * the emitted road surface, so a step under a bridge's deck keeps its shape and meets the road exactly where it
     * passes under it. {@code natural} ground is already eased into the roads around ({@code bank}): its top gives way
     * below the road's headroom down to a fill's depth under the road, so none lies hidden just under it, and its slopes
     * and cliffs above the road's surface, so their faces run on beneath its edge; a cliff over the headroom stands over
     * its verge. A bed is ground like any top. The {@code shore} of a water hex whose ground carries no road (ice, lava or
     * a deck over it) gives way only above the road's surface, as a slope does. Natural ground gives way to a road built in
     * concrete (BoardRoadGrade#poured) as poured ground does, and its cut faces beside that road go to {@code concrete}.
     */
    List<BoardSurface.Face> clip(List<BoardSurface.Face> faces, BoardRelief relief, WallBuilder wall,
          WallBuilder concrete, List<BoardSurface.Face> road, BoardRoadBank bank, boolean natural, boolean shore) {
        var region = region();
        Rectangle2D bounds = region.getBounds2D();
        List<BoardSurface.Face> result = new ArrayList<>();
        // Cut points are computed in each face's own frame; weld the copies two neighbouring faces make of one point.
        Map<List<Long>, Vector3> welded = new HashMap<>();
        // Each corner's road surface, once for all the faces sharing it.
        Map<Vector3, Float> beds = new IdentityHashMap<>();
        // Poured ground has no bank: off the reserved ground its corners continue the roads reserving ground in this hex.
        // The bank continues the road nearest a corner, which can be another one at another level beside the hex: its
        // surface would tilt the cut across a long cast face.
        List<BoardRoadGrade> reserving = natural ? List.of() : pieces.stream().map(Piece::grade).toList();
        boolean pouredHere = pieces.stream().anyMatch(piece -> piece.grade().poured());
        // Every corner on the road's edge meets the road before any face is cut, so all cut from the same heights.
        if (natural) {
            Set<Vector3> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (BoardSurface.Face face : faces) {
                if (seen.add(face.a())) { snap(face.a()); }
                if (seen.add(face.b())) { snap(face.b()); }
                if (seen.add(face.c())) { snap(face.c()); }
            }
        }
        // The classifier runs synchronously for one face at a time.
        List<Segment> chords = new ArrayList<>();
        float level = BoardGeometry.level();
        float headroom = BoardRoadGrade.CLEARANCE * level;
        float fill = BoardRoadGrade.FILL * level;
        float[] under = new float[3], over = new float[3];
        for (BoardSurface.Face face : faces) {
            Vector3 a = face.a(), b = face.b(), c = face.c();
            float minX = Math.min(a.x, Math.min(b.x, c.x)), maxX = Math.max(a.x, Math.max(b.x, c.x));
            float minY = Math.min(a.y, Math.min(b.y, c.y)), maxY = Math.max(a.y, Math.max(b.y, c.y));
            if (maxX < bounds.getMinX() || minX > bounds.getMaxX() || maxY < bounds.getMinY() || minY > bounds.getMaxY()) {
                result.add(face);
                continue;
            }
            // A face standing upright on the outline the reserved ground shares with the lattice is probed just inside
            // this hex, where the ground it bounds lies: on the outline itself, which side holds it is arbitrary.
            float nudge = upright(a, b, c) ? 4 * epsilon : 0;
            float mx = (a.x + b.x + c.x) / 3, my = (a.y + b.y + c.y) / 3, md = (float) Math.hypot(cx - mx, cy - my);
            float ox = md > 0 ? (cx - mx) / md * nudge : 0, oy = md > 0 ? (cy - my) / md * nudge : 0;
            // The face's heights against the road's: above its surface, and for a natural top below it too, up to its
            // headroom it is reserved.
            boolean surfaced = face.finish() == BoardSurface.Finish.TOP || face.finish() == BoardSurface.Finish.BED;
            boolean ground = surfaced || face.finish() == BoardSurface.Finish.WALL
                  || face.finish() == BoardSurface.Finish.RIM || face.finish() == BoardSurface.Finish.CAP;
            chords.clear();
            if (ground) {
                for (int i = 0; i < edge.size(); i++) {
                    int e = 4 * i;
                    if (edgeBounds[e + 1] < minX - epsilon || edgeBounds[e] > maxX + epsilon
                          || edgeBounds[e + 3] < minY - epsilon || edgeBounds[e + 2] > maxY + epsilon) { continue; }
                    Segment chord = chord(face, edge.get(i), nudge);
                    if (chord != null) { chords.add(chord); }
                }
            }
            boolean checkPlanes = ground && (!chords.isEmpty() || region.contains(mx + ox, my + oy));
            if (!checkPlanes && (!ground || !alongEdge(a, b) && !alongEdge(b, c) && !alongEdge(c, a))) {
                // Probe in the classifier's own frame. Rounding at a shared edge may differ from (a+b+c)/3.
                float x = a.x + (1 / 3f) * (b.x - a.x) + (1 / 3f) * (c.x - a.x) + ox;
                float y = a.y + (1 / 3f) * (b.y - a.y) + (1 / 3f) * (c.y - a.y) + oy;
                if (!region.contains(x, y)) {
                    result.add(face);
                    continue;
                }
            }
            boolean top = surfaced && !shore, pouredTop = !natural && top;
            // Natural slopes are cut just under the road's surface, which covers their cut edge; at the surface itself
            // the board's cut, which has no ground beyond it, and an upright face, which never lies along the road, as a
            // cast step's face standing on the edge under a road's mouth. Poured ground keeps a band beneath the road.
            boolean boardCut = !top && face.landEdge() >= 0 && (boardEdges & 1 << face.landEdge()) != 0;
            float band = boardCut || nudge > 0 ? 0 : natural ? UNDER : ON_SURFACE;
            for (int i = 0; i < 3; i++) {
                if (pouredTop) {
                    under[i] = Float.MAX_VALUE;
                    over[i] = -Float.MAX_VALUE;
                    continue;
                }
                Vector3 corner = i == 0 ? a : i == 1 ? b : c;
                float x = corner.x + ox, y = corner.y + oy;
                float bed = nudge > 0 ? bed(x, y, road, bank) : beds.computeIfAbsent(corner, v -> bed(v.x, v.y, road, bank));
                if (!reserving.isEmpty() && !region.contains(x, y)) { bed = surface(reserving, x, y, bed); }
                under[i] = corner.z - bed + band * level;
                over[i] = !natural ? -Float.MAX_VALUE
                      : corner.z - (bed + headroom);
            }
            float lift = -band * level;
            Reserved reserved = (s, t) -> {
                float x = a.x + s * (b.x - a.x) + t * (c.x - a.x) + ox;
                float y = a.y + s * (b.y - a.y) + t * (c.y - a.y) + oy;
                if (!region.contains(x, y)) { return false; }
                // Against the emitted road where it lies, which the cut follows exactly; else as its corners have it.
                float z = a.z + s * (b.z - a.z) + t * (c.z - a.z), surface = roadHeight(road, x, y, Float.NaN);
                boolean exactly = !pouredTop && !Float.isNaN(surface);
                boolean above = exactly ? z >= surface + lift : under[0] + s * (under[1] - under[0]) + t * (under[2] - under[0]) >= 0;
                BoardRoadGrade grade = natural ? grade(x, y) : null;
                if (grade != null && grade.poured()) { return top || above; }
                // A natural top gives way to the road below its headroom down to a fill's depth under it: it would only
                // lie hidden under the road. Further down it is ground the road passes over, as at a bridge's landing. A
                // slope or cliff keeps what passes under the road, so its face runs on beneath the road's edge. Over
                // the headroom it stands over the verge only: on the carriageway it would be a block in the road.
                boolean clear = (exactly && natural ? z > surface + headroom
                      : over[0] + s * (over[1] - over[0]) + t * (over[2] - over[0]) > 0)
                      && (grade == null || !grade.onCarriageway(x, y));
                boolean near = exactly ? z >= surface - fill
                      : under[0] + s * (under[1] - under[0]) + t * (under[2] - under[0]) + fill >= 0;
                return (natural && top && near || above) && !clear;
            };
            if (!ground) {
                if (!reserved.at(1 / 3f, 1 / 3f)) { result.add(face); }
                continue;
            }
            if (checkPlanes) {
                // A natural top is cut at the headroom and a fill's depth under the road (see reserved).
                boolean surfaceCut = !(natural && top && !pouredHere);
                List<BoardSurface.Face> planes = nudge > 0 || pouredTop ? List.of() : index(road).near(minX, minY, maxX, maxY);
                if (planes.isEmpty()) {
                    Segment first = surfaceCut ? zero(under[0], under[1], under[2]) : zero(over[0], over[1], over[2]);
                    Segment second = surfaceCut ? zero(over[0], over[1], over[2])
                          : zero(under[0] + fill, under[1] + fill, under[2] + fill);
                    if (first != null) { chords.add(first); }
                    if (second != null) { chords.add(second); }
                } else {
                    // Where the face meets the road's surface, headroom or a fill's depth over each of the road's faces.
                    float offset = surfaceCut ? lift : -fill;
                    for (BoardSurface.Face piece : planes) {
                        float u = a.z - plane(piece, a.x, a.y);
                        float v = b.z - plane(piece, b.x, b.y);
                        float w = c.z - plane(piece, c.x, c.y);
                        addCrossing(chords, face, piece, u, v, w, offset);
                        if (natural) { addCrossing(chords, face, piece, u, v, w, headroom); }
                    }
                }
            }
            // A face ending on the road's edge, as the world's grid can split it there, is not cut but still closes against it.
            if (chords.isEmpty() && !alongEdge(a, b) && !alongEdge(b, c) && !alongEdge(c, a)) {
                if (!reserved.at(1 / 3f, 1 / 3f)) { result.add(face); }
                continue;
            }
            clipFace(face, chords, region, reserved, relief, result, wall, natural ? concrete : wall, welded, road,
                  natural, !top);
        }
        return result;
    }

    /** The largest height, in levels, by which natural ground on the road's edge moves onto the road instead of being cut. */
    private static final float SNAP = .05f;

    /**
     * Natural ground on the road's edge that misses the road only by a hair meets it exactly, so no hairline cut face
     * shows as a dark seam along the road. The height depends only on where the point lies (#edgeHeight), so every hex
     * moves it alike; only vertices the relief and bank made are moved, before any face is cut: a point a cut creates
     * may be shared with a hex too far from the road to cut it, which would keep it where it was.
     */
    private void snap(Vector3 v) {
        if (!onEdge(v.x, v.y)) { return; }
        float h = edgeHeight(v.x, v.y);
        if (Math.abs(v.z - h) < SNAP * BoardGeometry.level()) { v.z = h; }
    }

    /** The height of a face's plane over a point, continued past its edges. */
    private static float plane(BoardSurface.Face face, float x, float y) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        float bx = b.x - a.x, by = b.y - a.y, cx = c.x - a.x, cy = c.y - a.y, det = bx * cy - by * cx;
        float s = ((x - a.x) * cy - (y - a.y) * cx) / det, t = (bx * (y - a.y) - by * (x - a.x)) / det;
        return a.z + s * (b.z - a.z) + t * (c.z - a.z);
    }

    /** The part of a chord of a face, in its (s, t) coordinates, that lies over another face's plan; null if none. */
    private static Segment within(Segment chord, BoardSurface.Face face, BoardSurface.Face other) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        float bx = b.x - a.x, by = b.y - a.y, cx = c.x - a.x, cy = c.y - a.y, det = bx * cy - by * cx;
        float[] s = new float[3], t = new float[3];
        Vector3[] corners = { other.a(), other.b(), other.c() };
        for (int i = 0; i < 3; i++) {
            s[i] = ((corners[i].x - a.x) * cy - (corners[i].y - a.y) * cx) / det;
            t[i] = (bx * (corners[i].y - a.y) - by * (corners[i].x - a.x)) / det;
        }
        float orient = Math.signum((s[1] - s[0]) * (t[2] - t[0]) - (t[1] - t[0]) * (s[2] - s[0]));
        if (orient == 0) { return null; }
        float ds = chord.bx() - chord.ax(), dt = chord.by() - chord.ay();
        float[] range = { 0, 1 };
        for (int i = 0; i < 3; i++) {
            int j = (i + 1) % 3;
            float es = s[j] - s[i], et = t[j] - t[i];
            if (!limit(range, orient * (es * (chord.ay() - t[i]) - et * (chord.ax() - s[i])), orient * (es * dt - et * ds))) {
                return null;
            }
        }
        if (range[1] - range[0] < 1e-6f) { return null; }
        return new Segment(chord.ax() + ds * range[0], chord.ay() + dt * range[0], chord.ax() + ds * range[1],
              chord.ay() + dt * range[1]);
    }

    /** Whether the point at (s, t) of a face is reserved. */
    private interface Reserved { boolean at(float s, float t); }

    private static void addCrossing(List<Segment> chords, BoardSurface.Face face, BoardSurface.Face piece,
          float a, float b, float c, float offset) {
        Segment line = zero(a - offset, b - offset, c - offset);
        if (line == null) { return; }
        Segment chord = within(line, face, piece);
        if (chord != null) { chords.add(chord); }
    }

    /** Intersect strictly crossing edges in AB, AC, BC order. A touch at a vertex does not cut the face. */
    private static Segment zero(float a, float b, float c) {
        boolean ab = a * b < 0, ac = a * c < 0;
        if (ab && ac) { return new Segment(a / (a - b), 0, 0, a / (a - c)); }
        boolean bc = b * c < 0;
        if (!bc || (!ab && !ac)) { return null; }
        float u = b / (b - c);
        return ab ? new Segment(a / (a - b), 0, 1 - u, u) : new Segment(0, a / (a - c), 1 - u, u);
    }

    /**
     * The road's surface at a point: the emitted road where it lies, else as the roads around continue it; without
     * their {@code bank} (a water hex keeps its own ground), the grade reserving the point, else NaN.
     */
    private float bed(float x, float y, List<BoardSurface.Face> road, BoardRoadBank bank) {
        float bed = roadHeight(road, x, y, Float.NaN);
        if (!Float.isNaN(bed)) { return bed; }
        if (bank != null) { return bank.bed(x, y); }
        BoardRoadGrade grade = grade(x, y);
        return grade == null ? Float.NaN : grade.height(x, y);
    }

    /** Of these grades' surfaces at a point, the one nearest the given height: the height itself where one continues it. */
    private static float surface(List<BoardRoadGrade> grades, float x, float y, float height) {
        float result = Float.NaN;
        for (BoardRoadGrade grade : grades) {
            float h = grade.height(x, y);
            if (Float.isNaN(result) || Math.abs(h - height) < Math.abs(result - height)) { result = h; }
        }
        return result;
    }

    private RoadIndex index(List<BoardSurface.Face> road) {
        if (index == null || road != index.faces) { index = new RoadIndex(road); }
        return index;
    }

    private float roadHeight(List<BoardSurface.Face> road, float x, float y, float fallback) {
        float height = index(road).height(x, y);
        return Float.isFinite(height) ? height : fallback;
    }

    /** One hex's road mesh. Store contiguous cell ranges so a height probe needs no map or temporary collection. */
    private static final class RoadIndex {
        private final List<BoardSurface.Face> faces, entries;
        private final float cell = ROAD_CELL * BoardGeometry.hexScale();
        private final int left, bottom, columns, rows;
        private final int[] start, faceId;
        private final BitSet seen = new BitSet();
        private final List<BoardSurface.Face> nearby = new ArrayList<>();

        RoadIndex(List<BoardSurface.Face> road) {
            faces = road;
            int[] bounds = new int[road.size() * 4];
            int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y0 = x0, y1 = x1;
            // Cover the border tolerance used by BoardSurface.sampleHeight.
            float pad = .002f * BoardGeometry.hexScale();
            for (int i = 0; i < road.size(); i++) {
                var face = road.get(i);
                Vector3 a = face.a(), b = face.b(), c = face.c();
                int k = 4 * i;
                bounds[k] = coordinate(Math.min(a.x, Math.min(b.x, c.x)) - pad);
                bounds[k + 1] = coordinate(Math.max(a.x, Math.max(b.x, c.x)) + pad);
                bounds[k + 2] = coordinate(Math.min(a.y, Math.min(b.y, c.y)) - pad);
                bounds[k + 3] = coordinate(Math.max(a.y, Math.max(b.y, c.y)) + pad);
                x0 = Math.min(x0, bounds[k]);
                x1 = Math.max(x1, bounds[k + 1]);
                y0 = Math.min(y0, bounds[k + 2]);
                y1 = Math.max(y1, bounds[k + 3]);
            }
            left = road.isEmpty() ? 0 : x0;
            bottom = road.isEmpty() ? 0 : y0;
            columns = road.isEmpty() ? 0 : x1 - x0 + 1;
            rows = road.isEmpty() ? 0 : y1 - y0 + 1;
            start = new int[columns * rows + 1];
            for (int i = 0; i < bounds.length; i += 4) {
                for (int x = bounds[i]; x <= bounds[i + 1]; x++) {
                    for (int y = bounds[i + 2]; y <= bounds[i + 3]; y++) { start[offset(x, y)]++; }
                }
            }
            for (int i = 1; i < start.length; i++) { start[i] += start[i - 1]; }
            faceId = new int[start[start.length - 1]];
            entries = Arrays.asList(new BoardSurface.Face[faceId.length]);
            // Fill backwards from the end offsets to preserve the original order in every cell.
            for (int i = bounds.length - 4; i >= 0; i -= 4) {
                int id = i / 4;
                for (int x = bounds[i]; x <= bounds[i + 1]; x++) {
                    for (int y = bounds[i + 2]; y <= bounds[i + 3]; y++) {
                        int slot = --start[offset(x, y)];
                        entries.set(slot, road.get(id));
                        faceId[slot] = id;
                    }
                }
            }
        }

        private int coordinate(float value) { return (int) Math.floor(value / cell); }
        private int offset(int x, int y) { return (x - left) * rows + y - bottom; }

        float height(float x, float y) {
            int i = coordinate(x), j = coordinate(y);
            if (i < left || j < bottom || i >= left + columns || j >= bottom + rows) { return Float.NaN; }
            int c = offset(i, j);
            return BoardSurface.sampleHeight(entries, start[c], start[c + 1], x, y);
        }

        /** Scratch result consumed before the next bounds query. Keep first visits in cell order at tied road mouths. */
        List<BoardSurface.Face> near(float minX, float minY, float maxX, float maxY) {
            int x0 = Math.max(left, coordinate(minX)), x1 = Math.min(left + columns - 1, coordinate(maxX));
            int y0 = Math.max(bottom, coordinate(minY)), y1 = Math.min(bottom + rows - 1, coordinate(maxY));
            seen.clear();
            nearby.clear();
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    int c = offset(x, y);
                    for (int i = start[c]; i < start[c + 1]; i++) {
                        if (!seen.get(faceId[i])) {
                            nearby.add(entries.get(i));
                            seen.set(faceId[i]);
                        }
                    }
                }
            }
            return nearby;
        }
    }

    /**
     * The trace of a boundary segment's vertical plane on a face, in the face's (s, t) coordinates; null if none. On an
     * upright face it is a vertical line, where the segment crosses the face's plan: one ending there, as where the
     * outline turns on the face's line, still marks it if it reaches within {@code reach} of it.
     */
    private static Segment chord(BoardSurface.Face face, Segment s, float reach) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        float dx = s.bx() - s.ax(), dy = s.by() - s.ay(), length2 = dx * dx + dy * dy;
        float slack = reach / (float) Math.sqrt(length2);
        float bx = b.x - a.x, by = b.y - a.y, cx = c.x - a.x, cy = c.y - a.y;
        // The plane: alpha s + beta t + gamma = 0; the position along the segment: lambda0 + ls s + lt t.
        float alpha = dx * by - dy * bx, beta = dx * cy - dy * cx, gamma = dx * (a.y - s.ay()) - dy * (a.x - s.ax());
        float lambda0 = ((a.x - s.ax()) * dx + (a.y - s.ay()) * dy) / length2;
        float ls = (bx * dx + by * dy) / length2, lt = (cx * dx + cy * dy) / length2;
        float scale = (float) Math.sqrt(length2) * Math.max((float) Math.hypot(bx, by), (float) Math.hypot(cx, cy));
        if (Math.abs(alpha) < 1e-6f * scale && Math.abs(beta) < 1e-6f * scale) { return null; }
        // Parameterize along the line by the better conditioned coordinate: p(u) = p0 + u * d.
        float p0s, p0t, ds, dt;
        if (Math.abs(beta) >= Math.abs(alpha)) { p0s = 0; p0t = -gamma / beta; ds = 1; dt = -alpha / beta; }
        else { p0s = -gamma / alpha; p0t = 0; ds = -beta / alpha; dt = 1; }
        float[] range = { Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY };
        // s >= 0, t >= 0, s + t <= 1, 0 <= lambda <= 1.
        if (!limit(range, p0s, ds) || !limit(range, p0t, dt) || !limit(range, 1 - p0s - p0t, -ds - dt)
              || !limit(range, lambda0 + ls * p0s + lt * p0t + slack, ls * ds + lt * dt)
              || !limit(range, 1 - lambda0 - ls * p0s - lt * p0t + slack, -ls * ds - lt * dt)) { return null; }
        if (range[1] - range[0] < 1e-6f) { return null; }
        return new Segment(p0s + ds * range[0], p0t + dt * range[0], p0s + ds * range[1], p0t + dt * range[1]);
    }

    /** Narrows {@code range} to where value + slope * u >= 0; false if it becomes empty. */
    private static boolean limit(float[] range, float value, float slope) {
        if (Math.abs(slope) < 1e-12f) { return value >= -1e-7f; }
        float root = -value / slope;
        if (slope > 0) { range[0] = Math.max(range[0], root); } else { range[1] = Math.min(range[1], root); }
        return range[1] > range[0];
    }

    private static final int KEPT = 0, RESERVED = 1;

    /** {@code under}: the face keeps what passes under the road (a slope or cliff, see #clip). */
    private void clipFace(BoardSurface.Face face, List<Segment> chords, Path2D region, Reserved reserved, BoardRelief relief,
          List<BoardSurface.Face> result, WallBuilder wall, WallBuilder concrete, Map<List<Long>, Vector3> welded,
          List<BoardSurface.Face> road, boolean natural, boolean under) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        List<Segment> segments = new ArrayList<>(chords);
        segments.add(new Segment(0, 0, 1, 0));
        segments.add(new Segment(1, 0, 0, 1));
        segments.add(new Segment(0, 1, 0, 0));
        // Two rounding steps of the face's coordinates, as a share of it: a chord that far off the face's edge is
        // that edge.
        float magnitude = Math.max(Math.max(Math.abs(a.x), Math.abs(a.y)),
              Math.max(Math.max(Math.abs(b.x), Math.abs(b.y)), Math.max(Math.abs(c.x), Math.abs(c.y))));
        float e = Math.max(1e-6f, 2 * Math.ulp(magnitude)
              / (float) Math.sqrt(Math.max(a.dst2(b), Math.max(b.dst2(c), c.dst2(a)))));
        Classifier classifier = (s, t) -> s < -e || t < -e || s + t > 1 + e ? OUTSIDE : reserved.at(s, t) ? RESERVED : KEPT;
        Map<Point, Vector3> vertices = new HashMap<>();
        java.util.function.Function<Point, Vector3> vertex = p -> vertices.computeIfAbsent(p, key -> {
            float s = p.x(), t = p.y();
            if (s == 0 && t == 0) { return a; }
            if (s == 1 && t == 0) { return b; }
            if (s == 0 && t == 1) { return c; }
            Vector3 v = new Vector3(a).mulAdd(new Vector3(b).sub(a), s).mulAdd(new Vector3(c).sub(a), t);
            float grid = 4 * epsilon;
            // A cut a hair from the face's corner is that corner: beside it, it would leave a needle face.
            for (Vector3 corner : new Vector3[] { a, b, c }) {
                if (corner.dst2(v) <= grid * grid) { return corner; }
            }
            long x = Math.round(v.x / grid), y = Math.round(v.y / grid), z = Math.round(v.z / grid);
            var weld = List.of(x, y, z);
            Vector3 same = welded.get(weld);
            // Two copies of one point can fall either side of a cell's edge: the cells beside it on its nearer sides.
            long dx = v.x / grid > x ? 1 : -1, dy = v.y / grid > y ? 1 : -1, dz = v.z / grid > z ? 1 : -1;
            for (int k = 1; same == null && k < 8; k++) {
                Vector3 near = welded.get(List.of(x + (k & 1) * dx, y + (k >> 1 & 1) * dy, z + (k >> 2) * dz));
                if (near != null && near.dst2(v) <= epsilon * epsilon) { same = near; }
            }
            if (same != null) {
                // Every later copy then finds the same point in its own cell.
                welded.putIfAbsent(weld, same);
                // A point first cut in an unshaded face (a water bed) takes its shading from the first shaded one.
                if (relief.shade(same) == null) { relief.interpolateShade(a, b, c, 1 - s - t, s, t, same); }
                return same;
            }
            relief.interpolateShade(a, b, c, 1 - s - t, s, t, v);
            welded.put(weld, v);
            return v;
        });
        // Twice the face's area in plan; an upright face has none (see #clip).
        float plan = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
        boolean upright = upright(a, b, c);
        Sweep sweep = sweep(segments, e, classifier, (p, q, r, source) -> {
            if (source != KEPT) { return; }
            // The sweep emits counter-clockwise in (s, t); keep the face's own winding in space.
            Vector3 va = vertex.apply(p), vb = vertex.apply(q), vc = vertex.apply(r);
            float longest = Math.max(va.dst2(vb), Math.max(vb.dst2(vc), vc.dst2(va)));
            // A zero-area face has no plane: ray picking would report it hit at the ray's origin.
            if (new Vector3(vb).sub(va).crs(new Vector3(vc).sub(va)).len2() > 1e-10f * longest * longest) {
                result.add(new BoardSurface.Face(va, vb, vc, face.finish(), face.landEdge(), face.scatter()));
            }
        });
        // Cut faces along every trace of the reserved ground's boundary on this face: between kept and reserved parts,
        // and where the ground kept on both sides passes under the road's edge, a fill face up to it. An upright face has
        // no side in plan: a cut face from it would only lie in its own plane.
        for (Segment s : wall == null || upright ? List.<Segment>of() : sweep.segments()) {
            float ms = (s.ax() + s.bx()) / 2, mt = (s.ay() + s.by()) / 2;
            float ns = -(s.by() - s.ay()), nt = s.bx() - s.ax(), norm = (float) Math.hypot(ns, nt);
            if (norm < 1e-9f) { continue; }
            // Either side takes the part the sweep classified beside it, however thin, and the reserved ground where that
            // part's middle lies; past the face, a point as far off in plan as the outline is resolved.
            Part leftPart = beside(sweep, s, true), rightPart = beside(sweep, s, false);
            int left = leftPart == null ? OUTSIDE : leftPart.source(), right = rightPart == null ? OUTSIDE : rightPart.source();
            if (left == RESERVED && right == RESERVED || left == OUTSIDE && right == OUTSIDE) { continue; }
            float offset = 1e-4f;
            float sx = (s.bx() - s.ax()) * (b.x - a.x) + (s.by() - s.ay()) * (c.x - a.x);
            float sy = (s.bx() - s.ax()) * (b.y - a.y) + (s.by() - s.ay()) * (c.y - a.y), length = (float) Math.hypot(sx, sy);
            if (!upright && length > 1e-9f) {
                // Only the share along the normal of a plan offset across the segment moves off its line.
                float px = -sy / length * 4 * epsilon, py = sx / length * 4 * epsilon;
                float ds = ((c.y - a.y) * px - (c.x - a.x) * py) / plan, dt = ((b.x - a.x) * py - (b.y - a.y) * px) / plan;
                offset = Math.max(offset, Math.abs(ds * ns + dt * nt) / norm);
            }
            float ls = leftPart == null ? ms + ns / norm * offset : leftPart.x();
            float lt = leftPart == null ? mt + nt / norm * offset : leftPart.y();
            float rs = rightPart == null ? ms - ns / norm * offset : rightPart.x();
            float rt = rightPart == null ? mt - nt / norm * offset : rightPart.y();
            boolean leftReserved = region.contains(a.x + ls * (b.x - a.x) + lt * (c.x - a.x), a.y + ls * (b.y - a.y) + lt * (c.y - a.y));
            boolean rightReserved = region.contains(a.x + rs * (b.x - a.x) + rt * (c.x - a.x), a.y + rs * (b.y - a.y) + rt * (c.y - a.y));
            if (leftReserved == rightReserved) {
                // On the reserved ground, natural ground kept over the road's headroom meets the part that gave way
                // below it: a cut face from its edge down to the road closes it, so the overhang stands on the verge. A
                // slope's part passing under the road gave way just under its surface: its edge closes up to the road
                // as a fill does, so none opens a slit beside the road's edge.
                if (natural && leftReserved && left != OUTSIDE && right != OUTSIDE && (left == KEPT) != (right == KEPT)) {
                    Vector3 p = vertex.apply(new Point(s.ax(), s.ay())), q = vertex.apply(new Point(s.bx(), s.by()));
                    float rp = roadHeight(road, p.x, p.y, Float.NaN), rq = roadHeight(road, q.x, q.y, Float.NaN);
                    float above = BoardRoadGrade.CLEARANCE * BoardGeometry.level() / 2;
                    boolean overhang = p.z - rp > above && q.z - rq > above;
                    if (overhang || under) {
                        float gs = left == KEPT ? rs : ls, gt = left == KEPT ? rt : lt;
                        curtain(p, q, new Vector3(a).mulAdd(new Vector3(b).sub(a), gs).mulAdd(new Vector3(c).sub(a), gt),
                              region, wall, concrete, road, !overhang, natural);
                    }
                }
                continue;
            }
            // A kept face's own edge on the reserved ground's boundary closes against the road too: the reserved side is
            // another face's, which, removed, leaves it to this one.
            if ((left == OUTSIDE || right == OUTSIDE) && (left == OUTSIDE ? right : left) != KEPT
                  || left == OUTSIDE && !leftReserved || right == OUTSIDE && !rightReserved) {
                continue;
            }
            curtain(vertex.apply(new Point(s.ax(), s.ay())), vertex.apply(new Point(s.bx(), s.by())), null, region, wall,
                  concrete, road, left == right, natural);
        }
    }

    /**
     * Whether a face stands upright: next to no area in plan against its extent in plan. Not in space: a steep face
     * stands tall over a narrow plan, but has a side there, and its chords cut faces under them.
     */
    private boolean upright(Vector3 a, Vector3 b, Vector3 c) {
        float plan = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
        float extent = Math.max(Math.max(planDst2(a, b), planDst2(b, c)), Math.max(planDst2(c, a), epsilon * epsilon));
        return Math.abs(plan) <= 1e-4f * extent;
    }

    /** The squared distance between two points in plan. */
    private static float planDst2(Vector3 p, Vector3 q) {
        return (p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y);
    }

    /**
     * The vertical face between a cut terrain edge and the road beside it, on the road's side ({@code toward}, or the
     * reserved side of the boundary), split where the two cross; with
     * {@code fill}, only where the ground lies under the road; below it, at most {@link BoardRoadGrade#FILL} deep where
     * the ground and the road beside it are both natural.
     * Beside a road built in concrete it is {@code concrete}'s; beside a bridge's ramp only where it lies under the road.
     */
    private void curtain(Vector3 p, Vector3 q, Vector3 toward, Path2D region, WallBuilder wall, WallBuilder concrete,
          List<BoardSurface.Face> road, boolean fill, boolean natural) {
        float dx = q.x - p.x, dy = q.y - p.y, length = (float) Math.hypot(dx, dy);
        if (length < epsilon) { return; }
        // The road's side of this stretch: towards the given point, else the reserved side of the boundary.
        float nx = -dy / length, ny = dx / length, mx = (p.x + q.x) / 2, my = (p.y + q.y) / 2, probe = 4 * epsilon;
        if (toward != null ? (toward.x - mx) * nx + (toward.y - my) * ny < 0 : !region.contains(mx + nx * probe, my + ny * probe)) {
            nx = -nx;
            ny = -ny;
        }
        // The grade beside the middle of the stretch; its surface continues to both ends, even round a corner.
        BoardRoadGrade grade = grade(mx + nx * probe, my + ny * probe);
        if (grade == null) { return; }
        // Beside a road built in concrete the cut is cast as well. Beside a bridge's ramp, which has no natural bank,
        // only the fill under the road is: a cut above it stays the bank's own, as the rest of the cut is.
        boolean cast = grade.poured() || grade.bridgeRamp();
        // A road built in concrete has concrete cut faces; ground cut by a roadless apron's ramp shows its own face.
        if (grade.poured() && BoardRoad.carriageway(grade.tile())) { wall = concrete; }
        WallBuilder fillWall = grade.bridgeRamp() ? concrete : wall;
        // Natural ground beside a natural road closes up to it only from a fill's depth: further down the road passes
        // over it, as it does at a bridge's landing, and the ground keeps its shape.
        boolean shallow = fill || natural && !cast;
        // The road's edge bends only at its stations and the emitted road's own vertices: the face meets it at each.
        List<Float> stations = new ArrayList<>(List.of(0f, 1f));
        for (float[] cut : crossings(p.x, p.y, q.x, q.y)) { stations.add(cut[0]); }
        List<Vector3> corners = new ArrayList<>();
        for (Segment s : edge) {
            corners.add(new Vector3(s.ax(), s.ay(), 0));
            // Where the road's edge leaves the stretch, beside it: the face stands only along the reserved ground.
            float[] hit = intersection(p.x + nx * probe, p.y + ny * probe, q.x + nx * probe, q.y + ny * probe, s.ax(), s.ay(),
                  s.bx(), s.by());
            if (hit != null && hit[0] * length > epsilon && (1 - hit[0]) * length > epsilon) { stations.add(hit[0]); }
        }
        for (BoardSurface.Face face : index(road).near(Math.min(p.x, q.x), Math.min(p.y, q.y), Math.max(p.x, q.x), Math.max(p.y, q.y))) {
            corners.add(face.a());
            corners.add(face.b());
            corners.add(face.c());
        }
        for (Vector3 v : corners) {
            float t = ((v.x - p.x) * dx + (v.y - p.y) * dy) / (length * length);
            if (t * length > epsilon && (1 - t) * length > epsilon
                  && Math.abs((v.x - p.x) * dy - (v.y - p.y) * dx) < probe * length) { stations.add(t); }
        }
        stations.sort(null);
        for (int i = 1; i < stations.size(); i++) {
            if (stations.get(i) - stations.get(i - 1) < 1e-6f) { continue; }
            Vector3 a = i == 1 ? p : new Vector3(p).lerp(q, stations.get(i - 1));
            Vector3 b = i == stations.size() - 1 ? q : new Vector3(p).lerp(q, stations.get(i));
            float x = (a.x + b.x) / 2, y = (a.y + b.y) / 2;
            // Independently rounded road mouths can leave a sub-tolerance slit in their union. Both sides are road:
            // it is not an exposed cut, and closing it would grow a full-height soil fin across the carriageway.
            if (!region.contains(x + nx * probe, y + ny * probe)
                  || toward == null && region.contains(x - nx * probe, y - ny * probe)) { continue; }
            // The emitted road's own surface, so the face's top runs along the road's edge between its vertices.
            float ra = roadHeight(road, a.x, a.y, edge(grade, a.x, a.y)), rb = roadHeight(road, b.x, b.y, edge(grade, b.x, b.y));
            float da = a.z - ra, db = b.z - rb;
            if (da * db < 0) {
                float u = da / (da - db);
                Vector3 m = new Vector3(a).lerp(b, u);
                float rm = ra + (rb - ra) * u;
                curtain(a, ra, m, rm, nx, ny, wall, fillWall, fill, shallow);
                curtain(m, rm, b, rb, nx, ny, wall, fillWall, fill, shallow);
            } else { curtain(a, ra, b, rb, nx, ny, wall, fillWall, fill, shallow); }
        }
    }

    /** The road's edge height at a point (#edgeHeight), or the grade's own surface where the point is off the edge. */
    private float edge(BoardRoadGrade grade, float x, float y) {
        float h = edgeHeight(x, y);
        return Float.isNaN(h) ? grade.height(x, y) : h;
    }

    /** A cut goes to {@code wall}, ground under the road to {@code fillWall}. */
    private void curtain(Vector3 p, float rp, Vector3 q, float rq, float nx, float ny, WallBuilder wall,
          WallBuilder fillWall, boolean fill, boolean shallow) {
        float tolerance = .001f * BoardGeometry.hexScale();
        if (Math.abs(p.z - rp) < tolerance && Math.abs(q.z - rq) < tolerance) { return; }
        boolean cut = p.z + q.z > rp + rq;
        float depth = Math.max(rp - p.z, rq - q.z);
        // A hair past a fill's depth too: ground a whole level under the road is common, and float noise would toggle it.
        if (fill && cut || shallow && !cut && depth > (BoardRoadGrade.FILL + .1f) * BoardGeometry.level()) { return; }
        if (!cut) { wall = fillWall; }
        // A cut faces the road; terrain below a raised road faces away from it.
        wall.wall(new Vector3(p.x, p.y, Math.max(p.z, rp)), new Vector3(p.x, p.y, Math.min(p.z, rp)),
              new Vector3(q.x, q.y, Math.max(q.z, rq)), new Vector3(q.x, q.y, Math.min(q.z, rq)),
              cut ? nx : -nx, cut ? ny : -ny);
    }

    /**
     * The least step, in metres, a containment wall covers, and the shortest stretch it runs along: every step the
     * bank retains at the road's edge (BoardRoadBank) is covered, so no bare seam shows.
     */
    private static final float WALL_CUT = .05f, WALL_RUN = 1;
    /** Width, in metres, of a containment wall's precast panel. */
    static final float PANEL = 2.5f;

    /**
     * Precast containment walls where this hex's natural {@code ground} still stands over a road's edge along the walled
     * runs of the slopes beside it (BoardRelief#walled), and a panel on past either end, over the slope's fall to the road
     * there: straight panels just inside the edge, each from below the road to a capped top in half-metre steps, a metre
     * at least and just over the cut it retains, never more than BoardRoadBank#WALL. A road built in concrete
     * (BoardRoadGrade#poured) has its own cut faces instead.
     */
    void containmentWalls(List<BoardSurface.Face> ground, List<BoardSurface.Face> road, BoardRelief relief,
          List<BoardSurface.Face> into) {
        float m = BoardRelief.metres(1), probe = .1f * BoardGeometry.hexScale();
        var region = region();
        PathIterator path = region.getPathIterator(null, .02f * BoardGeometry.hexScale());
        float[] point = new float[6];
        List<float[]> loop = new ArrayList<>();
        while (!path.isDone()) {
            int type = path.currentSegment(point);
            if (type == PathIterator.SEG_MOVETO) { loop.clear(); }
            if (type != PathIterator.SEG_CLOSE) { loop.add(new float[] { point[0], point[1] }); }
            if (type == PathIterator.SEG_CLOSE && loop.size() > 2) {
                loop.add(loop.getFirst());
                // Samples round the outline, each segment from its start: position, normal into the road, the road's
                // height (NaN off a road's edge) and the cut a wall retains over it (NaN where none does).
                List<float[]> samples = new ArrayList<>();
                for (int i = 1; i < loop.size(); i++) {
                    float[] a = loop.get(i - 1), b = loop.get(i);
                    float dx = b[0] - a[0], dy = b[1] - a[1], length = (float) Math.hypot(dx, dy);
                    if (length < epsilon) { continue; }
                    float nx = -dy / length, ny = dx / length;
                    if (!region.contains((a[0] + b[0]) / 2 + nx * probe, (a[1] + b[1]) / 2 + ny * probe)) {
                        nx = -nx;
                        ny = -ny;
                    }
                    // A rounding-width slit between road mouths is internal to the reservation. Skip its detour
                    // so the wall stays one run, with the same panel joints through the mouth as everywhere else.
                    float mx = (a[0] + b[0]) / 2, my = (a[1] + b[1]) / 2, seam = 4 * epsilon;
                    if (region.contains(mx + nx * seam, my + ny * seam)
                          && region.contains(mx - nx * seam, my - ny * seam)) { continue; }
                    int count = Math.max(1, (int) Math.ceil(length / m));
                    for (int k = 0; k < count; k++) {
                        float x = a[0] + dx * k / count, y = a[1] + dy * k / count;
                        BoardRoadGrade grade = grade(x + nx * probe, y + ny * probe);
                        // Only a road's edge, not where it runs on into another's, and not a loose track's.
                        float bed = grade == null || grade.poured() || grade.track()
                              || grade(x - nx * probe, y - ny * probe) != null
                              ? Float.NaN : roadHeight(road, x + nx * probe, y + ny * probe,
                                    grade.height(x + nx * probe, y + ny * probe));
                        float cut = Float.isNaN(bed) || relief.walled(x, y) < .5f ? Float.NaN
                              : Math.min(BoardSurface.sampleHeight(ground, x - nx * probe, y - ny * probe, Float.NaN) - bed,
                                    BoardRoadBank.WALL * BoardGeometry.level());
                        samples.add(new float[] { x, y, nx, ny, bed, cut >= WALL_CUT * m ? cut : Float.NaN });
                    }
                }
                walls(samples, into);
            }
            path.next();
        }
    }

    /**
     * Containment walls along a closed outline's samples {x, y, nx, ny, road, cut}: over each run of retained samples,
     * and a panel on past either end along the same road's edge while it keeps its heading.
     */
    private static void walls(List<float[]> samples, List<BoardSurface.Face> into) {
        int n = samples.size();
        float reach = PANEL * BoardRelief.metres(1);
        boolean[] retained = new boolean[n], wall = new boolean[n];
        for (int i = 0; i < n; i++) { retained[i] = wall[i] = !Float.isNaN(samples.get(i)[5]); }
        for (int i = 0; i < n; i++) {
            for (int step = -1; retained[i] && step <= 1; step += 2) {
                float[] end = samples.get(i), last = end;
                float length = 0;
                for (int j = Math.floorMod(i + step, n); !retained[j] && length < reach; j = Math.floorMod(j + step, n)) {
                    float[] next = samples.get(j);
                    if (Float.isNaN(next[4]) || next[2] * end[2] + next[3] * end[3] < .7f) { break; }
                    length += (float) Math.hypot(next[0] - last[0], next[1] - last[1]);
                    wall[j] = true;
                    last = next;
                }
            }
        }
        // Round the loop from a sample without a wall, so no run is split at the loop's start.
        int start = 0;
        while (start < n && wall[start]) { start++; }
        List<float[]> run = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            int i = (start + k) % n;
            float[] sample = samples.get(i);
            if (wall[i]) {
                run.add(retained[i] ? sample : new float[] { sample[0], sample[1], sample[2], sample[3], sample[4], 0 });
            } else {
                panels(run, into);
                run.clear();
            }
        }
        panels(run, into);
    }

    /** Panels along a run of outline samples {x, y, nx, ny, road, cut}; see {@link #containmentWalls}. */
    private static void panels(List<float[]> run, List<BoardSurface.Face> into) {
        float m = BoardRelief.metres(1), width = PANEL * m, joint = .05f * m, thick = .2f * m, step = .5f * m;
        float cap = .25f * m, lip = .08f * m, footing = .3f * m, gap = .05f * m;
        float[] along = new float[run.size()];
        for (int i = 1; i < run.size(); i++) {
            along[i] = along[i - 1] + (float) Math.hypot(run.get(i)[0] - run.get(i - 1)[0], run.get(i)[1] - run.get(i - 1)[1]);
        }
        float length = run.isEmpty() ? 0 : along[along.length - 1];
        if (length < WALL_RUN * m) { return; }
        int count = Math.max(1, Math.round(length / width));
        for (int k = 0; k < count; k++) {
            float from = k * length / count + (k == 0 ? 0 : joint / 2);
            float to = (k + 1) * length / count - (k + 1 == count ? 0 : joint / 2);
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY, top = Float.NEGATIVE_INFINITY;
            float nx = 0, ny = 0;
            for (int i = 0; i < run.size(); i++) {
                if (along[i] < from - width / 4 || along[i] > to + width / 4) { continue; }
                float[] sample = run.get(i);
                low = Math.min(low, sample[4]);
                high = Math.max(high, sample[4]);
                top = Math.max(top, sample[4] + sample[5]);
                nx += sample[2];
                ny += sample[3];
            }
            float[] a = at(run, along, from), b = at(run, along, to);
            float ex = b[0] - a[0], ey = b[1] - a[1], span = (float) Math.hypot(ex, ey);
            if (!Float.isFinite(low) || span < .01f * m) { continue; }
            // A metre at least over the road, and just over the cut, in half-metre steps; the cap tops it.
            top = high + Math.max(m, (float) Math.ceil((top - high + cap) / step) * step) - cap;
            // The panel's face is square to its own run, towards the road.
            float fx = -ey / span, fy = ex / span;
            if (fx * nx + fy * ny < 0) {
                fx = -fx;
                fy = -fy;
            }
            // Its back stands clear of the edge wherever the edge bows towards the road between its ends, so the slope
            // cut at the edge never shows through it.
            float bow = 0;
            for (int i = 0; i < run.size(); i++) {
                float[] sample = run.get(i);
                if (along[i] >= from && along[i] <= to) { bow = Math.max(bow, (sample[0] - a[0]) * fx + (sample[1] - a[1]) * fy); }
            }
            bow += gap;
            Vector3 backA = new Vector3(a[0] + fx * bow, a[1] + fy * bow, 0), backB = new Vector3(b[0] + fx * bow, b[1] + fy * bow, 0);
            Vector3 frontA = new Vector3(backA).add(fx * thick, fy * thick, 0);
            Vector3 frontB = new Vector3(backB).add(fx * thick, fy * thick, 0);
            box(into, frontA, frontB, backA, backB, low - footing, top, fx, fy);
            // The cap overhangs the panel's face a little.
            box(into, new Vector3(frontA).add(fx * lip, fy * lip, 0), new Vector3(frontB).add(fx * lip, fy * lip, 0),
                  backA, backB, top, top + cap, fx, fy);
        }
    }

    /** The position at a distance along a run of outline samples with the given cumulative lengths. */
    private static float[] at(List<float[]> run, float[] along, float distance) {
        for (int i = 1; i < run.size(); i++) {
            if (distance <= along[i] || i == run.size() - 1) {
                float u = Math.clamp((distance - along[i - 1]) / Math.max(1e-6f, along[i] - along[i - 1]), 0, 1);
                float[] p = run.get(i - 1), q = run.get(i);
                return new float[] { p[0] + (q[0] - p[0]) * u, p[1] + (q[1] - p[1]) * u };
            }
        }
        return new float[] { run.getFirst()[0], run.getFirst()[1] };
    }

    /** A closed box between a front and a back side, from low to high, its front facing (fx, fy). */
    private static void box(List<BoardSurface.Face> into, Vector3 frontA, Vector3 frontB, Vector3 backA, Vector3 backB,
          float low, float high, float fx, float fy) {
        // Seen from the front, a runs to b left to right, so every face winds outwards.
        if ((frontB.y - frontA.y) * fx - (frontB.x - frontA.x) * fy < 0) {
            Vector3 swap = frontA;
            frontA = frontB;
            frontB = swap;
            swap = backA;
            backA = backB;
            backB = swap;
        }
        Vector3 la = lift(frontA, low), lb = lift(frontB, low), ha = lift(frontA, high), hb = lift(frontB, high);
        Vector3 qa = lift(backA, low), qb = lift(backB, low), ra = lift(backA, high), rb = lift(backB, high);
        quad(into, la, lb, hb, ha);
        quad(into, ha, hb, rb, ra);
        quad(into, qa, la, ha, ra);
        quad(into, lb, qb, rb, hb);
        quad(into, qb, qa, ra, rb);
        quad(into, qa, qb, lb, la);
    }

    private static Vector3 lift(Vector3 p, float z) { return new Vector3(p.x, p.y, z); }

    private static void quad(List<BoardSurface.Face> into, Vector3 a, Vector3 b, Vector3 c, Vector3 d) {
        into.add(new BoardSurface.Face(a, b, c, BoardSurface.Finish.WALL));
        into.add(new BoardSurface.Face(a, c, d, BoardSurface.Finish.WALL));
    }

    /**
     * A conforming trapezoidal decomposition of the plane cut by {@code segments}: every trapezoid between two
     * crossing segments is classified at its middle and, unless outside, emitted as triangles with every vertex on its
     * horizontal sides kept, so no T junctions arise.
     */
    private static Sweep sweep(List<Segment> segments, float epsilon, Classifier classifier, Triangles out) {
        List<Segment> split = rows(split(segments, epsilon), epsilon);
        TreeMap<Float, List<Float>> levels = new TreeMap<>();
        for (Segment s : split) {
            levels.computeIfAbsent(s.ay(), key -> new ArrayList<>()).add(s.ax());
            levels.computeIfAbsent(s.by(), key -> new ArrayList<>()).add(s.bx());
        }
        for (var xs : levels.values()) { xs.sort(null); }
        List<Float> rows = new ArrayList<>(levels.keySet());
        List<Part> parts = new ArrayList<>();
        for (int row = 1; row < rows.size(); row++) {
            float bottom = rows.get(row - 1), top = rows.get(row), middle = (bottom + top) / 2;
            if (top - bottom < epsilon * .01f) { continue; }
            List<Segment> crossing = new ArrayList<>();
            for (Segment s : split) {
                if (s.low() <= bottom && s.high() >= top && s.ay() != s.by()) { crossing.add(s); }
            }
            crossing.sort((p, q) -> Float.compare(p.x(middle), q.x(middle)));
            for (int i = 1; i < crossing.size(); i++) {
                Segment left = crossing.get(i - 1), right = crossing.get(i);
                int source = classifier.source((left.x(middle) + right.x(middle)) / 2, middle);
                parts.add(new Part(bottom, top, left, right, source));
                if (source == OUTSIDE) { continue; }
                List<Point> low = chain(left.x(bottom), right.x(bottom), bottom, levels, epsilon);
                List<Point> high = chain(left.x(top), right.x(top), top, levels, epsilon);
                // Zip the two chains from left to right, always advancing the chain whose next vertex lies further left.
                int j = 0, k = 0;
                while (j + 1 < low.size() || k + 1 < high.size()) {
                    if (k + 1 >= high.size() || j + 1 < low.size() && low.get(j + 1).x() <= high.get(k + 1).x()) {
                        out.triangle(low.get(j), low.get(j + 1), high.get(k), source);
                        j++;
                    } else {
                        out.triangle(low.get(j), high.get(k + 1), high.get(k), source);
                        k++;
                    }
                }
            }
        }
        return new Sweep(split, parts);
    }

    /**
     * The part of a sweep beside the middle of one of its segments, on its left as it runs or on its right; null where
     * nothing was swept there, outside every segment.
     */
    private static Part beside(Sweep sweep, Segment s, boolean left) {
        float ms = (s.ax() + s.bx()) / 2, mt = (s.ay() + s.by()) / 2;
        if (Math.abs(s.by() - s.ay()) <= 1e-3f * Math.abs(s.bx() - s.ax())) {
            // A level segment, or one so nearly level that its own rows hold only slivers, bounds the rows above and
            // below it.
            boolean above = left == s.bx() > s.ax();
            float y = above ? s.high() : s.low();
            for (Part part : sweep.parts()) {
                if ((above ? part.bottom() : part.top()) == y && ms >= part.left().x(y) && ms <= part.right().x(y)) {
                    return part;
                }
            }
            return null;
        }
        // Running up, its left lies towards lower x; of its rows, the one nearest its middle.
        boolean lower = left == s.by() > s.ay();
        Part nearest = null;
        float distance = Float.POSITIVE_INFINITY;
        for (Part part : sweep.parts()) {
            if ((lower ? part.right() : part.left()) != s) { continue; }
            float d = Math.max(0, Math.max(part.bottom() - mt, mt - part.top()));
            if (d < distance) {
                distance = d;
                nearest = part;
            }
        }
        return nearest;
    }

    private static List<Point> chain(float from, float to, float y, TreeMap<Float, List<Float>> levels, float epsilon) {
        List<Point> result = new ArrayList<>();
        result.add(new Point(from, y));
        for (float x : levels.getOrDefault(y, List.of())) {
            if (x > from + epsilon && x < to - epsilon) { result.add(new Point(x, y)); }
        }
        if (to - from > epsilon) { result.add(new Point(to, y)); }
        return result;
    }

    /**
     * The segments with every end within the tolerance of a grid plane (BoardRoadBank#GRID) moved onto it, any other
     * within the tolerance above a lower end's row onto that row, and those left coincident or of no length dropped:
     * Area's outlines put one level edge a float step either side of a row, and a row that thin between them would hold
     * only upright slivers.
     */
    private static List<Segment> rows(List<Segment> segments, float epsilon) {
        java.util.TreeSet<Float> ys = new java.util.TreeSet<>();
        for (Segment s : segments) {
            ys.add(s.ay());
            ys.add(s.by());
        }
        Map<Float, Float> row = new HashMap<>();
        float grid = BoardRoadBank.GRID * BoardGeometry.hexScale(), start = Float.NaN;
        for (float y : ys) {
            // A row within the tolerance of a grid plane lies on it, as a hex's level borders do in both hexes.
            long k = Math.round(y / grid);
            float plane = k * grid;
            if (Math.abs(y - plane) <= epsilon) {
                row.put(y, plane);
                continue;
            }
            if (Float.isNaN(start) || y - start > epsilon) { start = y; }
            row.put(y, start);
        }
        List<Segment> result = new ArrayList<>(segments.size());
        Set<List<Float>> seen = new HashSet<>();
        for (Segment s : segments) {
            float ay = row.get(s.ay()), by = row.get(s.by());
            if (s.ax() == s.bx() && ay == by) { continue; }
            boolean forward = s.ax() < s.bx() || s.ax() == s.bx() && ay < by;
            if (!seen.add(forward ? List.of(s.ax(), ay, s.bx(), by) : List.of(s.bx(), by, s.ax(), ay))) { continue; }
            result.add(ay == s.ay() && by == s.by() ? s : new Segment(s.ax(), ay, s.bx(), by));
        }
        return result;
    }

    /** Every segment split where another crosses it, so no two cross inside a sweep row; coincident ones merge. */
    private static List<Segment> split(List<Segment> segments, float epsilon) {
        int n = segments.size();
        List<List<Float>> cuts = new ArrayList<>(n);
        for (int i = 0; i < n; i++) { cuts.add(new ArrayList<>(List.of(0f, 1f))); }
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            float sMinX = Math.min(s.ax(), s.bx()), sMaxX = Math.max(s.ax(), s.bx());
            for (int j = i + 1; j < n; j++) {
                Segment o = segments.get(j);
                if (Math.max(o.ax(), o.bx()) < sMinX || Math.min(o.ax(), o.bx()) > sMaxX
                      || o.high() < s.low() || o.low() > s.high()) { continue; }
                float[] hit = intersection(s.ax(), s.ay(), s.bx(), s.by(), o.ax(), o.ay(), o.bx(), o.by());
                if (hit != null) {
                    cuts.get(i).add(hit[0]);
                    cuts.get(j).add(hit[1]);
                }
                // Overlapping outlines (a piece along the hex's own edge, or a cut along a face's edge) split at each
                // other's ends, even where, not quite parallel, they also cross at a shared end.
                overlap(s, o, cuts.get(i), epsilon);
                overlap(o, s, cuts.get(j), epsilon);
            }
        }
        List<Segment> result = new ArrayList<>();
        Set<List<float[]>> seen = new HashSet<>();
        Map<Long, float[]> snapped = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Segment s = segments.get(i);
            List<Float> ts = cuts.get(i);
            ts.sort(null);
            float[] previous = snap(snapped, s.ax(), s.ay(), epsilon);
            for (int k = 1; k < ts.size(); k++) {
                float t = ts.get(k);
                float[] next = t >= 1 ? snap(snapped, s.bx(), s.by(), epsilon)
                      : snap(snapped, s.ax() + (s.bx() - s.ax()) * t, s.ay() + (s.by() - s.ay()) * t, epsilon);
                if (Math.hypot(next[0] - previous[0], next[1] - previous[1]) > epsilon) {
                    // Snapped points are shared arrays, so identical segments compare equal.
                    boolean forward = previous[0] < next[0] || previous[0] == next[0] && previous[1] < next[1];
                    if (seen.add(forward ? List.of(previous, next) : List.of(next, previous))) {
                        result.add(new Segment(previous[0], previous[1], next[0], next[1]));
                    }
                    previous = next;
                }
            }
        }
        return result;
    }

    /** Where another segment's ends lie on this one, within the tolerance of its line, as cut parameters. */
    private static void overlap(Segment s, Segment o, List<Float> cuts, float epsilon) {
        float dx = s.bx() - s.ax(), dy = s.by() - s.ay(), length2 = dx * dx + dy * dy;
        if (length2 == 0) { return; }
        float length = (float) Math.sqrt(length2);
        for (float[] p : new float[][] { { o.ax(), o.ay() }, { o.bx(), o.by() } }) {
            float off = Math.abs((p[0] - s.ax()) * dy - (p[1] - s.ay()) * dx) / length;
            float t = ((p[0] - s.ax()) * dx + (p[1] - s.ay()) * dy) / length2;
            if (off <= epsilon && t > 0 && t < 1) { cuts.add(t); }
        }
    }

    /** Points within the tolerance of each other merge, so crossings computed from either segment coincide. */
    private static float[] snap(Map<Long, float[]> snapped, float x, float y, float epsilon) {
        long gx = Math.round(x / (epsilon * 4)), gy = Math.round(y / (epsilon * 4));
        for (long dx = -1; dx <= 1; dx++) {
            for (long dy = -1; dy <= 1; dy++) {
                float[] existing = snapped.get((gx + dx) * 73856093L ^ (gy + dy) * 19349663L);
                if (existing != null && Math.hypot(existing[0] - x, existing[1] - y) <= epsilon * 4) { return existing; }
            }
        }
        float[] point = { x, y };
        snapped.put(gx * 73856093L ^ gy * 19349663L, point);
        return point;
    }

}
