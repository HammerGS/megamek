/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Chain;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Plane;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Point;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Section;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/**
 * A military bridge, as units lay in play: braced steel panels on transoms carry a timber deck with steel treadways, and
 * over open water the span rides on pontoons. In local board-model units, the deck's top at zero, as
 * {@link BoardBridgeMesh}; its ends on its banks in world units, as {@link BoardBridgeFooting}.
 */
final class BoardBridgeMilitary {
    /** How far the planks reach past the lanes, and the underside of the transoms, model px. */
    static final float EDGE = .9f, DEPTH = 2.5f;
    /** The highest deck above the water that still rides on pontoons: one level, and what a deck at the waterline is raised by. */
    static final float AFLOAT = 20;
    private static final BoardBridge.Finish STEEL = steel("#7f8457"), DARK = steel("#4b4e39"), HULL = steel("#6d7257");
    private static final float PLANK = .45f, STRINGER = 1.4f, RIBAND = .6f;
    /** The steel treadways, either side of the lanes' middle, as margins of the lanes. */
    private static final float TREAD_OUTER = -4.5f, TREAD_INNER = -10;
    /** The panels' line outside the lanes, their chords' heights and their length. */
    private static final float LINE = 1.9f, LOW = -1.5f, HIGH = 5;
    private static final double PANEL = 9;
    private static final Section CHORD = new Section(1, .85f), POST = new Section(.8f, .8f), BAR = new Section(.5f, .5f),
          BRACE = new Section(.45f, .5f), END_POST = new Section(1.4f, 1.3f), PLATE = new Section(2.6f, .4f),
          TRANSOM = new Section(.95f, 1), RAKER = new Section(.5f, .55f), LEG = new Section(1.1f, 1.1f);
    /** How far a transom stands out past its panels, and a pontoon's bows past the panels at the waterline. */
    private static final double OUT = 3.2, BOW = 10;
    /** A pontoon's half beam amidships and at its bow, and the bow's length. */
    private static final float BEAM = 3.8f, TIP = 2.2f, RAKE = 6.5f;

    private BoardBridgeMilitary() { }

    private static BoardBridge.Finish steel(String colour) {
        return new BoardBridge.Finish("structures/common/weathered-paint", 3, GpuColor.linear(Color.valueOf(colour)), null);
    }

    private static BoardBridge.Finish planks(Vector3 across) {
        return new BoardBridge.Finish("structures/common/timber-planks", 7, GpuColor.linear(Color.valueOf("#f2e2c2")), across);
    }

    private static BoardBridge.Finish treadway(Vector3 along) {
        return new BoardBridge.Finish(DARK.material(), 4, GpuColor.linear(Color.valueOf("#77726a")), along);
    }

    private static BoardBridge.Finish stripes(Vector3 along) {
        return new BoardBridge.Finish("structures/common/hazard-stripes", 2, Color.WHITE, along);
    }

    /** Appends the tile's span. */
    static void append(List<BoardBridge.Facet> faces, BoardScene.Tile tile, BoardBridge.Deck deck) {
        surface(faces, tile, deck);
        Area lanes = BoardBridgeMesh.margin(tile, deck, 0);
        for (var kerb : BoardBridgeMembers.kerbs(lanes, RIBAND / 2, deck.exits(), BoardBridgeMembers.BEND)) {
            new BoardBridgeMembers(faces, BoardBridge.Part.STRUCTURE, DARK, deck.exits()).chord(kerb.points(), RIBAND / 2,
                  new Section(RIBAND, RIBAND), BoardBridgeMembers.edge(kerb.first()).plane(),
                  BoardBridgeMembers.edge(kerb.last()).plane());
        }
        var steel = new BoardBridgeMembers(faces, BoardBridge.Part.STEEL, STEEL, deck.exits());
        var kerbs = BoardBridgeMembers.kerbs(lanes, LINE, deck.exits(), BoardBridgeMembers.BEND);
        for (var kerb : kerbs) {
            var line = kerb.points();
            panels(steel, line, BoardBridgeMembers.edge(kerb.first()).plane(), BoardBridgeMembers.edge(kerb.last()).plane());
            if ((deck.joints() & 1 << kerb.first()) == 0) { end(steel, line, false); }
            if ((deck.joints() & 1 << kerb.last()) == 0) { end(steel, line, true); }
        }
        for (int d = 0; d < 6; d++) {
            var mouth = (deck.exits() & 1 << d) == 0 ? null : mouth(kerbs, d);
            if (mouth == null) { continue; }
            int count = Math.max(1, (int) Math.rint(Math.max(length(mouth[0]), length(mouth[1])) / 2 / PANEL));
            for (int i = 0; i < count; i++) { transom(steel, crossing(mouth, (i + .5) / count / 2)); }
        }
    }

