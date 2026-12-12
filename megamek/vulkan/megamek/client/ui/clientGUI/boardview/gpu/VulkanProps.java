/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.HashMap;
import java.util.List;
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
        void add(Coords owner, RigidGlb.Data model, Matrix4 transform, boolean baked, int mask);
        void unique(Coords owner, RigidGlb.Data model, Matrix4 transform, int mask);
    }

    private record Tree(RigidGlb.Data model, float height) { }
    private record PieceKey(int level, String name) { }
    private record DoorKey(int level, GpuBuilding.Recipe recipe) { }
    private record KitKey(String asset, float scale) { }

    private final File root = new File(Configuration.dataDir(), "models/board");
    private final Map<String, Tree> trees = new HashMap<>();
    private final Map<PieceKey, RigidGlb.Data> machines = new HashMap<>();
    private final Map<KitKey, Building> buildings = new HashMap<>();
    private final Matrix4 world = new Matrix4(), module = new Matrix4();
    private final int lod;
    private final Sink sink;

    VulkanProps(int lod, Sink sink) {
        this.lod = lod;
        this.sink = sink;
    }

    void collect(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
        for (Coords owner : owners) {
            var surface = prepared.surfaces().get(owner);
            if (surface == null || prepared.reused().contains(owner)) { continue; }
            var tile = scene.tile(owner);
            for (var feature : tile.features()) {
                // Authored objects can rest on other models or decks. Their placement needs those receivers.
                if (feature.decoration() != null || feature.authoredPlacement()) { continue; }
                if (BoardIndustrial.supports(feature)) {
                    place(owner, feature, surface, 1, false);
                    industrial(owner, BoardIndustrial.layout(scene, tile));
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
                    sink.add(owner, tree.model(), world, false, 0);
                }
            }
        }
    }

    private void industrial(Coords owner, BoardIndustrial.Layout layout) {
        // The near machines are unchanged when the round pipes gain sides. The far machines stay as the pipes leave.
        pieces(owner, BoardIndustrial.machines(layout, 0), VulkanLod.NEAR | VulkanLod.FINE);
        pieces(owner, BoardIndustrial.machines(layout, 1), VulkanLod.MIDDLE);
        pieces(owner, BoardIndustrial.machines(layout, 2), VulkanLod.FAR | VulkanLod.MACHINES);
        pipes(owner, BoardIndustrial.pipes(layout, 0, true), VulkanLod.FINE);
        pipes(owner, BoardIndustrial.pipes(layout, 0, false), VulkanLod.NEAR);
        pipes(owner, BoardIndustrial.pipes(layout, 1), VulkanLod.MIDDLE);
        pipes(owner, BoardIndustrial.pipes(layout, 2), VulkanLod.FAR);
    }

    private void pipes(Coords owner, BoardIndustrial.Drawn drawn, int mask) {
        // The Vulkan material packer welds the routed mesh once. Fittings share the kit's geometry across hexes.
        if (!drawn.mesh.parts.isEmpty()) { sink.unique(owner, drawn.mesh.data("plant-pipes", false), world, mask); }
        pieces(owner, drawn, mask);
    }

    private void pieces(Coords owner, BoardIndustrial.Drawn drawn, int mask) {
        for (var piece : drawn.pieces) {
            var key = new PieceKey(drawn.lod, piece.name());
            var model = machines.computeIfAbsent(key, k -> {
                var mesh = new GeneratedMesh(k.level());
                GeneratedKit.piece(mesh, BoardIndustrial.kit(), k.level(), k.name(), new Matrix4(), 0);
                return mesh.data(k.name(), false);
            });
            sink.add(owner, model, module.set(world).mul(piece.frame()), true, mask);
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
        private final boolean junctions;
        private final Map<PieceKey, RigidGlb.Data> pieces = new HashMap<>();
        private final Map<DoorKey, RigidGlb.Data> doors = new HashMap<>();

        Building(KitKey key) {
            kit = GpuBuilding.kit(key.asset(), key.scale());
            junctions = GpuBuilding.hasJunctions(kit);
        }

        void add(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
            int height = Math.round(feature.height());
            var recipe = GpuBuilding.recipe(kit, junctions, height, ConnectedKit.reach(scene, tile, height),
                  GpuBuilding.seed(tile, feature), tile.cover().interiors(), HexAppearance.steppedBuilding(tile.appearance()),
                  ConnectedKit.corners(scene, tile), KitDoors.cuts(scene, tile, feature));
            int last = Math.min(2, kit.lods().size() - 1);
            for (int first = 0; first <= last; ) {
                int end = first;
                while (end < last && kit.lods().get(end + 1) == kit.lods().get(first)) { end++; }
                int mask = first == 0 ? VulkanLod.NEAR | VulkanLod.FINE : 0;
                if (first <= 1 && (end >= 1 || end == last)) { mask |= VulkanLod.MIDDLE; }
                if (end == last) { mask |= VulkanLod.FAR | VulkanLod.MACHINES; }
                add(tile.coords(), recipe, first, mask);
                first = end + 1;
            }
        }

        private void add(Coords owner, GpuBuilding.Recipe recipe, int level, int mask) {
            if (!recipe.doors().isEmpty()) {
                var model = doors.computeIfAbsent(new DoorKey(level, recipe), k -> KitDoors.model(kit, level,
                      GpuBuilding.placements(kit, recipe, level), recipe.doors(), kit.lods().getFirst().id + "-doored-lod" + level));
                sink.add(owner, model, world, false, mask);
                return;
            }
            for (var part : GpuBuilding.placements(kit, recipe, level)) {
                var model = pieces.computeIfAbsent(new PieceKey(level, part.node()), this::piece);
                if (model != null) { sink.add(owner, model, module.set(world).mul(part.matrix()), false, mask); }
            }
        }

        /** Borrow the selected node and its mesh buffers. The model loader applies the authored node frame. */
        private RigidGlb.Data piece(PieceKey key) {
            var source = kit.lods().get(key.level());
            String name = key.name();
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
