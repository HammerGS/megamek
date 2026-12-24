/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.BasicStroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Point;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Section;
import megamek.common.board.RailRoute;
import org.megamek.render.math.Vector3;

/** Local bridge facets, derived at chunk preparation from the same carriageway that carries roads and rails. */
final class BoardBridgeMesh {
    /** The top of a concrete deck's rails, and of the kerb they stand on, in model px above the deck. */
    static final float PARAPET = 2.5f;
    static final float KERB = .8f;
    /** How far the arch ring and the spandrel above it stand back from the deck's edge, and the ring's height. */
    private static final float RING_INSET = .55f, WEB_INSET = 1.1f, RING = 1.3f;
    private static final Section TOP_RAIL = new Section(.95f, .55f), RAIL = new Section(.5f, .4f),
          POST = new Section(1.25f, 1.25f), END_POST = new Section(1.9f, 2);
    private static final double POST_SPACING = 9;
    /** How far a drawn outline may cut its curves: the deck's own, and the arches' behind and under its edge. */
    private static final double FLATNESS = .05, UNDER = .15;

    private BoardBridgeMesh() { }

    /**
     * Model coordinates: deck top at zero, before the shared bridge grade and placement are applied. From afar
     * ({@code lod}) a concrete deck has plain solid parapets and spandrels.
     */
    static List<BoardBridge.Facet> build(BoardScene.Tile tile, BoardBridge.Deck deck, TerrainLod lod) {
        if (deck.military()) {
            var faces = new ArrayList<BoardBridge.Facet>();
            BoardBridgeMilitary.append(faces, tile, deck);
            return List.copyOf(faces);
        }
        var outline = outline(tile, deck);
        Area carriageway = outline.carriageway(), slab = outline.slab();
        Area kerbs = new Area(slab);
        kerbs.subtract(carriageway);
        var faces = new ArrayList<BoardBridge.Facet>();
        cap(faces, carriageway, 0, true, BoardBridge.Part.TOP, null);
        if (BoardRoad.roundabout(deck.exits()) && kerbs.contains(0, 0)) {
            Area island = hub();
            island.intersect(kerbs);
            kerbs.subtract(island);
            dome(faces, contours(island).getFirst());
        }
        if (deck.truss()) {
            cap(faces, slab, -BoardBridge.SLAB, false, BoardBridge.Part.STRUCTURE, BoardBridge.Finish.SOFFIT);
            Area steel = BoardBridgeTruss.append(faces, carriageway, kerbs, deck);
            slabWalls(faces, slab, steel);
        } else {
            boolean detailed = lod == TerrainLod.FULL || lod == TerrainLod.MEDIUM;
            float kerb = detailed ? KERB : PARAPET;
            walls(faces, slab, -BoardBridge.SLAB, 0, BoardBridge.Part.STRUCTURE, null);
            cap(faces, kerbs, kerb, true, BoardBridge.Part.STRUCTURE, null);
            walls(faces, kerbs, 0, kerb, BoardBridge.Part.STRUCTURE, null);
            arch(faces, tile, deck, slab, detailed);
            if (detailed) { parapet(faces, carriageway, deck); }
        }
        return List.copyOf(faces);
    }

    /**
     * What carries a concrete deck: a spandrel standing back in the shadow of the slab's edge, on an arch ring (where
     * {@code detailed}) that follows the deck's underside ({@link BoardBridgeSoffit}) from its piers and banks up to its
     * crown.
     */
    private static void arch(List<BoardBridge.Facet> faces, BoardScene.Tile tile, BoardBridge.Deck deck, Area slab, boolean detailed) {
        var soffit = deck.soffit();
        Area web = margin(tile, deck, BoardBridge.SHOULDER - WEB_INSET, UNDER);
        Level under = p -> -soffit.depth(p), spring = p -> Math.min(-BoardBridge.SLAB, RING - soffit.depth(p));
        Area ledge = new Area(slab);
        ledge.subtract(web);
        cap(faces, ledge, -BoardBridge.SLAB, false, BoardBridge.Part.STRUCTURE, BoardBridge.Finish.SOFFIT);
        walls(faces, web, soffit, detailed ? spring : under, p -> -BoardBridge.SLAB, BoardBridge.Finish.SPANDREL);
        if (!detailed) {
            cap(faces, web, deck, under, false);
            return;
        }
        Area ring = margin(tile, deck, BoardBridge.SHOULDER - RING_INSET, UNDER);
        Area shelf = new Area(ring);
        shelf.subtract(web);
        cap(faces, shelf, deck, spring, true);
        walls(faces, ring, soffit, under, spring, BoardBridge.Finish.CONCRETE);
        cap(faces, ring, deck, under, false);
    }

