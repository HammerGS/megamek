/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** The bridges units build in play ({@link BoardBridgeMilitary}). */
class BoardBridgeMilitaryTest {
    private static final Coords AT = BridgeScenes.START;

    @Test
    void everyPairOfExitsCarriesAnOpenDeckBetweenItsPanels() {
        for (int exits = 1; exits < 64; exits++) {
            if (Integer.bitCount(exits) != 2) { continue; }
            var tile = BridgeScenes.appearance(BridgeScenes.bridge(new Coords(0, 0), 0, 2, exits), military(false));
            var scene = new BoardScene(0, 1, 1, List.of(tile), List.of(), List.of(), -1, "", List.of());
            var deck = BoardBridge.shape(BoardScene.Surface.CONCRETE, 0,
                  BoardBridgeMesh.build(tile, BoardBridge.deck(scene, tile), TerrainLod.FULL));
            assertTrue(deck.facets().stream().noneMatch(face -> face.finish().equals(BoardBridge.Finish.CONCRETE)));
            var road = BoardRoad.clearance(tile.coords(), exits);
            // The ribands stand on the lanes' edge, their curves drawn within a fraction of a unit.
            var lanes = road.footprint(-.3f);
            int sampled = 0;
            for (float y = -35.7f; y < 36; y++) {
                for (float x = -35.7f; x < 36; x++) {
                    if (!lanes.contains(x, y) || !BoardGeometry.contains(tile.coords(),
                          x + BoardGeometry.centerX(tile.coords()), y + BoardGeometry.centerY(tile.coords()))) { continue; }
                    var down = new Ray(new Vector3(x, y, 30), new Vector3(0, 0, -1));
                    assertEquals(30, (float) Math.sqrt(deck.hit(down)), .001f, "Hole or steel on the lanes: " + exits + " at " + x + "," + y);
                    sampled++;
                }
            }
            assertTrue(sampled > 500);
            for (int d = 0; d < 6; d++) {
                if ((exits & 1 << d) == 0) { continue; }
                var edge = BoardBridgeMembers.edge(d);
                for (int side : new int[] { -1, 1 }) {
                    // The upper chord runs to the hex edge outside either lane, and the mouth between them is open.
                    var beside = edge.middle().add(edge.along().scale(side * 17)).add(edge.inward().scale(.2)).at(30);
                    assertTrue(deck.hit(new Ray(beside, new Vector3(0, 0, -1))) < 26 * 26, "Panel at exit " + d + " of " + exits);
                }
                var out = edge.inward().scale(-1).at(0);
                assertTrue(deck.hit(new Ray(edge.middle().add(edge.inward().scale(5)).at(1), out)) > 25, "Barrier across exit " + d);
            }
        }
    }

    @Test
    void aSpanOverOpenWaterRidesOnPontoonsClearOfItsBanks() {
        var scene = BridgeScenes.typed(BridgeScenes.span(3, true, 0, Set.of()), HexAppearance.MILITARY);
        assertEquals(4, pontoons(scene, AT.translated(3)), "Between two decks");
        assertEquals(3, pontoons(scene, AT), "The one nearest the bank would lie on its slope");
        var hull = keels(scene, AT).stream().flatMap(face -> List.of(face.a(), face.b(), face.c()).stream())
              .mapToDouble(p -> (p.y - BoardGeometry.centerY(AT)) / BoardGeometry.hexScale()).max().orElseThrow();
        assertTrue(hull < 36 - 11, "No hull in the bank's step: " + hull);
        assertEquals(2, pontoons(BridgeScenes.typed(BridgeScenes.span(3, true, 1, Set.of()), HexAppearance.MILITARY), AT),
              "A level up, one tower on two hulls carries each hex");
        assertEquals(0, pontoons(BridgeScenes.typed(BridgeScenes.span(3, true, 2, Set.of()), HexAppearance.MILITARY), AT), "Higher it spans the gap");
        assertEquals(0, pontoons(BridgeScenes.typed(BridgeScenes.span(3, false, 1, Set.of()), HexAppearance.MILITARY), AT), "Dry ground");
        assertEquals(0, pontoons(BridgeScenes.typed(BridgeScenes.span(3, true, 0, Set.of()), HexAppearance.BUILT_BRIDGE), AT), "A permanent bridge");
    }

    @Test
    void theHullsLieOnTheWaterUnderARisingDeck() {
        var scene = BridgeScenes.typed(BridgeScenes.span(3, true, 0, Set.of()), HexAppearance.MILITARY);
        var at = AT.translated(3);
        scene = BoardScenes.replace(scene, BridgeScenes.appearance(BridgeScenes.deckTile(at.translated(3), 9, true, 1), military(false)));
        var tile = scene.tile(at);
        assertTrue(BoardBridge.deck(scene, tile).sloped());
        assertEquals(3, pontoons(scene, at), "Room for one only under the rising half");
        float keel = BoardGeometry.surfaceZ(tile) - 2.2f * BoardGeometry.hexScale();
        for (var face : keels(scene, at)) {
            for (var corner : List.of(face.a(), face.b(), face.c())) { assertEquals(keel, corner.z, .01f); }
        }
    }

