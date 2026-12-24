/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.TerrainLod.CHUNK_SIZE;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import megamek.common.board.Coords;

/** A terrain chunk assembled on CPU workers for rendering, picking and draped overlays. */
record PreparedTerrain(Map<Coords, BoardSurface> surfaces, WaterField water, WaterField lava,
      Map<Coords, BoardTacticalGeometry.Surface> topography, Map<Coords, BoardPlants> plants,
      Map<Coords, TerrainSculpt.Plan> sculpts,
      Map<Coords, BoardFlow.Current> currents, Map<Coords, List<TerrainRoutes.RoadPatch>> roads,
      Map<Coords, BoardBridge.Deck> bridges, Map<Coords, BoardBridge.Shape> bridgeShapes,
      Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls,
      Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored,
      Map<Coords, BoardSurface> plantSupports) {

    /**
     * A Classic chunk shares each column between its meshes, picking and draped overlays. Connected routes reuse
     * the shared grade profiles inside nominal hex columns. Surrounding terrain stays flat.
     */
    static PreparedTerrain prepareColumns(BoardScene scene, int startX, int startY, float floor,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Runnable check,
          TerrainLoadProgress progress, GpuRoads.Masks masks, Function<BoardSurface, BoardScene> keptRoads) {
        Map<Coords, BoardTacticalGeometry.Surface> columns = new HashMap<>();
        Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
        check.run();
        var chunkTiles = chunkTiles(scene, startX, startY, startX + CHUNK_SIZE, startY + CHUNK_SIZE, Set.of());
        progress.begin("route supports", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            // VulkanIce collects the sheet from a surface even when the frozen hex has no road or prop.
            if (tile.frozen() && tile.water() || GpuTilesetTerrain.infrastructure(scene, tile)) {
                surfaces.put(tile.coords(), BoardSurface.columns(scene, tile, TerrainLod.FULL));
            }
            progress.advance();
        }));
        progress.begin("columns", chunkTiles.size());
        for (var tile : chunkTiles) {
            check.run();
            columns.put(tile.coords(), GpuTilesetTerrain.column(scene, tile, floor, surfaces.get(tile.coords()), surfaces));
            progress.advance();
        }
        var infrastructure = TerrainRoutes.prepare(scene, chunkTiles, TerrainLod.FULL, settings, surfaces, check,
              progress, masks, true, null, keptRoads);
        return new PreparedTerrain(surfaces, null, null, columns, Map.of(), Map.of(), currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), Map.of(), infrastructure.authored(), Map.of());
    }

    /** One installation serves all zoom levels. Keep the full reed lattice for camera-selected density prefixes. */
    static PreparedTerrain preparePersistent(BoardScene scene, int startX, int startY, int endX, int endY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks, BoardPlanting planting, Set<Coords> retained,
          Function<BoardSurface, BoardScene> keptRoads) {
        var chunkTiles = chunkTiles(scene, startX, startY, endX, endY, retained);
        var obstacles = new BoardObstacles.Cache(scene.groundScene());
        check.run();
        // Sculpting is pure CPU work per hex: prepare the chunk's surfaces and cliffs in parallel, then build meshes.
        Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
        progress.begin("surfaces", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            var opacity = BoardDecals.Opacity.of(paint.getOrDefault(tile.coords(), List.of()));
            surfaces.put(tile.coords(), new BoardSurface(scene, tile, lod, opacity));
            progress.advance();
        })));
        // Every neighbour's top is complete before cliff construction borrows it. Each task still owns its walls.
        progress.begin("cliffs", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            if (!surface.farHex() && (surface.relief.sculpted() || BoardGeometry.tuning().stepsBetweenTops())) {
                surface.walls(scene, floor, surfaces);
            }
            progress.advance();
        })));
        Map<Coords, BoardTacticalGeometry.Surface> topography = new ConcurrentHashMap<>();
        Map<Coords, TerrainSculpt.Plan> sculpts = new ConcurrentHashMap<>();
        Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls = new ConcurrentHashMap<>();
        progress.begin("topography", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            topography.put(surface.tile.coords(), BoardTacticalGeometry.Surface.of(surface, scene, floor));
            if (surface.relief.sculpted()) {
                sculpts.put(surface.tile.coords(), TerrainSculpt.prepare(scene, surface.tile, surface, floor, lod, surfaces));
            } else {
                // Side sampling can scan thousands of top faces. Keep it on the terrain worker, like sculpted cliffs.
                walls.put(tile.coords(), prepareWalls(scene, surface, floor, surfaces));
            }
            progress.advance();
        })));
        Map<Coords, BoardPlants> plants;
        progress.begin("vegetation", planting == null ? chunkTiles.size() : 1);
        if (planting != null) {
            // The support depends on neighbouring ground too, even when the marsh itself is unchanged.
            var medium = lod == TerrainLod.MEDIUM && scene.ground() == planting.scene.ground() ? topography : null;
            plants = planting.roots(chunkTiles, medium, settings, check);
            progress.advance();
        } else {
            plants = new ConcurrentHashMap<>();
            chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
                check.run();
                // Editor reeds stand on the freshly built terrain.
                BoardPlants planted = BoardPlants.plant(scene, tile, topography.get(tile.coords()),
                      paint.getOrDefault(tile.coords(), List.of()));
                if (planted != null) { plants.put(tile.coords(), planted); }
                progress.advance();
            })));
        }
        var infrastructure = TerrainRoutes.prepare(scene, chunkTiles, lod, settings, surfaces, check,
              progress, masks, false, planting, keptRoads);
        progress.begin("water", 2);
        var water = obstacles.call(() -> WaterField.prepare(scene, currents, surfaces, false));
        progress.advance();
        var lava = obstacles.call(() -> WaterField.prepare(scene, currents, surfaces, true));
        progress.advance();
        progress.begin("masks", 3);
        return new PreparedTerrain(surfaces, water, lava, topography, plants, sculpts, currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), walls, infrastructure.authored(),
              plantSupports(scene, chunkTiles, lod, surfaces, settings, check, planting));
    }

    private static List<BoardScene.Tile> chunkTiles(BoardScene scene, int startX, int startY, int endX, int endY,
          Set<Coords> retained) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = startX; x < Math.min(scene.width(), endX); x++) {
            for (int y = startY; y < Math.min(scene.height(), endY); y++) {
                var tile = scene.tile(x, y);
                if (!retained.contains(tile.coords())) { tiles.add(tile); }
            }
        }
        return tiles;
    }

    /**
     * Natural plants stand on full-detail support whatever the chunk's level, so zooming moves none of them and rerolls
     * no colony's collision retries. Made here so that the render thread's collection only reads it. A full-detail
     * chunk's finished surfaces answer those queries identically and are shared.
     */
    private static Map<Coords, BoardSurface> plantSupports(BoardScene scene, List<BoardScene.Tile> chunkTiles,
          TerrainLod lod, Map<Coords, BoardSurface> surfaces, TerrainSettings settings, Runnable check, BoardPlanting planting) {
        boolean original = planting == null || scene.ground() == planting.scene.ground();
        Map<Coords, BoardScene.Tile> needed = new HashMap<>();
        for (var tile : chunkTiles) {
            if (tile.features().isEmpty()) { continue; }
            for (var feature : tile.features()) {
                if (feature.kind() == BoardScene.FeatureKind.SCATTER) {
                    if (!BoardScatter.plantable(tile, surfaces.get(tile.coords()), feature)) { continue; }
                } else if (!BoardPlanting.naturalPlant(feature)) { continue; }
                // A game's tree placed before stands on its saved pose at every detail: its support is not read again.
                if (planting != null && feature.kind() == BoardScene.FeatureKind.TREE
                      && planting.posed(tile.coords(), feature)) { continue; }
                needed.put(tile.coords(), tile);
                // A coral's wide roots rest on the hexes around it as well.
                if (feature.asset().startsWith("mars/")) {
                    for (int direction = 0; direction < 6; direction++) {
                        var next = scene.tile(tile.coords().translated(direction));
                        if (next != null) { needed.put(next.coords(), next); }
                    }
                }
            }
        }
        if (needed.isEmpty()) { return Map.of(); }
        Map<Coords, BoardSurface> result = new ConcurrentHashMap<>();
        var supportScene = planting == null ? scene : planting.scene;
        needed.values().parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            var own = surfaces.get(tile.coords());
            // Roots stand on the original terrain. The same paint clears scatter at every detail.
            result.put(tile.coords(), lod == TerrainLod.FULL && own != null && original ? own
                  : new BoardSurface(supportScene, supportScene.tile(tile.coords()), TerrainLod.FULL,
                        own == null ? null : own.relief.paint));
        }));
        return result;
    }

    /** Natural walls share their completed mesh with picking; unsculpted walls follow their straight sides. */
    static Map<BoardSurface.Side, List<BoardSurface.Face>> prepareWalls(BoardScene scene, BoardSurface surface,
          float floor, Map<Coords, BoardSurface> surfaces) {
        if (surface.farHex()) { return surface.farWalls(scene, floor); }
        Map<BoardSurface.Side, List<BoardSurface.Face>> result = new LinkedHashMap<>();
        Set<Integer> natural = new HashSet<>();
        for (BoardSurface.Side side : surface.sides(scene, floor, surfaces)) {
            if (BoardFeatures.shaft(surface.tile)) {
                result.put(side, surface.straightWalls(List.of(side)));
            } else if (surface.relief.naturalEdge(side.edge())) {
                if (natural.add(side.edge())) {
                    result.put(side, surface.walls(scene, floor, surfaces).stream()
                          .filter(face -> face.landEdge() == side.edge()).toList());
                }
            } else {
                result.put(side, surface.relief.walls(List.of(side), surfaces));
            }
        }
        // Where a far hex may meet it, the DISTANT hex's skirts (BoardSurface#distantSkirts).
        result.putAll(surface.distantSkirts(scene));
        return result;
    }

    BoardElevator.Lift elevator(BoardScene scene, BoardScene.Tile tile) {
        List<BoardSurface.Face> shaft = new ArrayList<>();
        walls.getOrDefault(tile.coords(), Map.of()).values().forEach(shaft::addAll);
        return BoardElevator.build(scene, tile.coords(), BoardGeometry.surfaceZ(tile), shaft);
    }
}