    /** What carries a span over open water, and stays on it whatever the deck's grade: pontoons, or towers on them. */
    static List<BoardBridge.Facet> afloat(BoardScene.Tile tile, BoardBridge.Deck deck) {
        if (deck.water() == 0) { return List.of(); }
        var faces = new ArrayList<BoardBridge.Facet>();
        var kerbs = BoardBridgeMembers.kerbs(BoardBridgeMesh.margin(tile, deck, 0), LINE, deck.exits(), BoardBridgeMembers.BEND);
        int exits = Integer.bitCount(deck.exits());
        for (int d = 0; d < 6; d++) {
            var mouth = (deck.exits() & 1 << d) == 0 ? null : mouth(kerbs, d);
            if (mouth == null) { continue; }
            if (deck.water() < DEPTH + 6) {
                // Four to a hex, two on each of a through deck's halves, but for one on a bank or under a slope.
                boolean level = (deck.banks() & 1 << d) == 0 && deck.rises().get(d) == 0;
                for (int i = level ? 0 : 1; i < (exits > 2 ? 1 : 2); i++) {
                    pontoon(faces, mouth, (2 * i + 1) / 8., 0, deck.water(), -DEPTH);
                }
            } else if (exits > 2 || d == Integer.numberOfTrailingZeros(deck.exits())) {
                tower(faces, mouth, deck);
            }
        }
        return faces;
    }

    /** Planks across the deck between two steel treadways, on the stringers' bed. Each exit's arm lays its own. */
    private static void surface(List<BoardBridge.Facet> faces, BoardScene.Tile tile, BoardBridge.Deck deck) {
        Area timber = BoardBridgeMesh.margin(tile, deck, EDGE), treads = BoardBridgeMesh.margin(tile, deck, TREAD_OUTER);
        treads.subtract(BoardBridgeMesh.margin(tile, deck, TREAD_INNER));
        Area between = new Area(timber);
        between.subtract(treads);
        for (var arm : BoardBridgeMembers.arms(deck.exits()).entrySet()) {
            var edge = BoardBridgeMembers.edge(arm.getKey());
            Area planked = new Area(between), steel = new Area(treads);
            planked.intersect(arm.getValue());
            steel.intersect(arm.getValue());
            BoardBridgeMesh.cap(faces, planked, 0, true, BoardBridge.Part.TOP, planks(axis(edge.along())));
            BoardBridgeMesh.cap(faces, steel, 0, true, BoardBridge.Part.TOP, treadway(axis(edge.inward())));
        }
        var ends = planks(Vector3.X);
        BoardBridgeMesh.cap(faces, timber, -PLANK, false, BoardBridge.Part.STRUCTURE, ends);
        BoardBridgeMesh.walls(faces, timber, -PLANK, 0, BoardBridge.Part.STRUCTURE, ends);
        Area bed = BoardBridgeMesh.margin(tile, deck, EDGE - 1.2f);
        BoardBridgeMesh.cap(faces, bed, -STRINGER, false, BoardBridge.Part.STEEL, DARK);
        BoardBridgeMesh.walls(faces, bed, -STRINGER, -PLANK, BoardBridge.Part.STEEL, DARK);
    }

    /** One line for both ways along it, so a texture laid on it runs on over a joint. */
    private static Vector3 axis(Point direction) {
        return (direction.x() > .001 || direction.x() > -.001 && direction.y() > 0 ? direction : direction.scale(-1)).at(0);
    }

    /** Panels along a kerb: two chords, a post at each joint and a bar between, and a diamond of braces. */
    private static void panels(BoardBridgeMembers steel, List<Point> line, Plane first, Plane last) {
        double[] along = BoardBridgeMembers.along(line);
        double length = along[along.length - 1];
        int halves = 2 * Math.max(1, (int) Math.rint(length / PANEL));
        double step = length / halves;
        for (float z : new float[] { LOW, HIGH }) { steel.chord(line, z, CHORD, first, last); }
        float low = LOW + CHORD.depth() / 2, high = HIGH - CHORD.depth() / 2, middle = (LOW + HIGH) / 2;
        for (int i = 0; i <= halves; i++) {
            Point at = BoardBridgeMembers.at(line, along, i * step);
            steel.vertical(at, tangent(line, along, i * step), i % 2 == 0 ? POST : BAR, low, high, false);
            if (i == halves) { break; }
            Point next = BoardBridgeMembers.at(line, along, (i + 1) * step);
            for (float z : new float[] { low, high }) {
                brace(steel, at.at(i % 2 == 0 ? middle : z), next.at(i % 2 == 0 ? z : middle), BRACE);
            }
        }
    }