    @Test
    void theSpanRunsOnToFirmGroundOverABankThatKeepsItsOwnSlope() {
        for (boolean roads : new boolean[] { true, false }) {
            var military = banked(roads, HexAppearance.MILITARY);
            var tile = military.tile(BoardScenes.CENTER);
            var surfaces = new HashMap<Coords, BoardSurface>();
            var footing = BoardBridgeFooting.build(military, tile, TerrainLod.FULL, surfaces);
            var deck = BoardBridge.deck(military, tile);
            var shape = footing.withDeck(military, tile, deck, TerrainLod.FULL, surfaces);
            float scale = BoardGeometry.hexScale();
            for (int d : new int[] { 0, 3 }) {
                assertTrue(BoardBridge.overhangs(tile, military.neighbor(tile, d), d));
                assertEquals(1 << d, deck.joints() & 1 << d, "The panels run on past the edge");
                var bank = military.neighbor(tile, d);
                var ground = surfaces.get(bank.coords()).foundation();
                var gate = BoardGeometry.center(tile.coords(), 0).lerp(BoardGeometry.center(bank.coords(), 0), .5f);
                var along = BoardGeometry.center(bank.coords(), 0).sub(gate).nor();
                float reach = footing.lengths().get(d) * scale;
                // An unbroken surface from the deck to the ground, never below it.
                for (float at = .5f; at < reach - .5f; at += .5f) {
                    var point = new Vector3(gate).mulAdd(along, at);
                    float top = BoardBridge.top(shape, point.x, point.y);
                    assertTrue(Float.isFinite(top), "The landing reaches from the deck to its toe: " + at);
                    assertTrue(top > BoardSurface.sampleHeight(ground, point.x, point.y, Float.NEGATIVE_INFINITY),
                          "The ground stands above the landing: " + at);
                }
                var toe = new Vector3(gate).mulAdd(along, reach - .01f);
                assertEquals(BoardSurface.sampleHeight(ground, toe.x, toe.y, Float.NaN), BoardBridge.top(shape, toe.x, toe.y), scale,
                      "The ramp ends on the ground");
                if (!roads) { continue; }
                // The permanent bridge's road brings the bank's step out to it; under the military one it falls away.
                var permanent = banked(true, HexAppearance.BUILT_BRIDGE);
                var brought = new BoardSurface(permanent, permanent.neighbor(permanent.tile(BoardScenes.CENTER), d)).foundation();
                var rim = new Vector3(gate).mulAdd(along, 1.5f * scale);
                float level = BoardGeometry.groundZ(bank);
                assertEquals(level, BoardSurface.sampleHeight(brought, rim.x, rim.y, Float.NaN), .1f);
                assertTrue(BoardSurface.sampleHeight(ground, rim.x, rim.y, Float.NEGATIVE_INFINITY) < level - scale);
            }
        }
    }

    @Test
    void aSectionRebuiltBetweenAPermanentBridgesPiersStandsOnThem() {
        var scene = BridgeScenes.typed(BridgeScenes.span(3, false, 2, Set.of(0, 1, 2)), HexAppearance.PILLARS);
        var at = AT.translated(3);
        scene = BoardScenes.replace(scene, BridgeScenes.appearance(scene.tile(at), military(true)));
        var tile = scene.tile(at);
        assertEquals(0, BoardBridge.deck(scene, tile).joints(), "A seam where the designs meet");
        var piers = BridgeScenes.piers(scene, at);
        assertFalse(piers.isEmpty());
        float under = BoardBridge.deckZ(tile) - BoardBridgeMilitary.DEPTH * BoardGeometry.hexScale();
        assertEquals(under, piers.stream().flatMap(face -> List.of(face.a(), face.b(), face.c()).stream())
              .mapToDouble(p -> p.z).max().orElseThrow(), BoardGeometry.hexScale(), "The caps carry the transoms");
    }

    private static Map<String, HexAppearance> military(boolean piers) {
        return Map.of("bridge", piers ? HexAppearance.MILITARY_PILLARS : HexAppearance.MILITARY);
    }

    /** A one-hex gap three levels deep between grass banks at deck level, with a paved road up to it or none. */
    private static BoardScene banked(boolean roads, HexAppearance type) {
        return BoardScenes.scene(at -> {
            if (at.equals(BoardScenes.CENTER)) {
                return BridgeScenes.appearance(BridgeScenes.bridge(at, 0, 3, 9), Map.of("bridge", type));
            }
            boolean bank = at.getX() == BoardScenes.CENTER.getX(), gap = at.getY() == BoardScenes.CENTER.getY();
            return BoardScenes.tile(at, bank && roads ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE, bank && roads ? 9 : 0,
                  gap ? 0 : 3, BoardScene.Surface.GRASS);
        });
    }

    /** The undersides of the hulls below the water at {@code at}, in world units. */
    private static List<BoardBridge.Facet> keels(BoardScene scene, Coords at) {
        var tile = scene.tile(at);
        var deck = BoardBridge.deck(scene, tile);
        if (deck.water() == 0) { return List.of(); }
        var shape = BoardBridgeSlope.build(tile, deck, BoardBridgeFooting.build(scene, tile, TerrainLod.FULL, new HashMap<>()), TerrainLod.FULL);
        float water = BoardGeometry.surfaceZ(tile) - BoardGeometry.hexScale();
        return shape.facets().stream().filter(face -> face.normal().z < -.9f
              && face.a().z < water && face.b().z < water && face.c().z < water).toList();
    }

    /** The hulls under the deck at {@code at}, told apart along its north-south course. */
    private static int pontoons(BoardScene scene, Coords at) {
        var course = keels(scene, at).stream().mapToDouble(face -> (face.a().y + face.b().y + face.c().y) / 3).sorted().toArray();
        int count = course.length == 0 ? 0 : 1;
        for (int i = 1; i < course.length; i++) {
            if (course[i] - course[i - 1] > 5 * BoardGeometry.hexScale()) { count++; }
        }
        return count;
    }
}