    /** A height above the deck that varies over it. */
    private interface Level { float at(Vector3 point); }

    /** Each arm in rows along its own hex edge, as its arch's chords lie: other rows would only cut them to slivers. */
    private static void cap(List<BoardBridge.Facet> faces, Area area, BoardBridge.Deck deck, Level z, boolean up) {
        for (var arm : BoardBridgeMembers.arms(deck.exits()).entrySet()) {
            var row = BoardBridgeMembers.edge(arm.getKey()).along();
            Area part = arm.getValue();
            part.intersect(area);
            part.transform(new AffineTransform(row.x(), -row.y(), row.y(), row.x(), 0, 0));
            for (var triangle : BoardTacticalGeometry.flat(part, -1)) {
                var corners = Stream.of(triangle.a(), triangle.b(), triangle.c()).map(p ->
                      new Vector3((float) (row.x() * p.x - row.y() * p.y), (float) (row.y() * p.x + row.x() * p.y), 0)).toList();
                for (var piece : deck.soffit().pieces(corners)) {
                    var points = piece.stream().map(p -> new Vector3(p.x, p.y, z.at(p))).toList();
                    for (int i = 1; i + 1 < points.size(); i++) {
                        BoardBridge.triangle(faces, points.getFirst(), points.get(up ? i : i + 1), points.get(up ? i + 1 : i),
                              BoardBridge.Part.STRUCTURE, up ? BoardBridge.Finish.CONCRETE : BoardBridge.Finish.SOFFIT);
                    }
                }
            }
        }
    }

    private static void walls(List<BoardBridge.Facet> faces, Area area, BoardBridgeSoffit soffit, Level low, Level high,
          BoardBridge.Finish finish) {
        for (var loop : contours(area)) {
            for (int i = 0; i < loop.size(); i++) {
                var points = soffit.along(loop.get(i), loop.get((i + 1) % loop.size()));
                for (int k = 0; k + 1 < points.size(); k++) {
                    Vector3 a = points.get(k), b = points.get(k + 1);
                    wall(faces, a, b, low.at(a), low.at(b), high.at(a), high.at(b), BoardBridge.Part.STRUCTURE, finish);
                }
            }
        }
    }

    /** Square posts and two rails along each kerb, with a heavier post where the deck ends. */
    private static void parapet(List<BoardBridge.Facet> faces, Area carriageway, BoardBridge.Deck deck) {
        var members = new BoardBridgeMembers(faces, BoardBridge.Part.STRUCTURE, null, deck.exits());
        for (var kerb : BoardBridgeMembers.kerbs(carriageway, BoardBridge.SHOULDER / 2, deck.exits(), BoardBridgeMembers.BEND)) {
            var line = kerb.points();
            var first = BoardBridgeMembers.edge(kerb.first()).plane();
            var last = BoardBridgeMembers.edge(kerb.last()).plane();
            members.chord(line, PARAPET - TOP_RAIL.depth() / 2, TOP_RAIL, first, last);
            members.chord(line, (KERB + PARAPET - TOP_RAIL.depth()) / 2, RAIL, first, last);
            double[] along = BoardBridgeMembers.along(line);
            double length = along[along.length - 1];
            int posts = Math.max(1, (int) Math.rint(length / POST_SPACING));
            for (int i = 0; i < posts; i++) {
                post(members, line, along, (i + .5) * length / posts, POST, PARAPET + .35f);
            }
            if ((deck.joints() & 1 << kerb.first()) == 0) { post(members, line, along, END_POST.depth() / 2, END_POST, PARAPET + .7f); }
            if ((deck.joints() & 1 << kerb.last()) == 0) { post(members, line, along, length - END_POST.depth() / 2, END_POST, PARAPET + .7f); }
        }
    }

    private static void post(BoardBridgeMembers members, List<Point> line, double[] along, double at, Section section, float top) {
        var tangent = BoardBridgeMembers.at(line, along, at + .1).sub(BoardBridgeMembers.at(line, along, at - .1)).unit();
        members.vertical(BoardBridgeMembers.at(line, along, at), tangent, section, KERB, top, true);
    }

