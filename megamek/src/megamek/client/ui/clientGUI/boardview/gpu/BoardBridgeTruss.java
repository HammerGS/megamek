/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Edge;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Plane;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Point;
import megamek.client.ui.clientGUI.boardview.gpu.BoardBridgeMembers.Section;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/** Pony-truss members derived from the same live carriageway as the deck, in local board-model units. */
final class BoardBridgeTruss {
    private static final List<RigidGlb.ColourSlot.Preset> PAINTS = List.of(
          new RigidGlb.ColourSlot.Preset("Oxide red", "#732417"),
          new RigidGlb.ColourSlot.Preset("Red", "#a6140a"),
          new RigidGlb.ColourSlot.Preset("Orange", "#d1611a"),
          new RigidGlb.ColourSlot.Preset("Yellow", "#dba31f"),
          new RigidGlb.ColourSlot.Preset("Green", "#2e5233"),
          new RigidGlb.ColourSlot.Preset("Olive", "#4c5730"),
          new RigidGlb.ColourSlot.Preset("Blue", "#24407a"),
          new RigidGlb.ColourSlot.Preset("Grey", "#808585"),
          new RigidGlb.ColourSlot.Preset("Gunmetal", "#3d454c"),
          new RigidGlb.ColourSlot.Preset("Silver", "#b8bab8"),
          new RigidGlb.ColourSlot.Preset("Cream", "#d6ccab"),
          new RigidGlb.ColourSlot.Preset("Black", "#212124"));
    /** The runtime steel and editor swatches share the same Body slot and default paint. */
    static final RigidGlb.ColourSlot BODY = new RigidGlb.ColourSlot("Body", PAINTS.getFirst().colour(), PAINTS);
    private static final float BOTTOM = -2, BAND = 1.2f, TOP = 12.5f, FOOT = .8f;
    private static final double OFFSET = BoardBridge.SHOULDER / 2, PANEL = 12, SEAT = .7;
    private static final Section TOP_CHORD = new Section(1.5f, 1.3f), END_POST = new Section(1.4f, 1.3f),
          VERTICAL = new Section(1.1f, .8f), DIAGONAL = new Section(1, .7f);

    private BoardBridgeTruss() { }

    static Area append(List<BoardBridge.Facet> faces, Area carriageway, Area kerbs, BoardBridge.Deck bridge) {
        String replacement = bridge.colours().slot(0);
        // Authored Body vertices were uniformly coloured: this is the same linear replacement as RigidGlb.recolour.
        var steelwork = BoardBridge.Finish.steel(
              GpuColor.linear(Color.valueOf(replacement == null ? BODY.colour() : replacement)));
        Area steel = new Area(), concrete = new Area();
        for (var contour : BoardBridgeMesh.contours(kerbs)) {
            Area loop = new Area(BoardBridgeMembers.path(contour));
            if (contour.stream().anyMatch(p -> BoardBridgeMembers.exit(new Point(p.x, p.y), bridge.exits()) >= 0)) {
                steel.exclusiveOr(loop);
            } else {
                concrete.exclusiveOr(loop);
            }
        }
        BoardBridgeMesh.cap(faces, steel, BAND, true, BoardBridge.Part.STEEL, steelwork);
        BoardBridgeMesh.cap(faces, steel, BOTTOM, false, BoardBridge.Part.STEEL, steelwork);
        BoardBridgeMesh.walls(faces, steel, BOTTOM, BAND, BoardBridge.Part.STEEL, steelwork);
        BoardBridgeMesh.cap(faces, concrete, BoardBridgeMesh.PARAPET, true, BoardBridge.Part.STRUCTURE, null);
        BoardBridgeMesh.walls(faces, concrete, 0, BoardBridgeMesh.PARAPET, BoardBridge.Part.STRUCTURE, null);
        var builder = new BoardBridgeMembers(faces, BoardBridge.Part.STEEL, steelwork, bridge.exits());
        for (var chain : BoardBridgeMembers.kerbs(carriageway, OFFSET, bridge.exits(), BoardBridgeMembers.EXACT)) {
            truss(builder, chain.points(), chain.first(), chain.last(), bridge.joints());
        }
        return steel;
    }