    /** The heavier post at the span's end, the kerb's {@code last} or its first, with a striped plate against the traffic. */
    private static void end(BoardBridgeMembers steel, List<Point> line, boolean last) {
        double[] along = BoardBridgeMembers.along(line);
        double length = along[along.length - 1], post = END_POST.depth() / 2, plate = PLATE.depth() / 2;
        Point tangent = tangent(line, along, last ? length - post : post);
        steel.vertical(BoardBridgeMembers.at(line, along, last ? length - post : post), tangent, END_POST, LOW - CHORD.depth() / 2,
              HIGH + .9f, true);
        new BoardBridgeMembers(steel.faces(), BoardBridge.Part.STRUCTURE, stripes(tangent.at(0)), steel.exits())
              .vertical(BoardBridgeMembers.at(line, along, last ? length - plate : plate), tangent, PLATE, 1, HIGH + .5f, true);
    }

    private static Point tangent(List<Point> line, double[] along, double at) {
        return BoardBridgeMembers.at(line, along, at + .1).sub(BoardBridgeMembers.at(line, along, at - .1)).unit();
    }

    private static void brace(BoardBridgeMembers steel, Vector3 a, Vector3 b, Section section) {
        steel.member(a, b, BoardBridgeMembers.across(new Vector3(b).sub(a)), section, false, false, null, null);
    }

    /** The kerbs either side of exit {@code d}'s mouth, the one ending there first; null where a mouth beside it leaves none. */
    private static Chain[] mouth(List<Chain> kerbs, int d) {
        Chain in = null, out = null;
        for (var kerb : kerbs) {
            if (kerb.last() == d) { in = kerb; }
            if (kerb.first() == d) { out = kerb; }
        }
        return in == null || out == null ? null : new Chain[] { in, out };
    }

    private static double length(Chain kerb) {
        double[] along = BoardBridgeMembers.along(kerb.points());
        return along[along.length - 1];
    }

    /** The points of a mouth's two kerbs at the share {@code t} of each from the mouth: a line square across the deck. */
    private static Point[] crossing(Chain[] mouth, double t) {
        var points = new Point[2];
        for (int i = 0; i < 2; i++) {
            var line = mouth[i].points();
            double[] along = BoardBridgeMembers.along(line);
            points[i] = BoardBridgeMembers.at(line, along, (i == 0 ? 1 - t : t) * along[along.length - 1]);
        }
        return points;
    }

    /** A beam under the deck from kerb to kerb, a raker from each of its ends to the panel above. */
    private static void transom(BoardBridgeMembers steel, Point[] crossing) {
        Point axis = crossing[1].sub(crossing[0]).unit();
        float z = -DEPTH + TRANSOM.depth() / 2;
        Point a = crossing[0].sub(axis.scale(OUT)), b = crossing[1].add(axis.scale(OUT));
        steel.member(a.at(z), b.at(z), BoardBridgeMembers.across(axis.at(0)), TRANSOM, true, true, null, null);
        brace(steel, a.add(axis.scale(.4)).at(z), crossing[0].at(HIGH), RAKER);
        brace(steel, b.sub(axis.scale(.4)).at(z), crossing[1].at(HIGH), RAKER);
    }

