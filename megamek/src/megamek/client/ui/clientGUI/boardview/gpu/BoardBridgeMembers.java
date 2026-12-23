/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.BasicStroke;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;

import org.megamek.render.math.Vector3;

/**
 * Closed straight members along a built deck's kerbs, in local board-model units: a truss's steel, a concrete parapet's
 * rails and posts, a military bridge's panels. Each is cut and closed at the hex edges of the deck's {@code exits}, so
 * joined decks meet exactly. Owns only this rebuild's emitted facets, no retained mutable geometry.
 */
record BoardBridgeMembers(List<BoardBridge.Facet> faces, BoardBridge.Part part, BoardBridge.Finish finish, int exits) {
    private static final List<Point> CORNERS = IntStream.range(0, 6).mapToObj(BoardGeometry::modelCorner)
          .map(p -> new Point(p.x, p.y)).toList();
    private static final int[][] EDGES = { { 2, 1 }, { 1, 0 }, { 0, 5 }, { 5, 4 }, { 4, 3 }, { 3, 2 } };
    private static final int[][] RING = { { 1, 1 }, { -1, 1 }, { -1, -1 }, { 1, -1 } };
    private static final List<Edge> SIDES = IntStream.range(0, 6).mapToObj(BoardBridgeMembers::side).toList();
    /** How far a line may cut a kerb's curve, model px: a structural chord's not at all, a rail's or a panel's 7 cm. */
    static final double EXACT = .0001, BEND = .2;

    record Point(double x, double y) {
        Point add(Point p) { return new Point(x + p.x, y + p.y); }
        Point sub(Point p) { return new Point(x - p.x, y - p.y); }
        Point scale(double amount) { return new Point(x * amount, y * amount); }
        double dot(Point p) { return x * p.x + y * p.y; }
        double length() { return Math.hypot(x, y); }
        Point unit() { return scale(1 / length()); }
        Vector3 at(float z) { return new Vector3((float) x, (float) y, z); }
    }

    /** {@code width} lies across the member in plan, {@code depth} along its other section axis. */
    record Section(float width, float depth) { }
    record Edge(Point middle, Point along, Point inward) {
        Plane plane() { return new Plane(middle.at(0), inward.at(0)); }
    }
    /** One kerb between two exit mouths, from side {@code first} to side {@code last}, the deck on its right. */
    record Chain(List<Point> points, int first, int last) { }
    record Plane(Vector3 point, Vector3 normal) { }
    private record Surface(List<Vector3> points, Vector3 outward, boolean visible) { }