    /**
     * Warren panels keep even parity across a joint; their nodes do not simplify the upper chord's contour. A run of
     * sharp points joined by short segments (a rounded join) is one corner; corners a real edge apart, such as the two
     * of a dead end, each take a node.
     */
    private static List<Point> nodes(List<Point> line) {
        double[] along = BoardBridgeMembers.along(line);
        boolean[] sharp = new boolean[line.size()];
        boolean[] corner = new boolean[line.size()];
        List<Integer> turns = new ArrayList<>();
        for (int i = 1; i + 1 < line.size(); i++) {
            Point before = line.get(i).sub(line.get(i - 1)).unit(), after = line.get(i + 1).sub(line.get(i)).unit();
            double turn = Math.toDegrees(Math.acos(Math.clamp(before.dot(after), -1, 1)));
            corner[i] = turn > 30;
            sharp[i] = turn > 30 || turn / ((along[i + 1] - along[i - 1]) / 2) > 4;
            if (BoardBridgeMembers.distance(line.get(i), line.get(i - 1), line.get(i + 1)) > .0001) { turns.add(i); }
        }
        List<Double> stops = new ArrayList<>();
        List<Double> hardStops = new ArrayList<>();
        stops.add(0.0);
        for (int i = 1; i + 1 < line.size(); i++) {
            if (!sharp[i]) { continue; }
            int end = i;
            while (end + 2 < line.size() && sharp[end + 1] && along[end + 1] - along[end] < PANEL / 2) { end++; }
            double middle = (along[i] + along[end]) / 2;
            int selected = i;
            for (int j = i + 1; j <= end; j++) {
                if (Math.abs(along[j] - middle) < Math.abs(along[selected] - middle)) { selected = j; }
            }
            stops.add(along[selected]);
            for (int j = i; j <= end; j++) {
                if (corner[j]) { hardStops.add(along[selected]); break; }
            }
            i = end;
        }
        stops.add(along[along.length - 1]);
        int[] panels = new int[stops.size() - 1];
        int count = 0, longest = 0;
        for (int i = 0; i < panels.length; i++) {
            panels[i] = Math.max(1, (int) Math.rint((stops.get(i + 1) - stops.get(i)) / PANEL));
            count += panels[i];
            if ((stops.get(i + 1) - stops.get(i)) / panels[i]
                  > (stops.get(longest + 1) - stops.get(longest)) / panels[longest]) { longest = i; }
        }
        if (count % 2 != 0) { panels[longest]++; }
        List<Double> positions = new ArrayList<>();
        positions.add(0.0);
        for (int i = 0; i < panels.length; i++) {
            for (int k = 1; k <= panels[i]; k++) {
                positions.add(stops.get(i) + (stops.get(i + 1) - stops.get(i)) * k / panels[i]);
            }
        }
        if (!turns.isEmpty()) {
            double first = along[turns.getFirst()] - SEAT, last = along[turns.getLast()] + SEAT;
            if (first > 0 && first < last && last < along[along.length - 1] && positions.size() == 3) {
                positions = new ArrayList<>(List.of(0.0, first, (first + last) / 2, last, along[along.length - 1]));
            } else if (first > 0 && first < last && last < along[along.length - 1]) {
                positions.set(1, Math.min(positions.get(1), first));
                positions.set(positions.size() - 2, Math.max(positions.get(positions.size() - 2), last));
            }
        }
        // Curvature changes a member's course, not the spacing of full-height structural posts. Tapered deck
        // envelopes can contain many nearby turns; placing a post at each one turns an open truss into a wall.
        double spacing = Math.min(PANEL / 4, along[along.length - 1] / 4);
        for (int i = 1; i + 1 < positions.size();) {
            double position = positions.get(i);
            boolean cornerNode = hardStops.stream().anyMatch(stop -> Math.abs(stop - position) < 1e-6);
            if (!cornerNode && (position - positions.get(i - 1) < spacing
                  || positions.get(i + 1) - position < spacing)) { positions.remove(i); }
            else { i++; }
        }
        if (positions.size() % 2 == 0) {
            int widest = 1;
            for (int i = 2; i < positions.size(); i++) {
                if (positions.get(i) - positions.get(i - 1) > positions.get(widest) - positions.get(widest - 1)) {
                    widest = i;
                }
            }
            positions.add(widest, (positions.get(widest - 1) + positions.get(widest)) / 2);
        }
        return positions.stream().map(position -> BoardBridgeMembers.at(line, along, position)).toList();
    }

    private static int segment(List<Point> line, Point point) {
        int result = 0;
        for (int i = 1; i + 1 < line.size(); i++) {
            if (BoardBridgeMembers.distance(point, line.get(i), line.get(i + 1))
                  < BoardBridgeMembers.distance(point, line.get(result), line.get(result + 1))) { result = i; }
        }
        return result;
    }