    /** The same clipped boundaries form the suspended deck and the solid support at a bank. */
    record Outline(Area carriageway, Area slab) { }

    static Outline outline(BoardScene.Tile tile, BoardBridge.Deck deck) {
        return new Outline(margin(tile, deck, 0), margin(tile, deck, BoardBridge.SHOULDER));
    }

    static Area margin(BoardScene.Tile tile, BoardBridge.Deck deck, float margin) { return margin(tile, deck, margin, FLATNESS); }

    /** The deck's lanes widened by {@code margin}, cut at its exits' hex edges, its curves drawn within {@code flatness}. */
    private static Area margin(BoardScene.Tile tile, BoardBridge.Deck deck, float margin, double flatness) {
        Area area = deck.slab(tile.coords()).footprint(margin);
        boolean rail = false;
        for (var feature : tile.features()) {
            var marker = feature.decoration();
            if (RailRoute.kind(marker) != RailRoute.Kind.RAIL || !RailRoute.onDeck(marker)) { continue; }
            rail = true;
            int sides = RailRoute.drawnSides(marker, deck.exits());
            for (var line : RailRoute.lines(sides, RailRoute.pieces(marker, sides), deck.corridor())) {
                Path2D.Float path = new Path2D.Float();
                float[] first = line.at(0);
                path.moveTo(first[0], first[1]);
                int samples = line.from() >= 0 && line.to() >= 0
                      && (!RailRoute.straight(RailRoute.piece(line.from(), line.to())) || line.oa() != line.ob()) ? 24 : 1;
                for (int i = 1; i <= samples; i++) {
                    float[] point = line.at(i / (float) samples);
                    path.lineTo(point[0], point[1]);
                }
                float half = deck.corridor().sides() == 0 ? BoardRoad.Kind.PAVED.halfWidth
                      : BoardRoad.CORRIDOR_HALF - RailRoute.BESIDE_RAIL;
                area.add(band(path, half + margin));
            }
        }
        if (BoardRoad.roundabout(deck.exits()) && (rail || margin > 0)) { area.add(hub()); }
        clipExits(area, deck.exits());
        // One polygon per boundary is shared by caps, walls and the kerb subtraction.
        return polygon(area, flatness);
    }

    private static Area hub() {
        float r = BoardRoad.ROUNDABOUT_RADIUS;
        return new Area(new Ellipse2D.Float(-r, -r, 2 * r, 2 * r));
    }

    /** Follow the actual inner edge of the lane from deck level up to a shallow, rounded crown. */
    private static void dome(List<BoardBridge.Facet> faces, List<Vector3> rim) {
        int bands = 10;
        List<Vector3> outer = rim;
        for (int i = 1; i <= bands; i++) {
            double angle = i * Math.PI / (2 * bands);
            float scale = (float) Math.cos(angle), height = PARAPET * (float) Math.sin(angle);
            var inner = i == bands ? java.util.Collections.nCopies(rim.size(), new Vector3(0, 0, PARAPET))
                  : rim.stream().map(p -> new Vector3(p.x * scale, p.y * scale, height)).toList();
            for (int j = 0; j < rim.size(); j++) {
                int k = (j + 1) % rim.size();
                BoardBridge.triangle(faces, outer.get(j), inner.get(j), outer.get(k), BoardBridge.Part.STRUCTURE);
                if (i < bands) {
                    BoardBridge.triangle(faces, outer.get(k), inner.get(j), inner.get(k), BoardBridge.Part.STRUCTURE);
                }
            }
            outer = inner;
        }
    }

