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
record PreparedTerrain(Map<Coords, BoardSurface> surfaces, GpuWaterShader.Field.Prepared water,
      GpuWaterShader.Field.Prepared lava,
      Map<Coords, BoardTacticalGeometry.Surface> topography, Map<Coords, BoardPlants> plants,
      Map<Coords, TerrainSculpt.Plan> sculpts,
      Map<Coords, BoardFlow.Current> currents, Map<Coords, List<TerrainRoutes.RoadPatch>> roads,
      Map<Coords, BoardBridge.Deck> bridges, Map<Coords, BoardBridge.Shape> bridgeShapes,
      Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls, Set<Coords> reused,
      Map<Coords, List<BoardDecals.Stamp>> paint, boolean paintOnly,
      Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored,
      Map<Coords, BoardSurface> plantSupports, boolean objectsOnly) {

    PreparedTerrain(Map<Coords, BoardSurface> surfaces, GpuWaterShader.Field.Prepared water,
          GpuWaterShader.Field.Prepared lava,
          Map<Coords, BoardTacticalGeometry.Surface> topography, Map<Coords, BoardPlants> plants,
          Map<Coords, TerrainSculpt.Plan> sculpts, Map<Coords, BoardFlow.Current> currents,
          Map<Coords, List<TerrainRoutes.RoadPatch>> roads,
          Map<Coords, BoardBridge.Deck> bridges, Map<Coords, BoardBridge.Shape> bridgeShapes,
          Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls, Set<Coords> reused,
          Map<Coords, List<BoardDecals.Stamp>> paint, boolean paintOnly,
          Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored, Map<Coords, BoardSurface> plantSupports) {
        this(surfaces, water, lava, topography, plants, sculpts, currents, roads, bridges, bridgeShapes, walls, reused, paint,
              paintOnly, authored, plantSupports, false);
    }

    /**
     * One Classic chunk contains each rebuilt hex's tileset column, which its meshes, picking
     * and draped overlays share, with the board's {@code currents} for its liquid and its {@code paint}. Connected routes
     * reuse the shared grade profiles inside nominal hex columns. Surrounding terrain stays flat.
     */
    static PreparedTerrain prepareColumns(BoardScene scene, int startX, int startY, float floor,
          Map<Coords, BoardFlow.Current> currents, Set<Coords> reused, Map<Coords, BoardTacticalGeometry.Surface> retained,
          Map<Coords, List<BoardDecals.Stamp>> paint, Runnable check, TerrainLoadProgress progress) {
        TerrainSettings settings = TerrainSettings.current() == null ? TerrainSettings.capture() : TerrainSettings.current();
        return prepareColumns(scene, startX, startY, floor, TerrainLod.FULL, currents, settings, reused, retained,
              paint, check, progress, new GpuRoads.Masks(), null);
    }

    static PreparedTerrain prepareColumns(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Set<Coords> reused,
          Map<Coords, BoardTacticalGeometry.Surface> retained, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks,
          Function<BoardSurface, BoardScene> keptRoads) {
        Map<Coords, BoardTacticalGeometry.Surface> columns = new HashMap<>(retained);
        Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
        check.run();
        var chunkTiles = chunkTiles(scene, startX, startY, startX + CHUNK_SIZE, startY + CHUNK_SIZE, reused);
        progress.begin("route supports", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            if (GpuTilesetTerrain.infrastructure(scene, tile)) {
                surfaces.put(tile.coords(), BoardSurface.columns(scene, tile, lod));
            }
            progress.advance();
        }));
        progress.begin("columns", chunkTiles.size());
        for (var tile : chunkTiles) {
            check.run();
            columns.put(tile.coords(), GpuTilesetTerrain.column(scene, tile, floor, surfaces.get(tile.coords()), surfaces));
            progress.advance();
        }
        var infrastructure = TerrainRoutes.prepare(scene, chunkTiles, lod, settings, surfaces, check,
              progress, masks, true, null, keptRoads);
        return new PreparedTerrain(surfaces, null, null, columns, Map.of(), Map.of(), currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), Map.of(), reused, paint, false, infrastructure.authored(),
              Map.of());
    }

    /** Initial CPU build of one chunk. All chunks of a revision share its decal index and road masks. */
    static PreparedTerrain prepare(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks) {
        return prepare(scene, chunkTiles(scene, startX, startY, startX + CHUNK_SIZE, startY + CHUNK_SIZE, Set.of()),
              floor, lod, currents, settings, Set.of(), Map.of(), check, progress, masks, paint, Map.of(), null,
              Map.of(), lod, null);
    }

    static PreparedTerrain prepare(BoardScene scene, List<BoardScene.Tile> chunkTiles, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Set<Coords> reused,
          Map<Coords, BoardSurface.WaterGeometry> waterShapes, Runnable check, TerrainLoadProgress progress,
          GpuRoads.Masks masks, Map<Coords, List<BoardDecals.Stamp>> paint,
          Map<Coords, BoardTacticalGeometry.Surface> paintSurfaces, BoardPlanting planting,
          Map<Coords, BoardPlants> keptPlants, TerrainLod reedLod, Function<BoardSurface, BoardScene> keptRoads) {
        var obstacles = new BoardObstacles.Cache(scene.groundScene());
        check.run();
        // Sculpting is pure CPU work per hex: prepare the chunk's surfaces and cliffs in parallel, then build meshes.
        Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
        progress.begin("surfaces", chunkTiles.size() + reused.size());
        waterShapes.forEach((coords, shape) -> surfaces.put(coords, shape.surface(scene)));
        // An evicted query snapshot is reconstructed only for an edit that actually needs that water again.
        for (Coords coords : reused) {
            if (scene.tile(coords).liquid().present()) {
                surfaces.computeIfAbsent(coords, key -> new BoardSurface(scene, scene.tile(key), lod));
            }
            progress.advance();
        }
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            surfaces.put(tile.coords(), new BoardSurface(scene, tile, lod));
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
        topography.putAll(paintSurfaces);
        Map<Coords, TerrainSculpt.Plan> sculpts = new ConcurrentHashMap<>();
        Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls = new ConcurrentHashMap<>();
        progress.begin("topography", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            topography.put(surface.tile.coords(), BoardTacticalGeometry.Surface.of(surface, scene, floor));
            if (surface.relief.sculpted()) {
                sculpts.put(surface.tile.coords(), TerrainSculpt.prepare(scene, surface.tile, surface, floor, lod, surfaces,
                      keptRoads == null && lod == TerrainLod.FULL));
            } else {
                // Side sampling can scan thousands of top faces. Keep it on the terrain worker, like sculpted cliffs.
                walls.put(tile.coords(), prepareWalls(scene, surface, floor, surfaces));
            }
            progress.advance();
        })));
        // A reused hex whose paint changed grows again on its retained support: no plant grows through paint.
        List<BoardScene.Tile> plantingTiles = paintSurfaces.isEmpty() ? chunkTiles : new ArrayList<>(chunkTiles);
        paintSurfaces.keySet().forEach(at -> plantingTiles.add(scene.tile(at)));
        Map<Coords, BoardPlants> plants;
        progress.begin("vegetation", planting == null ? plantingTiles.size() : 1);
        if (planting != null) {
            // A game's original roots: the ones this chunk drew already, the rest planted as at the game's start.
            plants = planting.roots(plantingTiles, reedLod, surfaces, keptPlants, settings, check);
            progress.advance();
        } else {
            plants = new ConcurrentHashMap<>();
            plantingTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
                check.run();
                // Ground cover stands on this finished support and installs with it: it never trails or outlives its ground.
                BoardPlants planted = BoardPlants.plant(scene, tile, topography.get(tile.coords()), reedLod,
                      paint.getOrDefault(tile.coords(), List.of()));
                if (planted != null) { plants.put(tile.coords(), planted); }
                progress.advance();
            })));
        }
        var infrastructure = TerrainRoutes.prepare(scene, chunkTiles, lod, settings, surfaces, check,
              progress, masks, false, planting, keptRoads);
        progress.begin("water", 2);
        var water = obstacles.call(() -> GpuWaterShader.Field.prepare(scene, currents, surfaces, false));
        progress.advance();
        var lava = obstacles.call(() -> GpuWaterShader.Field.prepare(scene, currents, surfaces, true));
        progress.advance();
        progress.begin("masks", 3);
        // Persistent meshes take field stones and shrubs from their own relief. Only the separate
        // scatter pass needs the original field surface after a ground change.
        boolean separateFields = keptRoads == null;
        return new PreparedTerrain(surfaces, water, lava, topography, plants, sculpts, currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), walls, reused, paint, false, infrastructure.authored(),
              plantSupports(scene, chunkTiles, lod, surfaces, reused, settings, check, planting, separateFields));
    }

    /** One installation serves all zoom levels. Keep the full reed lattice for camera-selected density prefixes. */
    static PreparedTerrain preparePersistent(BoardScene scene, int startX, int startY, int endX, int endY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks, BoardPlanting planting, Set<Coords> retained,
          Function<BoardSurface, BoardScene> keptRoads) {
        return prepare(scene, chunkTiles(scene, startX, startY, endX, endY, retained), floor, lod, currents, settings,
              Set.of(), Map.of(), check, progress, masks, paint, Map.of(), planting, Map.of(), TerrainLod.FULL, keptRoads);
    }

    static List<BoardScene.Tile> chunkTiles(BoardScene scene, int startX, int startY, int endX, int endY,
          Set<Coords> reused) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = startX; x < Math.min(scene.width(), endX); x++) {
            for (int y = startY; y < Math.min(scene.height(), endY); y++) {
                var tile = scene.tile(x, y);
                if (!reused.contains(tile.coords())) { tiles.add(tile); }
            }
        }
        return tiles;
    }

    /**
     * Natural plants stand on full-detail support whatever the chunk's level, so zooming moves none of them and rerolls
     * no colony's collision retries. Made here so that the render thread's collection only reads it. A full-detail
     * chunk's finished surfaces answer those queries identically and are shared.
     */
    static Map<Coords, BoardSurface> plantSupports(BoardScene scene, List<BoardScene.Tile> chunkTiles, TerrainLod lod,
          Map<Coords, BoardSurface> surfaces, Set<Coords> reused, TerrainSettings settings, Runnable check,
          BoardPlanting planting, boolean separateFields) {
        boolean original = planting == null || scene.ground().tiles() == planting.scene.tiles();
        boolean restoreFields = separateFields && !original && lod != TerrainLod.FAR;
        Map<Coords, BoardScene.Tile> needed = new HashMap<>();
        for (var tile : chunkTiles) {
            if (planting != null && planting.cleared(tile.coords()) && tile.features().isEmpty()) { continue; }
            if (restoreFields && planting.retainsField(tile.coords())) {
                needed.put(tile.coords(), tile);
            }
            for (var feature : BoardMultiHexBuilding.withTrees(scene, tile, tile.features())) {
                if (!BoardPlanting.naturalPlant(feature) && (feature.kind() != BoardScene.FeatureKind.SCATTER || tile.liquid().present()
                      || surfaces.get(tile.coords()) == null || surfaces.get(tile.coords()).ramps != 0)) { continue; }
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
        Map<Coords, BoardSurface> result = new ConcurrentHashMap<>();
        needed.values().parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            var own = lod == TerrainLod.FULL && !reused.contains(tile.coords()) ? surfaces.get(tile.coords()) : null;
            // A game's plants stand on the original ground: this chunk's own surface while no ground has changed.
            result.put(tile.coords(), own != null && original ? own
                  : planting != null ? planting.support(tile.coords())
                  : new BoardSurface(scene, tile));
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