    static Path2D path(List<Vector3> points) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(points.getFirst().x, points.getFirst().y);
        for (int i = 1; i < points.size(); i++) { path.lineTo(points.get(i).x, points.get(i).y); }
        path.closePath();
        return path;
    }

    static Edge edge(int direction) { return SIDES.get(direction); }

    private static Edge side(int direction) {
        Point a = CORNERS.get(EDGES[direction][0]), b = CORNERS.get(EDGES[direction][1]);
        Point along = b.sub(a).unit(), middle = a.add(b).scale(.5);
        Point inward = new Point(-along.y(), along.x());
        if (inward.dot(middle) > 0) { inward = inward.scale(-1); }
        return new Edge(middle, along, inward);
    }

    /** The hex divided between its exits' arms at the lines halfway between them, by exit; whole with fewer than two. */
    static Map<Integer, Area> arms(int exits) {
        if (Integer.bitCount(exits) < 2) {
            return Map.of(exits == 0 ? 0 : Integer.numberOfTrailingZeros(exits), new Area(new Rectangle2D.Float(-200, -200, 400, 400)));
        }
        var arms = new TreeMap<Integer, Area>();
        for (int d = 0; d < 6; d++) {
            if ((exits & 1 << d) == 0) { continue; }
            var path = new Path2D.Double();
            path.moveTo(0, 0);
            Point middle = edge(d).middle();
            // Directions run clockwise.
            for (int side : new int[] { 1, 0, -1 }) {
                int turn = 1;
                while (side != 0 && (exits & 1 << Math.floorMod(d - side * turn, 6)) == 0) { turn++; }
                double to = Math.atan2(middle.y(), middle.x()) + side * Math.toRadians(30 * turn);
                path.lineTo(200 * Math.cos(to), 200 * Math.sin(to));
            }
            path.closePath();
            arms.put(d, new Area(path));
        }
        return arms;
    }

    static int exit(Point point, int exits) {
        int result = -1;
        for (int d = 0; d < 6; d++) {
            if ((exits & (1 << d)) == 0) { continue; }
            Edge edge = edge(d);
            if (Math.abs(point.sub(edge.middle()).dot(edge.inward())) < .001) {
                if (result >= 0) { return -1; }
                result = d;
            }
        }
        return result;
    }

    /**
     * The kerb lines {@code offset} outside a deck's lanes, within {@code tolerance}: open exit mouths divide each closed
     * boundary into chains.
     */
    static List<Chain> kerbs(Area carriageway, double offset, int exits, double tolerance) {
        Path2D.Double boundary = new Path2D.Double();
        for (var contour : BoardBridgeMesh.contours(carriageway)) { boundary.append(path(contour), false); }
        // Stroke only exposed boundaries: Area can retain internal Boolean seams which are not structural edges.
        Area deck = new Area(carriageway);
        deck.add(new Area(new BasicStroke((float) (2 * offset), BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER)
              .createStrokedShape(boundary)));
        BoardBridgeMesh.clipExits(deck, exits);
        List<Chain> result = new ArrayList<>();
        for (var contour : BoardBridgeMesh.contours(deck)) {
            List<Point> loop = clean(contour.stream().map(p -> new Point(p.x, p.y)).toList(), EXACT);
            int count = loop.size(), start = -1;
            boolean[] mouth = new boolean[count];
            for (int i = 0; i < count; i++) {
                int d = exit(loop.get(i), exits);
                mouth[i] = d >= 0 && d == exit(loop.get((i + 1) % count), exits);
                if (mouth[i] && start < 0) { start = i; }
            }
            if (start < 0) { continue; }
            int i = (start + 1) % count;
            do {
                List<Point> points = new ArrayList<>();
                points.add(loop.get(i));
                while (!mouth[i]) {
                    i = (i + 1) % count;
                    points.add(loop.get(i));
                }
                if (points.size() > 1) {
                    result.add(new Chain(clean(points, tolerance), exit(points.getFirst(), exits), exit(points.getLast(), exits)));
                }
                i = (i + 1) % count;
            } while (i != (start + 1) % count);
        }
        return result;
    }

    /** The line without the points that lie within {@code tolerance} of the one through the points beside them. */
    static List<Point> clean(List<Point> points, double tolerance) {
        List<Point> result = new ArrayList<>();
        for (Point point : points) {
            if (result.isEmpty() || point.sub(result.getLast()).length() > .0001) { result.add(point); }
        }
        if (result.size() > 1 && result.getFirst().sub(result.getLast()).length() < .0001) { result.removeLast(); }
        // Area's Boolean operations split straight edges at float-rounded intersections. Offsetting these tiny
        // artificial corners magnifies their rounding into backward steps; retain the same boundary to its precision.
        for (int i = 1; i + 1 < result.size();) {
            if (distance(result.get(i), result.get(i - 1), result.get(i + 1)) < tolerance) { result.remove(i); }
            else { i++; }
        }
        return result;
    }

    static double distance(Point point, Point a, Point b) {
        Point span = b.sub(a);
        double squared = span.dot(span);
        double t = squared == 0 ? 0 : Math.clamp(point.sub(a).dot(span) / squared, 0, 1);
        return point.sub(a.add(span.scale(t))).length();
    }

    /** The distance along {@code line} of each of its points. */
    static double[] along(List<Point> line) {
        double[] along = new double[line.size()];
        for (int i = 1; i < line.size(); i++) { along[i] = along[i - 1] + line.get(i).sub(line.get(i - 1)).length(); }
        return along;
    }

    static Point at(List<Point> line, double[] along, double position) {
        for (int i = 0; i + 1 < line.size(); i++) {
            if (position <= along[i + 1] + 1e-9 || i == line.size() - 2) {
                double t = Math.clamp((position - along[i]) / (along[i + 1] - along[i]), 0, 1);
                return line.get(i).add(line.get(i + 1).sub(line.get(i)).scale(t));
            }
        }
        return line.getLast();
    }

    static Vector3 across(Vector3 direction) { return new Vector3(-direction.y, direction.x, 0).nor(); }

    /**
     * A level member along {@code line}, its axis at {@code z}, mitred at each bend. Its ends are square, or lie on
     * {@code first} and {@code last}, and are closed there.
     */
    void chord(List<Point> line, float z, Section section, Plane first, Plane last) {
        for (int i = 0; i + 1 < line.size(); i++) {
            Vector3 a = line.get(i).at(z), b = line.get(i + 1).at(z);
            boolean start = i == 0, end = i + 2 == line.size();
            member(a, b, across(new Vector3(b).sub(a).nor()), section, start, end,
                  start ? first : join(line, i), end ? last : join(line, i + 1));
        }
    }

    private static Plane join(List<Point> line, int i) {
        Point normal = line.get(i).sub(line.get(i - 1)).unit().add(line.get(i + 1).sub(line.get(i)).unit()).unit();
        return new Plane(line.get(i).at(0), normal.at(0));
    }

    /** Clip each closed member before triangulation, closing any cut at the shared tile plane. */
    private void solid(List<Surface> surfaces) {
        for (int edge = 0; edge < CORNERS.size(); edge++) {
            if ((exits & 1 << BoardGeometry.edgeDirection(edge)) == 0) { continue; }
            Vector3 a = CORNERS.get(edge).at(0), b = CORNERS.get((edge + 1) % CORNERS.size()).at(0);
            Vector3 along = new Vector3(b).sub(a).nor(), outward = new Vector3(along.y, -along.x, 0);
            if (surfaces.stream().flatMap(s -> s.points().stream())
                  .noneMatch(p -> new Vector3(p).sub(a).dot(outward) > .00001f)) { continue; }
            List<Surface> clipped = new ArrayList<>();
            List<Vector3> cut = new ArrayList<>();
            for (Surface surface : surfaces) {
                List<Vector3> polygon = BoardTacticalGeometry.clip(surface.points(), a, b);
                if (polygon.size() < 3) { continue; }
                clipped.add(new Surface(polygon, surface.outward(), surface.visible()));
                for (Vector3 point : polygon) {
                    if (Math.abs(new Vector3(point).sub(a).dot(outward)) < .00001f
                          && cut.stream().noneMatch(p -> p.dst2(point) < 1e-10f)) { cut.add(point); }
                }
            }
            if (cut.size() >= 3) {
                Vector3 centre = new Vector3();
                cut.forEach(centre::add);
                centre.scl(1f / cut.size());
                cut.sort(Comparator.comparingDouble(p -> Math.atan2(p.z - centre.z,
                      new Vector3(p).sub(centre).dot(along))));
                clipped.add(new Surface(cut, outward, true));
            }
            surfaces = clipped;
        }
        for (Surface surface : surfaces) {
            if (surface.visible()) { face(surface.points(), surface.outward()); }
        }
    }

    private void face(List<Vector3> points, Vector3 outward) {
        Vector3 normal = new Vector3(points.get(1)).sub(points.getFirst())
              .crs(new Vector3(points.get(2)).sub(points.getFirst()));
        for (int i = 3; i < points.size() && normal.len2() < 1e-12f; i++) {
            normal.set(points.get(i - 1)).sub(points.getFirst()).crs(new Vector3(points.get(i)).sub(points.getFirst()));
        }
        if (normal.len2() < 1e-12f) { return; }
        boolean reverse = normal.dot(outward) < 0;
        for (int i = 1; i + 1 < points.size(); i++) {
            BoardBridge.triangle(faces, points.getFirst(), points.get(reverse ? i + 1 : i),
                  points.get(reverse ? i : i + 1), part, finish);
        }
    }

    void member(Vector3 a, Vector3 b, Vector3 across, Section section, boolean capA, boolean capB, Plane clipA, Plane clipB) {
        Vector3 axis = new Vector3(b).sub(a).nor(), depth = new Vector3(axis).crs(across).nor();
        var first = ring(a, across, depth, axis, section, clipA);
        var last = ring(b, across, depth, axis, section, clipB);
        Vector3 centre = new Vector3(a).add(b).scl(.5f);
        List<Surface> surfaces = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            List<Vector3> quad = List.of(first.get(i), first.get((i + 1) % 4), last.get((i + 1) % 4), last.get(i));
            Vector3 middle = new Vector3();
            quad.forEach(middle::add);
            middle.scl(.25f).sub(centre);
            Vector3 outward = new Vector3(middle).mulAdd(axis, -middle.dot(axis));
            surfaces.add(new Surface(quad, outward, true));
        }
        // Hidden end faces still bound the solid when a tile plane cuts through an inclined member.
        surfaces.add(new Surface(first, new Vector3(axis).scl(-1), capA));
        surfaces.add(new Surface(last, axis, capB));
        solid(surfaces);
    }

    private static List<Vector3> ring(Vector3 end, Vector3 across, Vector3 depth, Vector3 axis, Section section, Plane clip) {
        List<Vector3> points = new ArrayList<>();
        for (int[] corner : RING) {
            Vector3 p = new Vector3(end).mulAdd(across, corner[0] * section.width() / 2)
                  .mulAdd(depth, corner[1] * section.depth() / 2);
            if (clip != null) {
                p.mulAdd(axis, new Vector3(clip.point()).sub(p).dot(clip.normal()) / axis.dot(clip.normal()));
            }
            points.add(p);
        }
        return points;
    }

    /** An upright post, {@code section}'s depth along {@code tangent}; {@code capped}: nothing covers its top. */
    void vertical(Point point, Point tangent, Section section, float low, float high, boolean capped) {
        Point across = new Point(-tangent.y(), tangent.x());
        List<Point> ring = new ArrayList<>();
        for (int[] corner : RING) {
            ring.add(point.add(across.scale(corner[0] * section.width() / 2))
                  .add(tangent.scale(corner[1] * section.depth() / 2)));
        }
        verticalRing(ring, point, low, high, capped);
    }

    void verticalRing(List<Point> ring, Point centre, float low, float high, boolean capped) {
        List<Surface> surfaces = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Point a = ring.get(i), b = ring.get((i + 1) % 4);
            surfaces.add(new Surface(List.of(a.at(low), b.at(low), b.at(high), a.at(high)),
                  a.add(b).scale(.5).sub(centre).at(0), true));
        }
        surfaces.add(new Surface(ring.stream().map(p -> p.at(low)).toList(), new Vector3(0, 0, -1), false));
        surfaces.add(new Surface(ring.stream().map(p -> p.at(high)).toList(), new Vector3(0, 0, 1), capped));
        solid(surfaces);
    }
}