    private static Area band(Path2D path, float halfWidth) {
        return new Area(new BasicStroke(halfWidth * 2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
              .createStrokedShape(path));
    }

    /** Joined mouths share exact seam planes; wide shoulders may overhang an unused neighbouring hex. */
    static void clipExits(Area area, int exits) {
        var bounds = area.getBounds2D();
        List<Vector3> boundary = List.of(new Vector3((float) bounds.getMinX(), (float) bounds.getMinY(), 0),
              new Vector3((float) bounds.getMaxX(), (float) bounds.getMinY(), 0),
              new Vector3((float) bounds.getMaxX(), (float) bounds.getMaxY(), 0),
              new Vector3((float) bounds.getMinX(), (float) bounds.getMaxY(), 0));
        for (int edge = 0; edge < 6; edge++) {
            if ((exits & 1 << BoardGeometry.edgeDirection(edge)) != 0) {
                boundary = BoardTacticalGeometry.clip(boundary, BoardGeometry.modelCorner(edge), BoardGeometry.modelCorner(edge + 1));
            }
        }
        Path2D.Float path = new Path2D.Float();
        for (int i = 0; i < boundary.size(); i++) {
            var point = boundary.get(i);
            if (i == 0) { path.moveTo(point.x, point.y); }
            else { path.lineTo(point.x, point.y); }
        }
        if (boundary.isEmpty()) { area.reset(); return; }
        path.closePath();
        area.intersect(new Area(path));
    }

    private static Area polygon(Area area, double flatness) {
        Path2D.Float path = new Path2D.Float();
        path.append(area.getPathIterator(null, flatness), false);
        return new Area(path);
    }

    /** Closed exposed contours, with filled area on the right; internal Area seams never become kerbs. */
    static List<List<Vector3>> contours(Area area) {
        Area shape = polygon(area, FLATNESS);
        Map<Long, Vector3> vertices = new LinkedHashMap<>();
        Map<Vector3, List<Vector3>> edges = new LinkedHashMap<>();
        List<Vector3[]> segments = new ArrayList<>();
        float[] point = new float[6];
        Vector3 first = null, previous = null;
        for (var it = shape.getPathIterator(null); !it.isDone(); it.next()) {
            int type = it.currentSegment(point);
            Vector3 next = type == PathIterator.SEG_CLOSE ? first : vertex(vertices, point[0], point[1]);
            if (type == PathIterator.SEG_MOVETO) {
                first = previous = next;
                continue;
            }
            if (previous != next) { segments.add(new Vector3[] { previous, next }); }
            previous = next;
        }
        for (Vector3[] segment : segments) {
            Vector3 a = segment[0], b = segment[1];
            double dx = b.x - a.x, dy = b.y - a.y, length2 = dx * dx + dy * dy;
            var cuts = new TreeMap<Double, Vector3>();
            cuts.put(0d, a); cuts.put(1d, b);
            // Boolean subtraction can leave only part of a collinear segment exposed (especially at exit mouths).
            for (Vector3 pointOnEdge : vertices.values()) {
                double px = pointOnEdge.x - a.x, py = pointOnEdge.y - a.y;
                double t = (px * dx + py * dy) / length2;
                if (t > 0 && t < 1 && Math.abs(px * dy - py * dx) < 1e-5 * Math.sqrt(length2)) {
                    cuts.put(t, pointOnEdge);
                }
            }
            previous = null;
            for (Vector3 next : cuts.values()) {
                if (previous != null) { boundary(edges, previous, next); }
                previous = next;
            }
        }
        List<List<Vector3>> result = new ArrayList<>();
        while (!edges.isEmpty()) {
            List<Vector3> loop = new ArrayList<>();
            first = edges.keySet().iterator().next();
            Vector3 current = first;
            previous = null;
            do {
                loop.add(current);
                var following = edges.get(current);
                if (following == null) { throw new IllegalStateException("Open bridge contour at " + current); }
                Vector3 next = following.getFirst();
                if (previous != null && following.size() > 1) {
                    double turn = Double.POSITIVE_INFINITY;
                    for (Vector3 candidate : following) {
                        double ax = current.x - previous.x, ay = current.y - previous.y;
                        double bx = candidate.x - current.x, by = candidate.y - current.y;
                        double angle = Math.atan2(ax * by - ay * bx, ax * bx + ay * by);
                        if (angle < turn) { turn = angle; next = candidate; }
                    }
                }
                following.remove(next);
                if (following.isEmpty()) { edges.remove(current); }
                previous = current;
                current = next;
            } while (current != first);
            if (loop.size() >= 3) { result.add(loop); }
        }
        return result;
    }

    private static void boundary(Map<Vector3, List<Vector3>> edges, Vector3 from, Vector3 to) {
        if (from == to) { return; }
        // Area contours keep their interior on the right. A shared internal seam occurs in opposite directions;
        // cancel those pairs after splitting, preserving closed boundaries even around float-sized slivers.
        var reverse = edges.get(to);
        if (reverse != null && reverse.remove(from)) {
            if (reverse.isEmpty()) { edges.remove(to); }
        } else {
            edges.computeIfAbsent(from, ignored -> new ArrayList<>()).add(to);
        }
    }

    /** Weld float-rounding duplicates without moving the first boundary coordinate. */
    private static Vector3 vertex(Map<Long, Vector3> vertices, float x, float y) {
        int column = Math.round(x * 100000), row = Math.round(y * 100000);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                long near = (long) (column + dx) << 32 | Integer.toUnsignedLong(row + dy);
                Vector3 point = vertices.get(near);
                if (point != null && Math.hypot(point.x - x, point.y - y) <= 1e-5) { return point; }
            }
        }
        long key = (long) column << 32 | Integer.toUnsignedLong(row);
        Vector3 point = new Vector3(x, y, 0);
        vertices.put(key, point);
        return point;
    }

    static void cap(List<BoardBridge.Facet> faces, Area area, float z, boolean up, BoardBridge.Part part, BoardBridge.Finish finish) {
        for (var triangle : BoardTacticalGeometry.flat(area, -1)) {
            Vector3 a = new Vector3(triangle.a()).add(0, 0, z);
            Vector3 b = new Vector3(triangle.b()).add(0, 0, z);
            Vector3 c = new Vector3(triangle.c()).add(0, 0, z);
            BoardBridge.triangle(faces, a, up ? b : c, up ? c : b, part, finish);
        }
    }

    static void walls(List<BoardBridge.Facet> faces, Area area, float low, float high, BoardBridge.Part part, BoardBridge.Finish finish) {
        for (var loop : contours(area)) {
            for (int i = 0; i < loop.size(); i++) {
                wall(faces, loop.get(i), loop.get((i + 1) % loop.size()), low, low, high, high, part, finish);
            }
        }
    }

    /** Keep exposed slab ends, but omit concrete faces buried in the coplanar steel fascia. */
    private static void slabWalls(List<BoardBridge.Facet> faces, Area slab, Area steel) {
        var covered = contours(steel);
        for (var loop : contours(slab)) {
            for (int i = 0; i < loop.size(); i++) {
                Vector3 a = loop.get(i), b = loop.get((i + 1) % loop.size());
                double dx = b.x - a.x, dy = b.y - a.y, length2 = dx * dx + dy * dy;
                var changes = new TreeMap<Double, Integer>();
                changes.put(0d, 0); changes.put(1d, 0);
                for (var boundary : covered) {
                    for (int j = 0; j < boundary.size(); j++) {
                        Vector3 c = boundary.get(j), d = boundary.get((j + 1) % boundary.size());
                        double cx = c.x - a.x, cy = c.y - a.y, ex = d.x - a.x, ey = d.y - a.y;
                        double tolerance = 1e-5 * Math.sqrt(length2);
                        if (Math.abs(cx * dy - cy * dx) > tolerance || Math.abs(ex * dy - ey * dx) > tolerance) {
                            continue;
                        }
                        double from = (cx * dx + cy * dy) / length2, to = (ex * dx + ey * dy) / length2;
                        double start = Math.max(0, Math.min(from, to)), end = Math.min(1, Math.max(from, to));
                        if (end > start) {
                            changes.merge(start, 1, Integer::sum); changes.merge(end, -1, Integer::sum);
                        }
                    }
                }
                double previous = 0;
                int coverage = 0;
                for (var change : changes.entrySet()) {
                    double t = change.getKey();
                    if (coverage == 0 && t > previous) {
                        wall(faces, new Vector3(a).lerp(b, (float) previous), new Vector3(a).lerp(b, (float) t),
                              -BoardBridge.SLAB, -BoardBridge.SLAB, 0, 0, BoardBridge.Part.STRUCTURE, null);
                    }
                    coverage += change.getValue();
                    previous = t;
                }
            }
        }
    }

    /** The upright face over ab, from {@code lowA} and {@code lowB} up to {@code highA} and {@code highB}. */
    private static void wall(List<BoardBridge.Facet> faces, Vector3 a, Vector3 b, float lowA, float lowB, float highA, float highB,
          BoardBridge.Part part, BoardBridge.Finish finish) {
        Vector3 bottomA = new Vector3(a).add(0, 0, lowA), topA = new Vector3(a).add(0, 0, highA);
        Vector3 bottomB = new Vector3(b).add(0, 0, lowB), topB = new Vector3(b).add(0, 0, highB);
        BoardBridge.triangle(faces, bottomA, topB, bottomB, part, finish);
        BoardBridge.triangle(faces, bottomA, topA, topB, part, finish);
    }
}