    /** An open steel boat across the deck at the share {@code t} of a mouth's kerbs, shifted {@code aside} along the deck. */
    private static void pontoon(List<BoardBridge.Facet> faces, Chain[] mouth, double t, double aside, float water, float rim) {
        var crossing = crossing(mouth, t);
        Point axis = crossing[1].sub(crossing[0]).unit(), side = new Point(-axis.y(), axis.x());
        // On the inside of a sharp bend the boats would run into each other.
        Point a = crossing[0].sub(axis.scale(Math.min(BOW, length(mouth[0]) / 4))).add(side.scale(aside));
        Point b = crossing[1].add(axis.scale(Math.min(BOW, length(mouth[1]) / 4))).add(side.scale(aside));
        double length = b.sub(a).length();
        double[] at = { 0, RAKE, length - RAKE, length };
        float keel = -water - 2.2f, bow = -water - .4f, wale = .7f, hold = Math.max(rim - 1.6f, -water - 1);
        // Per station: the rim's outer and inner edges, the keel's and the hold's, on either side.
        var points = new Vector3[4][8];
        for (int i = 0; i < 4; i++) {
            boolean end = i == 0 || i == 3;
            float beam = end ? TIP : BEAM;
            Point outer = a.add(axis.scale(at[i])), inner = a.add(axis.scale(at[i] + (i == 0 ? wale : i == 3 ? -wale : 0)));
            for (int s = 0; s < 2; s++) {
                Point out = side.scale(s == 0 ? -1 : 1);
                float sheer = end ? .5f : 0;
                points[i][4 * s] = outer.add(out.scale(beam)).at(rim + sheer);
                points[i][4 * s + 1] = inner.add(out.scale(beam - wale)).at(rim + sheer);
                points[i][4 * s + 2] = outer.add(axis.scale(i == 0 ? 1.6 : i == 3 ? -1.6 : 0)).add(out.scale(beam * .8)).at(end ? bow : keel);
                points[i][4 * s + 3] = inner.add(out.scale(beam - wale)).at(hold);
            }
        }
        Vector3 up = Vector3.Z, down = new Vector3(0, 0, -1);
        for (int i = 0; i < 3; i++) {
            var p = points[i];
            var q = points[i + 1];
            for (int s = 0; s < 2; s++) {
                var out = side.scale(s == 0 ? -1 : 1).at(0);
                int k = 4 * s;
                facing(faces, p[k], q[k], q[k + 2], p[k + 2], out, HULL);
                facing(faces, p[k], q[k], q[k + 1], p[k + 1], up, STEEL);
                facing(faces, p[k + 1], q[k + 1], q[k + 3], p[k + 3], new Vector3(out).scl(-1), DARK);
            }
            facing(faces, p[2], q[2], q[6], p[6], down, HULL);
            facing(faces, p[3], q[3], q[7], p[7], up, DARK);
        }
        for (int i : new int[] { 0, 3 }) {
            var p = points[i];
            var out = axis.scale(i == 0 ? -1 : 1).at(0);
            facing(faces, p[0], p[4], p[6], p[2], out, HULL);
            facing(faces, p[0], p[4], p[5], p[1], up, STEEL);
            facing(faces, p[1], p[5], p[7], p[3], new Vector3(out).scl(-1), DARK);
        }
    }

    /** Under a deck a level above the water: a braced frame on each of two pontoons at the middle of the span. */
    private static void tower(List<BoardBridge.Facet> faces, Chain[] mouth, BoardBridge.Deck deck) {
        double apart = BEAM + 2.4;
        var steel = new BoardBridgeMembers(faces, BoardBridge.Part.STEEL, STEEL, deck.exits());
        var crossing = crossing(mouth, .5);
        Point axis = crossing[1].sub(crossing[0]).unit(), side = new Point(-axis.y(), axis.x());
        float rim = -deck.water() + 2.4f, foot = rim - 1.4f, head = -DEPTH + .4f;
        List<Point> legs = new ArrayList<>();
        for (double aside : new double[] { -apart, apart }) {
            pontoon(faces, mouth, .5, aside, deck.water(), rim);
            for (int i = 0; i < 2; i++) {
                legs.add(crossing[i].add(axis.scale(i == 0 ? 3 : -3)).add(side.scale(aside)));
            }
        }
        for (var leg : legs) { steel.vertical(leg, side, LEG, foot, head, false); }
        for (int[] pair : new int[][] { { 0, 1 }, { 2, 3 }, { 0, 2 }, { 1, 3 } }) {
            brace(steel, legs.get(pair[0]).at(foot + 1), legs.get(pair[1]).at(head - .5f), RAKER);
            brace(steel, legs.get(pair[1]).at(foot + 1), legs.get(pair[0]).at(head - .5f), RAKER);
            brace(steel, legs.get(pair[0]).at(head), legs.get(pair[1]).at(head), LEG);
        }
    }

    private static void facing(List<BoardBridge.Facet> faces, Vector3 a, Vector3 b, Vector3 c, Vector3 d, Vector3 out,
          BoardBridge.Finish finish) {
        BoardBridgeFooting.facing(faces, a, b, c, d, out, BoardBridge.Part.STEEL, finish);
    }

