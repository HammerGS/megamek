/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

import org.megamek.render.math.Vector3;

/**
 * The underside of a built deck, in model px below its top: {@code crown} deep at its middle and towards a side nothing
 * carries, arching down to {@code springs} at each side's pier or bank (0: nothing carries that side). An arch springs
 * {@code seats} from its side's hex edge: at the face of its pier or abutment, or at the deck's inset where a ramp's solid
 * block carries that half.
 */
record BoardBridgeSoffit(float crown, List<Float> springs, List<Float> seats) {
    static final BoardBridgeSoffit FLAT = flat(BoardBridge.SLAB);
    /** The slab at mid span and the deepest springing of its arch, model px, and the share of the clearance either takes. */
    private static final float CROWN = 3.2f, DEEPEST = 11, SHARE = .6f;
    /** Where an arch springs from its side's edge: half a pier, or an abutment's thickness ({@link BoardBridgeFooting}). */
    static final float PIER = 3.6f, ABUTMENT = 8;
    /** Chords an arch is drawn with, from its springing to its crown. */
    private static final int ROWS = 6;

    /** A deck of one thickness, as steel carries it. */
    static BoardBridgeSoffit flat(float depth) {
        return new BoardBridgeSoffit(depth, Collections.nCopies(6, 0f), Collections.nCopies(6, 0f));
    }

    /** The arches of the tile's concrete deck, the same at a joint from both hexes. */
    static BoardBridgeSoffit of(BoardScene scene, BoardScene.Tile tile) {
        float top = BoardBridge.deckZ(tile), own = BoardGeometry.surfaceZ(tile);
        var springs = new ArrayList<Float>();
        var seats = new ArrayList<Float>();
        float crown = Math.min(CROWN, depth(top - own));
        for (int d = 0; d < 6; d++) {
            var next = scene.tile(tile.coords().translated(d));
            boolean pier = BoardBridgeFooting.pier(scene, tile, d);
            if (!pier && !BoardBridge.abutment(tile, next, d)) {
                springs.add(0f);
                seats.add(0f);
                continue;
            }
            float edge = BoardBridge.deckZ(BoardBridge.edgeElevation(tile, next, d));
            float spring = Math.min(DEEPEST, depth(edge - (pier ? Math.max(own, BoardGeometry.surfaceZ(next)) : own)));
            crown = Math.min(crown, spring);
            springs.add(spring);
            seats.add(pier ? PIER : edge == top ? ABUTMENT : reach(d) / 2);
        }
        return new BoardBridgeSoffit(crown, List.copyOf(springs), List.copyOf(seats));
    }

    private static float depth(float clearance) {
        return Math.max(BoardBridge.SLAB, SHARE * clearance / BoardGeometry.hexScale());
    }

    /** How deep the deck is at side {@code d}'s joint or bank, and at the most on that half of the hex. */
    float depth(int d) { return Math.max(crown, springs.get(d)); }

    /** How deep the deck is at a point. */
    float depth(Vector3 point) {
        float depth = crown;
        for (int d = 0; d < 6; d++) {
            if (arched(d)) { depth = Math.max(depth, depth(d, point)); }
        }
        return depth;
    }

    /** How deep side {@code d}'s own arch is at a point. */
    private float depth(int d, Vector3 point) {
        float t = Math.clamp((inside(d, point) - seats.get(d)) / (reach(d) - seats.get(d)), 0, 1);
        return crown + (springs.get(d) - crown) * (1 - t) * (1 - t);
    }

    private boolean arched(int d) { return springs.get(d) > crown; }

    /** Whether side {@code d}'s arch, and no deeper one, is the underside at a point: only there its chords shape it. */
    private boolean shows(int d, Vector3 point) { return depth(d, point) >= depth(point); }

    /** The points where the edge ab crosses the arches' chords, its ends among them. */
    List<Vector3> along(Vector3 a, Vector3 b) {
        var cuts = new TreeSet<Float>(List.of(0f, 1f));
        for (int d = 0; d < 6; d++) {
            if (!arched(d)) { continue; }
            float from = inside(d, a), to = inside(d, b);
            for (int row = 0; row <= ROWS; row++) {
                float t = (row(d, row) - from) / (to - from);
                if (t > 0 && t < 1 && shows(d, new Vector3(a).lerp(b, t))) { cuts.add(t); }
            }
        }
        var points = new ArrayList<Vector3>();
        for (float t : cuts) {
            var point = new Vector3(a).lerp(b, t);
            if (points.isEmpty() || point.dst2(points.getLast()) > 1e-6f) { points.add(point); }
            else if (t == 1) { points.set(points.size() - 1, point); }
        }
        return points;
    }

    /** A flat polygon cut along the arches' chords. */
    List<List<Vector3>> pieces(List<Vector3> polygon) {
        var pieces = List.of(polygon);
        for (int d = 0; d < 6; d++) {
            if (!arched(d)) { continue; }
            var edge = BoardBridgeMembers.edge(d);
            for (int row = 0; row <= ROWS; row++) {
                float at = row(d, row);
                if (!crosses(d, at, polygon)) { continue; }
                var on = edge.middle().add(edge.inward().scale(at)).at(0);
                var ahead = new Vector3(on).add(edge.along().at(0));
                var cut = new ArrayList<List<Vector3>>();
                for (var piece : pieces) {
                    if (!crosses(d, at, piece)) { cut.add(piece); continue; }
                    cut.add(BoardTacticalGeometry.clip(piece, on, ahead));
                    cut.add(BoardTacticalGeometry.clip(piece, ahead, on));
                }
                pieces = cut;
            }
        }
        return pieces;
    }

    /** Whether the line {@code at} inside side {@code d}'s edge cuts a polygon, not just along its own edge, where its arch shows. */
    private boolean crosses(int d, float at, List<Vector3> polygon) {
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (var point : polygon) {
            float side = inside(d, point) - at;
            low = Math.min(low, side);
            high = Math.max(high, side);
        }
        if (low > -.001f || high < .001f) { return false; }
        for (int i = 0; i < polygon.size(); i++) {
            Vector3 a = polygon.get(i), b = polygon.get((i + 1) % polygon.size());
            float from = inside(d, a) - at, to = inside(d, b) - at;
            if (from * to <= 0 && from != to && shows(d, new Vector3(a).lerp(b, from / (from - to)))) { return true; }
        }
        return false;
    }

    private float row(int d, int row) { return seats.get(d) + (reach(d) - seats.get(d)) * row / ROWS; }

    /** From side {@code d}'s hex edge to the deck's middle. */
    private static float reach(int d) { return (float) BoardBridgeMembers.edge(d).middle().length(); }

    /** How far a point lies inside side {@code d}'s hex edge. */
    private static float inside(int d, Vector3 point) {
        var edge = BoardBridgeMembers.edge(d);
        return (float) new BoardBridgeMembers.Point(point.x, point.y).sub(edge.middle()).dot(edge.inward());
    }
}
