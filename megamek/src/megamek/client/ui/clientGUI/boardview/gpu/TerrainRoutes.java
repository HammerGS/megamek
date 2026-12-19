/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.IntStream;

import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;

/** Road paint, rail supports and bridges, including the editor preview of a change to their connections. */
final class TerrainRoutes {
    private TerrainRoutes() { }

    record RoadPatch(GpuRoads.Patch patch, GpuRoads.MaskData mask,
          List<BoardTacticalGeometry.Triangle> triangles, boolean flat, BoardScene.Tile source, BoardSurface surface) { }

    /** Shared carriageways, paint and rail supports. Classic natural decks use a full hex cap. */
    record Infrastructure(Map<Coords, List<RoadPatch>> roads, Map<Coords, BoardBridge.Deck> bridges,
          Map<Coords, BoardBridge.Shape> bridgeShapes, Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored) { }

    /**
     * A road's paint where it lies on its ground, with the key of each coat's mask: the same for every hex it reaches, so a
     * chunk builds it once. Those hexes' workers then only read it.
     */
    private record RoadPaint(BoardRoad road, List<RoadCoat> coats) { }

    private record RoadCoat(GpuRoads.Patch patch, int density, Object maskKey) { }

    /**
     * The roads painting a hex's ground: those nearby at its level ({@link BoardRoad#nearby}) and, in Enhanced, a
     * neighbour's at another level whose carriageway reserves part of this hex.
     */
    private static List<BoardRoad> painting(BoardScene scene, BoardScene.Tile tile, boolean columns) {
        // Classic's water column shows its liquid only.
        if (columns && tile.liquid().present()) { return List.of(); }
        var result = new ArrayList<>(columns ? BoardRoad.nearbyDry(scene, tile) : BoardRoad.nearby(scene, tile));
        for (int d = 0; d < 6 && !columns; d++) {
            var source = scene.neighbor(tile, d);
            if (source != null && source.floor() != tile.floor() && BoardRoad.rendered(source)
                  && BoardRoadGrade.reaches(scene, source, tile)) { result.add(BoardRoad.of(scene, source)); }
        }
        return result;
    }

    private static RoadPaint roadPaint(BoardScene scene, BoardScene.Tile source, BoardRoad shared, TerrainLod lod,
          boolean columns, int bakedCuts, Function<BoardScene.Tile, BoardBridgeFooting> footings) {
        // A road ending on a cliff's top wears out to gravel at the rim (Enhanced).
        BoardRoad road = GpuRoads.painted(scene, source, shared, columns, bakedCuts);
        List<RoadCoat> coats = new ArrayList<>();
        var patches = GpuRoads.patches(scene, source, road, shared, lod, bakedCuts);
        GpuRoads.clipBridges(scene, source, patches, footings);
        for (var patch : patches) {
            road.clipPaint(patch.shape());
            // An Area caches its bounds when first asked: settled here, before other workers read it.
            patch.shape().getBounds2D();
            // The paved wear field needs fewer samples (GpuRoads#maskDensity), in both views; paint and the coats' edges
            // keep theirs.
            int density = GpuRoads.maskDensity(patch, lod);
            coats.add(new RoadCoat(patch, density, GpuRoads.maskKey(road, patch, density)));
        }
        return new RoadPaint(road, coats);
    }