    /**
     * The deck's end on its bank toward {@code d}, in world units: the span runs on {@code span} past the hex edge, over
     * the bank's own slope, and a ramp between striped ribands from there to {@code reach}, all in one plane from
     * {@code top} at the edge to {@code toe}. Without a span only the planks run on. {@code lane} is half the lanes' width;
     * it, the span and the reach are in model px.
     */
    static void landing(List<BoardBridge.Facet> faces, BoardScene.Tile tile, int d, float lane, float span, float reach,
          float top, float toe, List<BoardSurface.Face> ground) {
        var edge = BoardBridgeMembers.edge(d);
        Point run = edge.middle().unit(), side = new Point(-run.y(), run.x());
        // Built in the deck's frame, exact at its edge, which the slightly non-regular lattice sets askew of the lanes.
        Beyond beyond = (offset, past) -> edge.middle().add(edge.along().scale(offset / edge.along().dot(side))).add(run.scale(past));
        var parts = new ArrayList<BoardBridge.Facet>();
        float wide = lane + EDGE;
        float[] strips = { -wide, -lane - TREAD_OUTER, -lane - TREAD_INNER, lane + TREAD_INNER, lane + TREAD_OUTER, wide };
        for (int i = 0; i + 1 < strips.length; i++) {
            BoardBridgeFooting.quad(parts, beyond.at(strips[i], 0).at(0), beyond.at(strips[i], reach).at(0),
                  beyond.at(strips[i + 1], reach).at(0), beyond.at(strips[i + 1], 0).at(0), BoardBridge.Part.TOP,
                  i % 2 == 0 ? planks(axis(side)) : treadway(axis(run)));
        }
        BoardBridgeFooting.prism(parts, beyond.at(-lane, 0).at(0), beyond.at(-lane, reach).at(0), beyond.at(lane, reach).at(0),
              beyond.at(lane, 0).at(0), -STRINGER, -.02f, BoardBridge.Part.STEEL, DARK);
        var steel = new BoardBridgeMembers(parts, BoardBridge.Part.STEEL, STEEL, 0);
        var kerb = new BoardBridgeMembers(parts, BoardBridge.Part.STRUCTURE, DARK, 0);
        var riband = new BoardBridgeMembers(parts, BoardBridge.Part.STRUCTURE, stripes(axis(run)), 0);
        for (int s = -1; span > 0 && s <= 1; s += 2) {
            var line = List.of(beyond.at(s * (lane + LINE), 0), beyond.at(s * (lane + LINE), span));
            panels(steel, line, edge.plane(), null);
            end(steel, line, true);
            double middle = s * (lane + RIBAND / 2), outer = s * (lane + EDGE / 2);
            kerb.chord(List.of(beyond.at(middle, 0), beyond.at(middle, span)), RIBAND / 2, new Section(RIBAND, RIBAND), edge.plane(), null);
            riband.chord(List.of(beyond.at(outer, span), beyond.at(outer, reach)), RIBAND / 2, new Section(EDGE, RIBAND), null, null);
        }
        int count = (int) Math.ceil(span / PANEL);
        for (int i = 0; i < count; i++) {
            double past = (i + .5) * span / count;
            transom(steel, new Point[] { beyond.at(-lane - LINE, past), beyond.at(lane + LINE, past) });
        }
        float scale = BoardGeometry.hexScale(), fall = (toe - top) / (float) (reach * run.dot(edge.inward()));
        var center = BoardGeometry.center(tile.coords(), 0);
        UnaryOperator<Vector3> place = p -> new Vector3(center.x + p.x * scale, center.y + p.y * scale, top + p.z * scale
              + fall * (float) new Point(p.x, p.y).sub(edge.middle()).dot(edge.inward()));
        for (var face : parts) {
            BoardBridge.triangle(faces, place.apply(face.a()), place.apply(face.b()), place.apply(face.c()), face.part(), face.finish());
        }
        if (span > 0) {
            // Timbers under the span's end where the bank lies below it.
            var seat = new ArrayList<Vector3>();
            float half = lane + LINE + 1, bottom = Float.POSITIVE_INFINITY;
            for (var corner : List.of(beyond.at(-half, span - 3), beyond.at(-half, span), beyond.at(half, span), beyond.at(half, span - 3))) {
                var p = place.apply(corner.at(-DEPTH));
                bottom = Math.min(bottom, BoardSurface.sampleHeight(ground, p.x, p.y, p.z));
                seat.add(p);
            }
            BoardBridgeFooting.support(faces, seat, bottom - .3f * scale, 0, planks(axis(side)));
        }
    }

    /** A point {@code past} the deck's hex edge, {@code offset} to the left of the middle of its lanes. */
    private interface Beyond { Point at(double offset, double past); }
}
