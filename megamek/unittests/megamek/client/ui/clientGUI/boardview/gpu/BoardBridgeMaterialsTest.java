/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class BoardBridgeMaterialsTest {
    @ParameterizedTest
    @EnumSource(value = BoardRoad.Kind.class, names = { "NONE", "PAVED" })
    void approachAsphaltStopsAtTheConcreteLandingOfARoundabout(BoardRoad.Kind deck) {
        var at = BoardScenes.CENTER;
        var scene = BoardScenes.scene(c -> {
            if (c.equals(at)) {
                var bridge = BridgeScenes.bridge(at, -2, 2, 63);
                return deck == BoardRoad.Kind.NONE ? bridge : BridgeScenes.withDeckRoad(bridge, deck, 63);
            }
            if (c.distance(at) != 1) {
                return BoardScenes.tile(c, BoardRoad.Kind.NONE, 0, 0, BoardScene.Surface.GRASS);
            }
            int axis = at.direction(c) % 3;
            var approach = deck == BoardRoad.Kind.NONE ? BoardRoad.Kind.ALLEY : deck;
            return BoardScenes.tile(c, approach, 9 << axis, 0, BoardScene.Surface.GRASS);
        });
        var banks = at.allAdjacent();
        var side = TerrainRoutes.RouteSide.of(scene, banks, TerrainLod.FULL, TerrainSettings.capture(), false);
        var center = BoardGeometry.center(at, 0);
        for (var bank : banks) {
            var asphalt = TerrainRoutes.coats(side, bank).stream()
                  .filter(p -> p.source().coords().equals(bank) && p.patch().texture().equals("roads/asphalt")
                        && p.patch().fade().wheels()).findFirst().orElseThrow();
            var gate = new Vector3(center).sub(BoardGeometry.center(bank, 0)).scl(.5f / BoardGeometry.hexScale());
            var along = new Vector3(gate).nor();
            var across = new Vector3(-along.y, along.x, 0);
            for (float lane : new float[] { -7, 0, 7 }) {
                var edge = new Vector3(gate).mulAdd(across, lane);
                var approach = new Vector3(edge).mulAdd(along, -24);
                assertTrue(BoardScenes.maskAlpha(asphalt.mask(), approach.x, approach.y) > .9f);
                for (float distance : new float[] { -1, 6 }) {
                    var point = new Vector3(edge).mulAdd(along, distance);
                    assertEquals(0, BoardScenes.maskAlpha(asphalt.mask(), point.x, point.y),
                          "Bank " + bank + " paints over the concrete at " + point);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = BoardRoad.Kind.class, names = { "PAVED", "ALLEY", "DIRT", "GRAVEL" })
    void matchingApproachesContinueTheirMaterialAndMarkingsAcrossTheDeck(BoardRoad.Kind kind) {
        for (int x : new int[] { 3, 4 }) {
            var at = new Coords(x, 4);
            for (int d = 0; d < 6; d++) {
                var scene = BridgeScenes.straight(at, d, 1, kind, kind, kind);
                var tile = scene.tile(at);
                var deck = BoardBridge.deck(scene, tile);
                assertEquals(kind, deck.kind());
                var road = deck.road(at);
                assertTrue(road.joins().isEmpty());
                var patches = GpuRoads.deckPatches(tile, deck, road);
                if (!BoardRoad.paved(kind)) {
                    assertFalse(deck.paved(), "The concrete slab remains visible beside the track");
                    var bank = scene.tile(at.translated(d));
                    var approach = GpuRoads.patches(bank, BoardRoad.of(scene, bank)).getFirst();
                    var track = patches.getFirst();
                    if (kind == BoardRoad.Kind.DIRT) {
                        assertEquals(-5, GpuRoads.finish(approach));
                        assertEquals(0, GpuRoads.finish(track), "The concrete carries a thin transfer of soil");
                        var along = BoardGeometry.center(bank.coords(), 0).sub(BoardGeometry.center(at, 0)).nor();
                        var across = new Vector3(-along.y, along.x, 0);
                        for (int side : new int[] { -1, 1 }) {
                            float min = 1, max = 0;
                            for (float step = -30; step <= 30; step += .25f) {
                                var p = new Vector3(along).scl(step).mulAdd(across, side * BoardRoad.RUT_OFFSET);
                                float alpha = GpuRoads.coverage(road, track, p.x, p.y);
                                min = Math.min(min, alpha);
                                max = Math.max(max, alpha);
                                p.mulAdd(across, side * BoardRoad.RUT_REACH);
                                assertEquals(0, GpuRoads.coverage(road, track, p.x, p.y));
                            }
                            assertTrue(max - min > .25f, "Tread impressions must break up along each wheel path");
                        }
                    } else {
                        assertEquals(GpuRoads.finish(approach), GpuRoads.finish(track));
                    }
                }
                assertEquals(kind == BoardRoad.Kind.PAVED, patches.stream()
                      .anyMatch(p -> p.texture().equals(GpuRoads.MARKINGS) && !p.shape().isEmpty()));
                assertTrue(patches.stream().filter(p -> !p.shape().isEmpty()).allMatch(p ->
                      p.texture().equals(GpuRoads.texture(kind)) || p.texture().equals(GpuRoads.MARKINGS)));
                assertFalse(patches.stream().anyMatch(p -> p.fade() != null && p.fade().outer() > 0),
                      "Decks must not grow loose shoulders outside their rails");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = BoardRoad.Kind.class, names = { "DIRT", "GRAVEL" })
    void pavementMeetsConcreteAtFullWidthAndPicksUpLooseMaterialFromTheDeck(BoardRoad.Kind kind) {
        var at = BoardScenes.CENTER;
        for (int d = 0; d < 6; d++) {
            var scene = BridgeScenes.straight(at, d, 1, BoardRoad.Kind.ALLEY, BoardRoad.Kind.PAVED, kind);
            var tile = scene.tile(at);
            var deck = BoardBridge.deck(scene, tile);
            var footing = BoardBridgeFooting.build(scene, tile, TerrainLod.FULL, new HashMap<>());
            var deckPatches = GpuRoads.deckPatches(tile, deck, footing.road(deck, at), footing);
            assertFalse(deckPatches.stream().anyMatch(p -> p.texture().equals("roads/asphalt") && !p.shape().isEmpty()),
                  "No strip of approach asphalt may run onto a loose deck");
            for (int side : new int[] { d, (d + 3) % 6 }) {
                var bank = scene.tile(at.translated(side));
                var road = BoardRoad.of(scene, bank);
                var patches = GpuRoads.patches(scene, bank, road, road);
                GpuRoads.clipBridges(scene, bank, patches, ignored -> footing);
                var asphalt = patches.stream().filter(p -> p.texture().equals("roads/asphalt") && p.fade().wheels())
                      .findFirst().orElseThrow();
                var gate = BoardGeometry.center(at, 0).sub(BoardGeometry.center(bank.coords(), 0))
                      .scl(.5f / BoardGeometry.hexScale());
                var along = new Vector3(gate).nor();
                var across = new Vector3(-along.y, along.x, 0);
                var edge = gate.mulAdd(along, -footing.lengths().get(side));
                float outer = bank.road().halfWidth - 1;
                for (float lane : new float[] { -outer, 0, outer }) {
                    var p = new Vector3(edge).mulAdd(across, lane).mulAdd(along, -1);
                    assertTrue(asphalt.shape().contains(p.x, p.y), "The asphalt stays full width up to the landing");
                    p.mulAdd(along, 2);
                    assertFalse(asphalt.shape().contains(p.x, p.y), "The landing belongs to the deck");
                }
                var deposits = kind == BoardRoad.Kind.DIRT ? List.of("roads/dirt", "roads/gravel") : List.of("roads/gravel");
                for (String material : deposits) {
                    var deposit = patches.stream().filter(p -> p.texture().equals(material) && p.fade().join() != null)
                          .findFirst().orElseThrow();
                    var near = new Vector3(edge).mulAdd(across, BoardRoad.RUT_OFFSET).mulAdd(along, -1);
                    var far = new Vector3(near).mulAdd(along, -BoardRoad.JOIN_REACH);
                    assertTrue(deposit.shape().contains(near.x, near.y), material + " must overlap the pavement");
                    assertTrue(GpuRoads.coverage(road, deposit, near.x, near.y) > .01f);
                    var shoulder = new Vector3(edge).mulAdd(across, outer).mulAdd(along, -1);
                    assertFalse(deposit.shape().contains(shoulder.x, shoulder.y), "No dust across the outer pavement");
                    assertFalse(deposit.shape().contains(far.x, far.y), material + " must wear out along the approach");
                }
            }
        }
    }

    @Test
    void mixedApproachesMeetAtTheDeckEdgeAndLeaveConcreteBesideLooseTracks() {
        for (var pair : List.of(List.of(BoardRoad.Kind.PAVED, BoardRoad.Kind.DIRT),
              List.of(BoardRoad.Kind.PAVED, BoardRoad.Kind.GRAVEL), List.of(BoardRoad.Kind.ALLEY, BoardRoad.Kind.DIRT),
              List.of(BoardRoad.Kind.ALLEY, BoardRoad.Kind.GRAVEL), List.of(BoardRoad.Kind.GRAVEL, BoardRoad.Kind.DIRT),
              List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL))) {
            for (int x : new int[] { 3, 4 }) {
                var at = new Coords(x, 4);
                for (int d = 0; d < 6; d++) {
                    var scene = BridgeScenes.straight(at, d, 1, pair.getFirst(), pair.getLast(), pair.getFirst());
                    var tile = scene.tile(at);
                    var next = scene.tile(at.translated(d));
                    var deck = BoardBridge.deck(scene, tile);
                    assertEquals(pair.getFirst(), deck.kind());
                    var bridgeRoad = deck.road(at);
                    var groundRoad = BoardRoad.of(scene, next);
                    assertEquals(1, bridgeRoad.joins().size());
                    assertEquals(1, groundRoad.joins().size());
                    var deckPatches = GpuRoads.deckPatches(tile, deck, bridgeRoad);
                    var a = deckPatches.stream()
                          .filter(p -> !p.shape().isEmpty() && p.fade() != null && p.fade().join() != null)
                          .filter(p -> p.fade().deposit() != GpuRoads.Deposit.PRINTS)
                          .findFirst().orElseThrow();
                    var b = GpuRoads.patches(next, groundRoad).stream()
                          .filter(p -> !p.shape().isEmpty() && p.fade() != null && p.fade().join() != null)
                          .filter(p -> p.fade().deposit() != GpuRoads.Deposit.PRINTS)
                          .findFirst().orElseThrow();
                    assertEquals(a.texture(), b.texture(), "Both halves must use the same material over the same base");
                    var gate = BoardGeometry.center(next.coords(), 0).sub(BoardGeometry.center(at, 0)).scl(.5f);
                    var across = new Vector3(-gate.y, gate.x, 0).nor();
                    if (!BoardRoad.paved(deck.kind())) {
                        var inside = new Vector3(gate).scl(.85f / BoardGeometry.hexScale());
                        assertTrue(a.shape().contains(inside.x, inside.y));
                        var prints = deckPatches.stream().filter(p -> p.texture().equals("roads/dirt")
                              && p.fade().deposit() == GpuRoads.Deposit.PRINTS).findFirst().orElseThrow();
                        assertTrue(prints.lift() > a.lift(), "The tyres leave soil on top of the gravel");
                        var wheel = new Vector3(inside).mulAdd(across, BoardRoad.RUT_OFFSET);
                        assertTrue(prints.shape().contains(wheel.x, wheel.y));
                        assertTrue(GpuRoads.coverage(bridgeRoad, prints, wheel.x, wheel.y) > .01f);
                        for (float offset : new float[] { -13.5f, 13.5f }) {
                            var shoulder = new Vector3(inside).mulAdd(across, offset);
                            assertFalse(a.shape().contains(shoulder.x, shoulder.y),
                                  "The material change stays inside the track");
                        }
                    }
                    for (float offset : new float[] { -6, 0, 6 }) {
                        var p = new Vector3(gate).mulAdd(across, offset);
                        var q = new Vector3(gate).scl(-1).mulAdd(across, offset);
                        assertEquals(.5f, GpuRoads.materialCoverage(a, p.x, p.y), .001f);
                        assertEquals(GpuRoads.materialCoverage(a, p.x, p.y),
                              GpuRoads.materialCoverage(b, q.x, q.y), .001f);
                    }
                }
            }
        }
    }

    @Test
    void pavedApproachesKeepMarkingsWhenTheOtherApproachIsAnAlley() {
        var at = new Coords(4, 4);
        for (int d = 0; d < 6; d++) {
            var scene = BridgeScenes.straight(at, d, 1, BoardRoad.Kind.PAVED, BoardRoad.Kind.ALLEY, BoardRoad.Kind.PAVED);
            var tile = scene.tile(at);
            var deck = BoardBridge.deck(scene, tile);
            assertEquals(BoardRoad.Kind.PAVED, deck.kind());
            assertTrue(GpuRoads.deckPatches(tile, deck, deck.road(at)).stream()
                  .anyMatch(p -> p.texture().equals(GpuRoads.MARKINGS) && !p.shape().isEmpty()));
        }
    }

    @Test
    void dirtOnANaturalArchKeepsItsLooseMarginsAndWornTerminal() {
        var at = new Coords(4, 4);
        var scene = BridgeScenes.typed(BridgeScenes.straight(at, 0, 1, BoardRoad.Kind.NONE,
              BoardRoad.Kind.NONE, BoardRoad.Kind.NONE), HexAppearance.NATURAL_BRIDGE);
        scene = BoardScenes.replace(scene, BridgeScenes.withDeckRoad(scene.tile(at), BoardRoad.Kind.DIRT, 1));
        var deck = BoardBridge.deck(scene, scene.tile(at));
        var patches = GpuRoads.deckPatches(scene.tile(at), deck, deck.road(at));
        assertTrue(patches.stream().anyMatch(patch -> !patch.shape().isEmpty() && GpuRoadMaterial.attribute(patch).value == -5),
              "A rock arch has ground-like loose shoulders");
        assertTrue(patches.stream().anyMatch(patch -> !patch.shape().isEmpty() && patch.fade() != null
              && patch.fade().end() > 0), "A dirt road ending on the arch must wear out rather than stop square");
    }

    @Test
    void groundAndDeckRoadPaintUseTheirOwnAppearanceWithoutRepaintingOtherCoats() {
        var at = new Coords(4, 4);
        var tile = BridgeScenes.appearance(BoardScenes.tile(at, BoardRoad.Kind.PAVED, 9,
              0, BoardScene.Surface.GRASS), Map.of("road", new HexAppearance(null, null, "gravel", null),
                    "bridgeRoad", new HexAppearance(null, null, "dirt", null)));
        tile = BridgeScenes.withDeckRoad(tile, BoardRoad.Kind.PAVED, 9);
        assertEquals("gravel", GpuRoads.material(tile, false, "roads/asphalt"));
        assertEquals("dirt", GpuRoads.material(tile, true, "roads/asphalt"));
        assertEquals("gravel", GpuRoads.material(tile, true, "roads/gravel"), "Transition and shoulder coats stay distinct");
        assertEquals("markings", GpuRoads.material(tile, true, GpuRoads.MARKINGS), "Markings retain their own material");
        assertNull(GpuRoads.material(tile, true, "concrete-ground"), "The cast base keeps its terrain material");
    }

    /** b13 ways: a deck's road is painted on its own sides only; the slab still spans every bridge exit. */
    @Test
    void aDeckRoadIsPaintedOnItsOwnSidesOverTheWholeSlab() {
        var at = new Coords(4, 4);
        var scene = BridgeScenes.straight(at, 0, 1, BoardRoad.Kind.PAVED, BoardRoad.Kind.NONE, BoardRoad.Kind.NONE);
        scene = BoardScenes.replace(scene, BridgeScenes.withDeckRoad(scene.tile(at), BoardRoad.Kind.PAVED, 1));
        var deck = BoardBridge.deck(scene, scene.tile(at));
        assertFalse(deck.paved(), "Half a deck painted is half road");
        float[] north = megamek.common.board.RailRoute.border(0), south = megamek.common.board.RailRoute.border(3);
        assertTrue(deck.road(at).distance(north[0], north[1]) < 0, "The road reaches its own side");
        assertTrue(deck.road(at).distance(south[0], south[1]) > 0, "and ends at the centre");
        assertTrue(deck.slab(at).distance(south[0], south[1]) < 0, "The slab spans every exit");
        assertFalse(GpuRoads.deckPatches(scene.tile(at), deck, deck.road(at)).isEmpty());
    }
}