    /** A brace follows the same outside contour as the chord, with its height changing between structural nodes. */
    private static void brace(BoardBridgeMembers builder, List<Point> line, double[] along, double start, double end,
          float first, float last, Section section) {
        if (end < start) {
            brace(builder, line, along, end, start, last, first, section);
            return;
        }
        List<Vector3> course = new ArrayList<>();
        course.add(BoardBridgeMembers.at(line, along, start).at(first));
        for (int i = 1; i + 1 < line.size(); i++) {
            if (along[i] > start && along[i] < end) {
                course.add(line.get(i).at(first + (last - first) * (float) ((along[i] - start) / (end - start))));
            }
        }
        course.add(BoardBridgeMembers.at(line, along, end).at(last));
        for (int i = 0; i + 1 < course.size(); i++) {
            Vector3 a = course.get(i), b = course.get(i + 1);
            Plane before = i == 0 ? null : braceJoin(course, i);
            Plane after = i + 2 == course.size() ? null : braceJoin(course, i + 1);
            builder.member(a, b, BoardBridgeMembers.across(new Vector3(b).sub(a)), section, false, false, before, after);
        }
    }

    private static Plane braceJoin(List<Vector3> course, int index) {
        Vector3 point = course.get(index);
        Vector3 normal = new Vector3(point).sub(course.get(index - 1)).nor()
              .add(new Vector3(course.get(index + 1)).sub(point).nor()).nor();
        return new Plane(point, normal);
    }

    private static void truss(BoardBridgeMembers builder, List<Point> line, int first, int last, int joints) {
        List<Point> points = nodes(line);
        int n = points.size() - 1;
        float centre = TOP - TOP_CHORD.depth() / 2, high = TOP - TOP_CHORD.depth();
        double[] along = BoardBridgeMembers.along(line);
        double[] stations = new double[points.size()];
        for (int i = 0; i < points.size(); i++) {
            int segment = segment(line, points.get(i));
            stations[i] = along[segment] + points.get(i).sub(line.get(segment)).length();
        }
        int startSegment = segment(line, points.get(1)), endSegment = segment(line, points.get(n - 1));
        double startAlong = (joints & (1 << first)) != 0 ? 0
              : Math.max(0, along[startSegment] + points.get(1).sub(line.get(startSegment)).length() - SEAT);
        double endAlong = (joints & (1 << last)) != 0 ? along[along.length - 1]
              : Math.min(along[along.length - 1], along[endSegment]
                    + points.get(n - 1).sub(line.get(endSegment)).length() + SEAT);
        List<Point> chord = new ArrayList<>();
        chord.add(BoardBridgeMembers.at(line, along, startAlong));
        for (int i = 1; i + 1 < line.size(); i++) {
            if (along[i] > startAlong && along[i] < endAlong) { chord.add(line.get(i)); }
        }
        chord.add(BoardBridgeMembers.at(line, along, endAlong));
        chord = BoardBridgeMembers.clean(chord, BoardBridgeMembers.EXACT);
        builder.chord(chord, centre, TOP_CHORD, startAlong == 0 ? BoardBridgeMembers.edge(first).plane() : null,
              endAlong == along[along.length - 1] ? BoardBridgeMembers.edge(last).plane() : null);
        for (int i = 1; i < n; i++) {
            Point tangent = points.get(i + 1).sub(points.get(i - 1)).unit();
            builder.vertical(points.get(i), tangent, VERTICAL, BAND, high, false);
        }
        for (int i = 1; i < n - 1; i++) {
            brace(builder, line, along, stations[i], stations[i + 1], i % 2 == 0 ? FOOT : centre,
                  i % 2 == 0 ? centre : FOOT, DIAGONAL);
        }
        for (int end : new int[] { 0, n }) {
            int inner = end == 0 ? 1 : n - 1, direction = end == 0 ? first : last;
            Point point = points.get(end), approach = points.get(inner).sub(point).unit();
            Edge edge = BoardBridgeMembers.edge(direction);
            double setback = 1 / approach.dot(edge.inward());
            if ((joints & (1 << direction)) != 0) {
                List<Point> half = new ArrayList<>();
                half.add(point.add(edge.along().scale(-VERTICAL.width() / 2)));
                half.add(point.add(edge.along().scale(VERTICAL.width() / 2)));
                half.add(half.get(1).add(edge.inward().scale(VERTICAL.depth() / 2)));
                half.add(half.getFirst().add(edge.inward().scale(VERTICAL.depth() / 2)));
                builder.verticalRing(half, point.add(edge.inward().scale(VERTICAL.depth() / 4)), BAND, high, false);
                brace(builder, line, along, stations[end] + (end == 0 ? .7 : -.7) * setback,
                      stations[inner], FOOT, centre, DIAGONAL);
            } else {
                brace(builder, line, along, stations[end] + (end == 0 ? .9 : -.9) * setback,
                      stations[inner], .3f, centre, END_POST);
            }
        }
    }
}