    /** Persistent roads select the scene supporting their paint, returning null for an already fitted
     * receiver. Other builders provide no selector and bake the damaged ends into the paint. */
    static Infrastructure prepare(BoardScene scene, List<BoardScene.Tile> chunkTiles,
          TerrainLod lod, TerrainSettings settings, Map<Coords, BoardSurface> surfaces, Runnable check,
          TerrainLoadProgress progress, GpuRoads.Masks masks, boolean columns, BoardPlanting planting,
          Function<BoardSurface, BoardScene> keptRoads) {
        Map<Coords, List<RoadPatch>> roads = new ConcurrentHashMap<>();
        Map<Coords, BoardBridge.Deck> bridges = new ConcurrentHashMap<>();
        Map<Coords, BoardBridge.Shape> bridgeShapes = new ConcurrentHashMap<>();
        var originalPaint = new ConcurrentHashMap<Coords, RoadPaint>();
        Map<Coords, RoadPaint> paints = new ConcurrentHashMap<>(2 * chunkTiles.size());
        // The deck and all its approaches use the same landing, even when the deck belongs to another chunk.
        var landings = new ConcurrentHashMap<Coords, BoardBridgeFooting>();
        Function<BoardScene.Tile, BoardBridgeFooting> footings = tile -> landings.computeIfAbsent(tile.coords(),
              at -> BoardBridgeFooting.build(scene, tile, lod, surfaces, columns));
        progress.begin("roads", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            var streets = keptRoads == null || surface == null ? scene : keptRoads.apply(surface);
            if (streets == null) {
                progress.advance();
                return;
            }
            List<RoadPatch> patches = new ArrayList<>();
            var mineralGround = columns ? null : GpuMineralGround.prepare(scene, tile, surface);
            if (mineralGround != null) {
                patches.add(new RoadPatch(mineralGround.patch(), masks.share(mineralGround.mask()),
                      mineralGround.triangles(), false, tile, surface));
            }
            BoardRoad groundRoad = null;
            // On a cold rebuild, a surviving street still lies on its original roadbed. Its surroundings
            // (crater walls, props and picking surface) always come from the live board.
            BoardSurface bed = surface;
            if (streets != scene) {
                var original = streets.tile(tile.coords());
                if (columns) { bed = BoardSurface.columns(streets, original, lod); }
                else {
                    bed = new BoardSurface(streets, original, lod);
                    bed.walls(streets, planting.floor(settings));
                }
            }
            var batches = streets == scene ? paints : originalPaint;
            List<BoardSurface.Face> faces = null;
            for (BoardRoad shared : bed == null ? List.<BoardRoad>of() : painting(streets, bed.tile, columns)) {
                // The far level paints a road on its own hex only: what spills past the hex's edge is under a pixel.
                if (lod == TerrainLod.FAR && !shared.coords().equals(tile.coords())) { continue; }
                var source = streets.tile(shared.coords());
                var live = scene.tile(shared.coords());
                if (streets != scene && !BoardRoad.rendered(live)) { continue; }
                // No overlap from the surviving lane may bring paint back onto the destroyed side.
                if (live != tile && live.roadCuts() != 0
                      && (live.roadCuts() & 1 << live.coords().direction(tile.coords())) != 0) { continue; }
                var paint = batches.computeIfAbsent(source.coords(), at -> roadPaint(streets, source, shared, lod, columns,
                      keptRoads == null ? source.roadCuts() : 0, footings));
                for (var coat : paint.coats()) {
                    check.run();
                    var patch = coat.patch();
                    if (faces == null) { faces = bed.coatingFaces(); }
                    var triangles = GpuRoads.drape(source, bed, patch, faces);
                    if (!triangles.isEmpty() && !patch.shape().isEmpty()) {
                        var mask = masks.mask(coat.maskKey(), () -> GpuRoads.mask(paint.road(), patch, coat.density()), check);
                        float scale = BoardGeometry.hexScale();
                        mask = new GpuRoads.MaskData(mask.pixels(),
                              mask.x() + (BoardGeometry.centerX(source.coords()) - BoardGeometry.centerX(tile.coords())) / scale,
                              mask.y() + (BoardGeometry.centerY(source.coords()) - BoardGeometry.centerY(tile.coords())) / scale,
                              mask.width(), mask.height());
                        patches.add(new RoadPatch(patch, masks.share(mask), triangles, false, source, bed));
                    }
                }
                if (live == tile) { groundRoad = shared; }
            }
            for (var feature : tile.features()) {
                if (!feature.asset().equals("bridge")) { continue; }
                var deck = BoardBridge.deck(scene, tile);
                bridges.put(tile.coords(), deck);
                // A fallen rock arch leaves nothing standing.
                if (feature.ruined() && deck.natural()) { continue; }
                // A rock arch has no piers. A built deck's piers join its shape: drawn, shadowed and picked with it in every view.
                // A deck's road is painted on its own sides; a clean deck shows its top (builtBridge, the material of a rock arch).
                if (deck.natural()) {
                    var arch = BoardNaturalBridge.build(scene, tile, deck, lod, surfaces, columns);
                    bridgeShapes.put(tile.coords(), arch);
                    if (deck.kind() == BoardRoad.Kind.NONE) { continue; }
                    // A road on a rock arch lies on its top, as rails do.
                    BoardRoad road = deck.road(tile.coords()).approachMarkings(scene, tile, true)
                          .control(HexAppearance.trafficControl(tile.appearance(), "bridgeRoad", deck.roadExits()));
                    for (var patch : GpuRoads.deckPatches(tile, deck, road, lod)) {
                        check.run();
                        if (patch.shape().isEmpty()) { continue; }
                        patches.add(new RoadPatch(patch, masks.share(GpuRoads.mask(road, patch)),
                              GpuRoads.deck(patch, arch, 0), true, tile, surface));
                    }
                    continue;
                }
                var footing = footings.apply(tile);
                // A fallen span's road stays painted on its landings, which still stand (builtShape).
                var shape = builtShape(scene, tile, deck, footing, lod, surfaces, columns);
                if (!shape.facets().isEmpty()) { bridgeShapes.put(tile.coords(), shape); }
                if (deck.kind() == BoardRoad.Kind.NONE) { continue; }
                var painted = footing.paint(deck);
                BoardRoad road = painted.road(deck, tile.coords()).approachMarkings(scene, tile, true)
                      .control(HexAppearance.trafficControl(tile.appearance(), "bridgeRoad", deck.roadExits()));
                for (var patch : GpuRoads.deckPatches(tile, deck, road, painted, lod)) {
                    check.run();
                    if (patch.shape().isEmpty()) { continue; }
                    patches.add(new RoadPatch(patch, masks.share(GpuRoads.mask(road, patch)),
                          GpuRoads.deck(tile, feature, patch, painted, surfaces, shape), true, tile, surface));
                }
            }
            // Continue each approach's own paint to the midpoint, including through tunnels on bridge decks.
            if (!columns && (groundRoad != null || tile.deckRoadExits() != 0)) {
                for (var tunnel : BoardTunnel.entrances(scene, tile)) {
                    var deck = tunnel.bridge() ? bridges.get(tile.coords()) : null;
                    if (tunnel.bridge() && (deck == null || !tunnel.bore().open())) { continue; }
                    var approach = deck == null ? groundRoad : deck.road(tile.coords());
                    if (approach == null) { continue; }
                    BoardRoad through = GpuRoads.through(approach, tunnel);
                    for (var patch : GpuRoads.tunnelPatches(tile, through, tunnel, deck, lod)) {
                        patches.add(new RoadPatch(patch, masks.share(GpuRoads.tunnelMask(tile, through, patch, tunnel)),
                              GpuRoads.tunnelFloor(tunnel, patch), true, tile, surface));
                    }
                }
            }
            if (!patches.isEmpty()) { roads.put(tile.coords(), patches); }
            progress.advance();
        }));
        // A ground rail can ride a ramp owned by a reused bridge or one in the next chunk. Prepare that
        // support on this worker too; route building must not depend on which chunk installs first.
        for (var tile : chunkTiles) {
            for (var feature : tile.features()) {
                for (var next : BoardRail.approaches(scene, tile, feature)) {
                    check.run();
                    bridgeShapes.computeIfAbsent(next.coords(), at -> {
                        var deck = BoardBridge.deck(scene, next);
                        // A fallen rock arch carries nothing; computeIfAbsent keeps no null.
                        if (deck.natural()) {
                            return BoardBridge.feature(next).ruined() ? null
                                  : BoardNaturalBridge.build(scene, next, deck, lod, surfaces, columns);
                        }
                        var shape = builtShape(scene, next, deck, footings.apply(next), lod, surfaces, columns);
                        return shape.facets().isEmpty() ? null : shape;
                    });
                }
            }
        }
        return new Infrastructure(roads, bridges, bridgeShapes, GpuAuthoredBuilding.prepare(scene, chunkTiles));
    }

    /**
     * A built bridge's shape on its {@code footing}: its deck with its piers, or once its span fell what still stands of
     * it, its landings and the piers under its joints ({@link BoardBridgeFooting#ruin}).
     */
    private static BoardBridge.Shape builtShape(BoardScene scene, BoardScene.Tile tile, BoardBridge.Deck deck,
          BoardBridgeFooting footing, TerrainLod lod, Map<Coords, BoardSurface> surfaces, boolean columns) {
        return BoardBridge.feature(tile).ruined() ? footing.ruin(scene, tile, deck, lod, surfaces, columns)
              : footing.withDeck(scene, tile, deck, lod, surfaces, columns);
    }

    /** Infrastructure uses exactly the same feature collection and placement in a preview and a committed chunk. */
    static boolean routeFeature(BoardScene.Tile tile, BoardScene.Feature feature) {
        return feature.asset().equals("bridge") || feature.kind() == BoardScene.FeatureKind.BUILDING || BoardRail.route(feature)
              || GpuAuthoredBuilding.supports(feature)
              || feature.decoration() != null && BoardFeatures.terrainOwned(feature.decoration())
                    && (feature.asset().startsWith("scenery/road/") || feature.asset().startsWith("scenery/rail/"));
    }

    /** A road coat of the route pieces: a road's, a deck's or a tunnel floor's; other coats are the ground's. */
    static boolean routeCoat(RoadPatch patch) { return patch.flat() || patch.source().road() != BoardRoad.Kind.NONE; }

    /** {@code at}'s road coats in {@code side}. */
    static List<RoadPatch> coats(RouteSide side, Coords at) {
        return side.infrastructure().roads().getOrDefault(at, List.of()).stream().filter(TerrainRoutes::routeCoat).toList();
    }

    /**
     * Whether two road coats of {@code at} are drawn alike with the same material, finish and triangles, and
     * the same mask texels under those triangles, which hold the tint and fading. Paint of a shared mask outside them
     * is not drawn there.
     */
    private static boolean sameCoat(Coords at, RoadPatch was, RoadPatch shown) {
        var before = was.patch();
        var after = shown.patch();
        if (was.flat() != shown.flat() || !before.texture().equals(after.texture()) || before.repeat() != after.repeat()
              || GpuRoads.finish(before) != GpuRoads.finish(after) || before.lines() != after.lines()
              || Float.compare(before.lift(), after.lift()) != 0
              || !Objects.equals(GpuRoads.material(was.source(), was.flat(), before.texture()),
                    GpuRoads.material(shown.source(), shown.flat(), after.texture()))
              || !was.triangles().equals(shown.triangles())) { return false; }
        return was.mask().equals(shown.mask()) || Objects.equals(GpuRoads.visibleMask(at, was.mask(), was.triangles()),
              GpuRoads.visibleMask(at, shown.mask(), shown.triangles()));
    }

    private static boolean sameBridge(BoardBridge.Shape before, BoardBridge.Shape after) {
        return before == after || before != null && after != null && before.surface() == after.surface()
              && before.level() == after.level() && before.facets().equals(after.facets());
    }

    /** {@code scene}'s surfaces and shared infrastructure of {@code coords}, prepared at {@code lod}. */
    record RouteSide(BoardScene scene, Map<Coords, BoardSurface> surfaces, Infrastructure infrastructure) {
        PreparedTerrain prepared() {
            return new PreparedTerrain(surfaces, null, null, Map.of(), Map.of(), Map.of(), Map.of(),
                  infrastructure.roads(), infrastructure.bridges(), infrastructure.bridgeShapes(), Map.of(), Set.of(), Map.of(), false, infrastructure.authored(),
                  Map.of());
        }

        static RouteSide of(BoardScene scene, List<Coords> coords, TerrainLod lod, TerrainSettings settings, boolean columns) {
            Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
            var tiles = coords.stream().map(scene::tile).toList();
            tiles.parallelStream().forEach(tile -> settings.run(() -> surfaces.put(tile.coords(),
                  columns ? BoardSurface.columns(scene, tile, lod) : new BoardSurface(scene, tile, lod))));
            return new RouteSide(scene, surfaces, prepare(scene, tiles, lod, settings, surfaces, () -> { },
                  new TerrainLoadProgress(), new GpuRoads.Masks(), columns, null, null));
        }
    }

    /** Whether {@code at} can hold route pieces in {@code scene}: its own, or road coats reaching it from a neighbour. */
    private static boolean routed(BoardScene scene, Coords at) {
        var tile = scene.tile(at);
        if (tile.features().stream().anyMatch(feature -> routeFeature(tile, feature))) { return true; }
        for (int direction = -1; direction < 6; direction++) {
            var source = direction < 0 ? tile : scene.neighbor(tile, direction);
            if (source != null && BoardRoad.rendered(source)) { return true; }
        }
        return false;
    }

    /** Both sides of the route pieces of the routed candidates ({@link #routed}) at {@code lod}, and those that differ. */
    record RouteChange(TerrainLod lod, RouteSide was, RouteSide shown, List<Coords> changed) { }

    /**
     * Of {@code candidates}, those whose route pieces the committed builders make differently in {@code after} than in
     * {@code before} at {@code lod}: walls, rails, bridges, road furniture and the road coats reaching the tile, also
     * where only a neighbour's join changes them. CPU only.
     */
    static RouteChange compare(BoardScene before, BoardScene after, List<Coords> candidates, TerrainLod lod,
          TerrainSettings settings, boolean columns) {
        var routed = candidates.stream().filter(at -> routed(before, at) || routed(after, at)).toList();
        var was = RouteSide.of(before, routed, lod, settings, columns);
        var shown = RouteSide.of(after, routed, lod, settings, columns);
        return new RouteChange(lod, was, shown,
              settings.call(() -> routed.stream().filter(at -> !sameRoutes(was, shown, at)).toList()));
    }

    /** {@link #compare}'s changed tiles. */
    static List<Coords> changedRoutes(BoardScene before, BoardScene after, List<Coords> candidates, TerrainLod lod,
          TerrainSettings settings, boolean columns) {
        return compare(before, after, candidates, lod, settings, columns).changed();
    }

    /** Whether the committed builders' inputs and results for {@code at}'s route pieces agree on both sides. */
    private static boolean sameRoutes(RouteSide was, RouteSide shown, Coords at) {
        var before = was.scene().tile(at);
        var after = shown.scene().tile(at);
        var oldFeatures = BoardFeatures.fittedControls(was.scene(), before).stream().filter(f -> routeFeature(before, f)).toList();
        var features = BoardFeatures.fittedControls(shown.scene(), after).stream().filter(f -> routeFeature(after, f)).toList();
        var oldCoats = coats(was, at);
        var coats = coats(shown, at);
        if (!oldFeatures.equals(features) || !features.isEmpty() && before.elevation() != after.elevation()
              || !Objects.equals(was.infrastructure().bridges().get(at), shown.infrastructure().bridges().get(at))
              || oldCoats.size() != coats.size()
              // A submerged coat carries its water's palette.
              || !coats.isEmpty() && !before.liquid().equals(after.liquid())
              || IntStream.range(0, coats.size()).anyMatch(i -> !sameCoat(at, oldCoats.get(i), coats.get(i)))
              || !sameBridge(was.infrastructure().bridgeShapes().get(at), shown.infrastructure().bridgeShapes().get(at))) {
            return false;
        }
        if (features.isEmpty()) { return true; }
        for (var feature : features) {
            // A wall is no kit assembly (GpuAssets#building): its layout, compared below, is all its neighbours change.
            if (feature.kind() == BoardScene.FeatureKind.BUILDING && !BoardWall.supports(feature.asset())
                  && (before.cover().interiors() != after.cover().interiors()
                        || HexAppearance.steppedBuilding(before.appearance()) != HexAppearance.steppedBuilding(after.appearance())
                        || !Arrays.equals(ConnectedKit.reach(was.scene(), before, Math.round(feature.height())),
                              ConnectedKit.reach(shown.scene(), after, Math.round(feature.height())))
                        || !Arrays.equals(ConnectedKit.corners(was.scene(), before), ConnectedKit.corners(shown.scene(), after))
                        || !KitDoors.layout(was.scene(), before, feature, was.surfaces())
                              .equals(KitDoors.layout(shown.scene(), after, feature, shown.surfaces())))) {
                return false;
            }
            if (BoardRail.route(feature) && !BoardRail.layout(was.scene(), before, feature, was.surfaces().get(at),
                  was.infrastructure().bridgeShapes()::get).equals(BoardRail.layout(shown.scene(), after, feature,
                  shown.surfaces().get(at), shown.infrastructure().bridgeShapes()::get))) { return false; }
            if (BoardWall.building(after.cover(), feature) && BoardWall.supports(feature.asset())
                  && !BoardWall.layout(was.scene(), before, feature).equals(BoardWall.layout(shown.scene(), after, feature))) {
                return false;
            }
        }
        return was.surfaces().get(at).groundFaces().equals(shown.surfaces().get(at).groundFaces());
    }
}
