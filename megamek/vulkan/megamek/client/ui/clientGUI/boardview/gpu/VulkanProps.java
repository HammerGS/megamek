/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import megamek.common.Configuration;
import megamek.common.board.BoardModelBounds;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;

/** CPU placements on the same prepared terrain as the board. The owner can reuse one collector across its chunks. */
final class VulkanProps {
    interface Sink {
        /** Models are shared and read-only. Consume the transform before returning. */
        void add(Coords owner, RigidGlb.Data model, Matrix4 transform, boolean baked);
    }

    private record Tree(RigidGlb.Data model, float height) { }
    private record KitKey(String asset, float scale) { }

    private final File root = new File(Configuration.dataDir(), "models/board");
    private final Map<String, Tree> trees = new HashMap<>();
    private final Map<String, RigidGlb.Data> machines = new HashMap<>();
    private final Map<KitKey, Building> buildings = new HashMap<>();
    private final Matrix4 world = new Matrix4(), module = new Matrix4();
    private final int lod;
    private final Sink sink;

    VulkanProps(int lod, Sink sink) {
        this.lod = lod;
        this.sink = sink;
    }

    void collect(BoardScene scene, GpuTerrain.Prepared prepared) {
        // Surface queries can borrow adjacent tiles. Emit only this chunk's owners, in board order.
        var owners = new ArrayList<>(prepared.topography().keySet());
        owners.sort(Comparator.comparingInt(Coords::getX).thenComparingInt(Coords::getY));
        for (Coords owner : owners) {
            var surface = prepared.surfaces().get(owner);
            if (surface == null || prepared.reused().contains(owner)) { continue; }
            var tile = scene.tile(owner);
            for (var feature : tile.features()) {
                // Authored objects can rest on other models or decks. Their placement needs those receivers.
                if (feature.decoration() != null || feature.authoredPlacement()) { continue; }
                if (BoardIndustrial.supports(feature)) {
                    place(owner, feature, surface, 1, false);
                    var pipes = GpuAssets.pipework(new GpuAssets.PlantLevel(BoardIndustrial.layout(scene, tile), lod));
                    if (pipes.mesh() != null) { sink.add(owner, pipes.mesh(), world, true); }
                    pieces(owner, pipes.machines());
                    pieces(owner, pipes.drawn());
                } else if (feature.kind() == BoardScene.FeatureKind.BUILDING && GpuBuilding.kitAsset(feature.asset())
                      && TilesetScenery.customBuildingFile(feature.asset()).isFile()) {
                    var key = new KitKey(feature.asset(), feature.footprintScale());
                    place(owner, feature, surface, 1, true);
                    buildings.computeIfAbsent(key, Building::new).add(scene, tile, feature);
                } else if (feature.kind() == BoardScene.FeatureKind.TREE && !BoardFeatures.rigid(feature.asset())) {
                    // Rigid colonies need the shared root and collision solver before they can join a stand.
                    var tree = trees.computeIfAbsent(feature.asset(), this::tree);
                    if (tree == null) { continue; }
                    place(owner, feature, prepared.plantSupports().getOrDefault(owner, surface), tree.height(), false);
                    sink.add(owner, tree.model(), world, false);
                }
            }
        }
    }

    /** The hex owns its routed pipes. The kit's machines and fittings each need just one model at this level. */
    private void pieces(Coords owner, BoardIndustrial.Drawn drawn) {
        for (var piece : drawn.pieces) {
            var model = machines.computeIfAbsent(piece.name(), name -> {
                var mesh = new GeneratedMesh(drawn.lod);
                GeneratedKit.piece(mesh, BoardIndustrial.kit(), drawn.lod, name, new Matrix4(), 0);
                return mesh.data(name, false);
            });
            sink.add(owner, model, module.set(world).mul(piece.frame()), true);
        }
    }

    private Tree tree(String asset) {
        var bounds = BoardModelBounds.bounds(asset);
        if (bounds == null) { return null; }
        var levels = RigidGlb.loadLods(RigidGlb.source(root, asset), root.toPath());
        // A stand's size is set by the near model, independent of the level it now draws.
        return new Tree((RigidGlb.Data) levels.get(lod), bounds[5] - bounds[2]);
    }

    private void place(Coords owner, BoardScene.Feature feature, BoardSurface surface, float height, boolean assembled) {
        float x = BoardGeometry.centerX(owner) + feature.x() * BoardGeometry.hexScale();
        float y = BoardGeometry.centerY(owner) + feature.y() * BoardGeometry.hexScale();
        if (GpuTerrain.naturalPlant(feature)) {
            var spot = surface.relief.treeSpot(feature, x, y, BoardRelief.metres(BoardRelief.TREE_ROOM));
            x = spot[0];
            y = spot[1];
        }
        GpuTerrain.placeProp(world, feature, x, y, surface.height(x, y), height, 0, 0, assembled);
    }

    private final class Building {
        private final ConnectedKit.Kit kit;
        private final int level;
        private final boolean junctions;
        private final Map<String, RigidGlb.Data> pieces = new HashMap<>();
        private final Map<GpuBuilding.Recipe, RigidGlb.Data> doors = new HashMap<>();

        Building(KitKey key) {
            kit = GpuBuilding.kit(key.asset(), key.scale());
            level = Math.min(lod, kit.lods().size() - 1);
            junctions = GpuBuilding.hasJunctions(kit);
        }

        void add(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
            int height = Math.round(feature.height());
            var recipe = GpuBuilding.recipe(kit, junctions, height, ConnectedKit.reach(scene, tile, height),
                  GpuBuilding.seed(tile, feature), tile.cover().interiors(), HexAppearance.steppedBuilding(tile.appearance()),
                  ConnectedKit.corners(scene, tile), KitDoors.cuts(scene, tile, feature));
            if (!recipe.doors().isEmpty()) {
                var model = doors.computeIfAbsent(recipe, r -> KitDoors.model(kit, level, GpuBuilding.placements(kit, r, level),
                      r.doors(), kit.lods().getFirst().id + "-doored-lod" + level));
                sink.add(tile.coords(), model, world, false);
                return;
            }
            for (var part : GpuBuilding.placements(kit, recipe, level)) {
                var model = pieces.computeIfAbsent(part.node(), this::piece);
                if (model != null) { sink.add(tile.coords(), model, module.set(world).mul(part.matrix()), false); }
            }
        }

        /** Borrow the selected node and its mesh buffers. The model loader applies the authored node frame. */
        private RigidGlb.Data piece(String name) {
            var source = kit.lods().get(level);
            var node = ConnectedKit.node(source, name);
            for (var part : node.parts) {
                if (part.materialId.endsWith(GeneratedMesh.BUILDING_FLOOR)) { continue; }
                var model = new RigidGlb.Data();
                model.id = name;
                model.inheritMaterials(source);
                model.materials.addAll(source.materials);
                model.meshes.addAll(source.meshes);
                model.nodes.add(node);
                return model;
            }
            return null;
        }
    }
}
