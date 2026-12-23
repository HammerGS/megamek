/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.RigidGlb.STRIDE;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.math.Vector3;

/** Compare the cut source against real installed bridge shapes, including the geometry still standing. */
final class VulkanBridgeFallCheck {
    private VulkanBridgeFallCheck() { }

    static BoardScene span(HexAppearance type, boolean muddy) {
        var board = Board.createEmptyBoard(7, 7);
        boolean guideway = type == HexAppearance.IMPLICIT_PILLARS;
        for (int y = 1; y <= 5; y++) {
            if (y == 1 || y == 5) {
                board.setHex(3, y, new Hex(2));
            } else {
                var hex = new Hex(0, "water:1;bridge:2:9;bridge_elev:2;bridge_cf:40"
                      + (guideway ? ";bridge_rail:2:9" : "") + (muddy ? ";bridge_mud:1" : ""), "grass");
                hex.setAppearance(Map.of("bridge", type));
                board.setHex(3, y, hex);
            }
        }
        return GpuEditorTerrainPreviews.scene(board);
    }

    static void verify() {
        var assets = new GpuAssets();
        for (var type : List.of(HexAppearance.PILLARS, HexAppearance.TRUSS_PILLARS, HexAppearance.MILITARY_PILLARS,
              HexAppearance.NATURAL_BRIDGE, HexAppearance.IMPLICIT_PILLARS)) {
            boolean guideway = type == HexAppearance.IMPLICIT_PILLARS;
            var scene = span(type, false);
            var tile = scene.tile(3, type == HexAppearance.PILLARS ? 2 : 3);
            var deck = BoardBridge.deck(scene, tile);
            var surfaces = new HashMap<Coords, BoardSurface>();
            var lod = TerrainLod.FULL;
            BoardBridge.Shape source, ruin = null;
            if (deck.natural()) {
                source = BoardNaturalBridge.build(scene, tile, deck, lod, surfaces);
            } else {
                var footing = BoardBridgeFooting.build(scene, tile, lod, surfaces);
                source = footing.withDeck(scene, tile, deck, lod, surfaces);
                if (!guideway) {
                    ruin = footing.ruin(scene, tile, deck, lod, surfaces, false);
                    if (ruin.facets().stream().noneMatch(f -> f.part() == BoardBridge.Part.PIER)
                          || type == HexAppearance.PILLARS && footing.shape().facets().isEmpty()) {
                        throw new AssertionError("Bridge check needs standing piers and a landing");
                    }
                }
            }
            if (guideway != BoardBridge.guideway(tile) || deck.natural() != (type == HexAppearance.NATURAL_BRIDGE)) {
                throw new AssertionError("Unexpected deck for " + type);
            }
            check(scene, tile.coords(), source, ruin, guideway, type == HexAppearance.TRUSS_PILLARS, assets);
        }
    }

    private static void check(BoardScene scene, Coords at, BoardBridge.Shape source, BoardBridge.Shape ruin,
          boolean guideway, boolean steel, GpuAssets assets) {
        var standing = ruin == null ? Set.<BoardBridge.Facet>of() : new HashSet<>(ruin.facets());
        Set<List<Vector3>> lost = new HashSet<>();
        int count = 0;
        for (var f : source.facets()) {
            if (standing.contains(f) || guideway && f.part() != BoardBridge.Part.PIER) { continue; }
            lost.add(List.of(f.a(), f.b(), f.c()));
            count++;
        }
        // Reversing a rebuilt support's winding must not turn it into falling debris.
        var reversed = ruin == null ? null : BoardBridge.shape(ruin.surface(), ruin.level(), ruin.facets().stream()
              .map(f -> new BoardBridge.Facet(f.c(), f.b(), f.a(), f.normal(), f.part(), f.finish())).toList());
        var mesh = VulkanBridgeFall.span(scene, at, source, reversed, assets);
        if (mesh == null || mesh.indices().length != count * 3
              || VulkanBridgeFall.span(scene, at, source, source, assets) != null) {
            throw new AssertionError("Expected " + count + " lost facets at " + at);
        }
        for (int i = 0; i < mesh.indices().length; i += 3) {
            if (!lost.contains(List.of(point(mesh, i), point(mesh, i + 1), point(mesh, i + 2)))) {
                throw new AssertionError("Moved a support or changed a falling triangle at " + at);
            }
        }
        if (steel) {
            var face = source.facets().stream().filter(f -> f.part() == BoardBridge.Part.STEEL)
                  .findFirst().orElseThrow();
            var expected = TerrainPanels.bridgePanel(face)[0];
            int first = mesh.ranges().stream().filter(r -> r.material().id().equals(TerrainPanels.BRIDGE_STEEL))
                  .findFirst().orElseThrow().first() * STRIDE;
            var p = mesh.vertices();
            if (p[first + 6] != expected.color.r || p[first + 7] != expected.color.g || p[first + 8] != expected.color.b
                  || p[first + 10] != expected.uv.x || p[first + 11] != expected.uv.y) {
                throw new AssertionError("Lost truss paint or steel UVs");
            }
        }
    }

    private static Vector3 point(VulkanModel mesh, int i) {
        var p = mesh.vertices();
        int at = mesh.indices()[i] * STRIDE;
        return new Vector3(p[at], p[at + 1], p[at + 2]);
    }
}
