/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import megamek.common.Configuration;
import megamek.common.board.BoardBillboard;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFlag;
import megamek.common.board.BoardModelBounds;
import megamek.common.board.BuildingInteriors;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import org.megamek.render.FloatArray;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** CPU placements on the same prepared terrain as the board. The owner can reuse one collector across its chunks. */
final class VulkanProps {
    interface Sink {
        /** Models are shared and read-only. Consume the transform before returning. */
        void add(Coords owner, RigidGlb.Data model, Matrix4 transform, boolean baked, int mask);
        void add(Coords owner, VulkanModel.Parts model, Matrix4 transform, int mask);
        BoundingBox localBounds(RigidGlb.Data model);
        VulkanModel unique(Coords owner, RigidGlb.Data model, Matrix4 transform, int mask);
        void glass(Coords owner, RigidGlb.Data model, Matrix4 transform);
        /** Borrow the exact near models for picking. Props have no roof, closed buildings have no floors. */
        void authored(GpuAuthoredBuilding.Layout layout, Matrix4 transform, VulkanModel shell, List<Vector3> roof,
              VulkanModel floors);
        void beginObjects();
        default void feature(BoardScene.Tile tile, BoardScene.Feature feature) { }
        void object(Coords at, BoardDecoration object, Matrix4 transform);
        default void placed(String id, float side, boolean small) { }
        void endObjects();
        void flag(Coords at, BoardDecoration object, Matrix4 pose, Map<Coords, BoardTacticalGeometry.Surface> terrain);
        void beginStructure(BoardScene.Feature feature);
        void endStructure(Coords owner);
        default void light(Coords at, String asset, BoundingBox placed) { }
        default void nightLights(Coords at, Matrix4 transform, List<RigidGlb.NightLight> lamps) { }
        void tree(Coords owner, String species, VulkanModel[] levels, Matrix4 transform, BoundingBox bounds);
    }

    /** Window-thread snapshot. Terrain workers never query the mutable planting or its placement cache. */
    static final class Planting {
        private record Placement(Coords owner, BoardScene.Feature feature, Optional<Matrix4> pose) { }

        private final Map<Coords, List<BoardScene.Feature>> retained;
        private final Map<Coords, Map<BoardScene.Feature, Optional<Matrix4>>> poses;
        private final List<Placement> added = new ArrayList<>();
        private final BitSet fields;
        private final int height;

        Planting(BoardScene scene, BoardPlanting planting) {
            height = scene.height();
            if (planting == null) {
                retained = Map.of();
                poses = Map.of();
                fields = null;
                return;
            }
            poses = Map.copyOf(planting.poses);
            fields = new BitSet(scene.tiles().size());
            var changed = new HashMap<Coords, List<BoardScene.Feature>>();
            for (var tile : scene.tiles()) {
                if (planting.retainsField(tile.coords())) { fields.set(index(tile.coords())); }
                var features = planting.retainedFeatures(tile);
                if (features != tile.features()) { changed.put(tile.coords(), features); }
            }
            retained = Collections.unmodifiableMap(changed);
        }

        private int index(Coords at) { return at.getX() * height + at.getY(); }

        boolean field(BoardScene.Tile tile) {
            return fields == null ? BoardRelief.fieldAllowed(tile) : fields.get(index(tile.coords()));
        }

        List<BoardScene.Feature> features(BoardScene.Tile tile) {
            return retained.getOrDefault(tile.coords(), tile.features());
        }

        /** Called only on the window thread after a successful install, never by a forecast or a cancelled worker. */
        void install(BoardPlanting planting) {
            for (var item : added) { planting.poses(item.owner()).put(item.feature(), item.pose()); }
        }
    }

    private record Pending(Coords at, BoardScene.Feature feature) { }
    private sealed interface Structure { Coords at(); }
    private record Entrance(Coords at) implements Structure { }
    private record Fitted(Coords at, BoardScene.Feature feature, float x, float y, float base) implements Structure { }
    private record Modular(Coords at, BoardScene.Feature feature, Matrix4 pose, KitDoors.Layout doors)
          implements Structure { }

    /** Replay fitted placements in draw order and resolve decorations against the new board's final roofs. */
    static final class Section {
        private final List<Structure> structures = new ArrayList<>();
        private List<Pending> objects;

        long bytes() {
            long size = objects == null ? 0 : 40L * objects.size();
            for (var structure : structures) {
                if (structure instanceof Modular item) {
                    var doors = item.doors();
                    size += 224L + 64L * doors.doors().size() + 32L * doors.blocks().size();
                } else { size += structure instanceof Fitted ? 48L : 32L; }
            }
            return size;
        }
    }

    void append(BoardScene scene, Section section, GpuAssets assets) {
        for (var structure : section.structures) {
            var tile = scene.tile(structure.at());
            if (structure instanceof Modular item) {
                world.set(item.pose());
                sink.feature(tile, item.feature());
                modular(scene, tile, item.feature(), item.doors(), null);
                sink.feature(tile, null);
            } else if (structure instanceof Fitted item) {
                sink.feature(tile, item.feature());
                rigid(tile, item);
                sink.feature(tile, null);
            } else {
                tunnels(scene, tile, assets, null);
            }
        }
        defer(section.objects);
    }

    private void modular(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature, KitDoors.Layout doors,
          Section section) {
        var owner = tile.coords();
        if (section != null) { section.structures.add(new Modular(owner, feature, new Matrix4(world), doors)); }
        var key = new KitKey(feature.asset(), feature.footprintScale());
        var building = buildings.computeIfAbsent(key, Building::new);
        if (feature.buildingRubble()) {
            var layout = BuildingRubble.layout(feature, owner);
            for (int i = 0; i < BuildingRubble.LODS; i++) {
                building.place(owner, new RuinKey(i, layout), world, levelMask(i, i, BuildingRubble.LODS - 1));
            }
        } else {
            sink.beginStructure(feature);
            building.add(scene, tile, feature, doors);
            sink.endStructure(owner);
        }
    }
    private record Portal(String asset, String road, BoardTunnel.Bore bore) { }
    private final Map<Portal, RigidGlb.Data> portals = new HashMap<>();
    private final Map<Coords, List<BoardTunnel>> entrances = new HashMap<>();
    private record Asset(String path, BoardDecoration.Colours colours, String label, int parts) { }
    private final Map<Asset, List<ModelData>> objects = new HashMap<>();
    private final Map<String, String> missing = new HashMap<>();
    private List<ModelData> marker;
    private final Map<BoardWall.Layout, List<ModelData>> walls = new HashMap<>();
    private final List<List<Pending>> deferred = new ArrayList<>();
    private List<Pending> chunkObjects;
    private Map<String, Float> vents;
    private final List<GpuGeysers.Emitter> geysers = new ArrayList<>();
    private Map<Coords, BoundingBox> colonies;
    private List<GpuFungus.Emitter> spores;

    Map<Coords, List<BoardTunnel>> entrances() { return entrances; }
    Map<String, String> missing() { return Map.copyOf(missing); }
    List<GpuGeysers.Emitter> geysers() { return List.copyOf(geysers); }

    List<GpuFungus.Emitter> spores() {
        if (colonies == null) { return List.of(); }
        var sources = new ArrayList<GpuFungus.Emitter>(spores.size() + colonies.size());
        sources.addAll(spores);
        colonies.forEach((at, bounds) -> sources.add(GpuFungus.cloud(at, bounds)));
        return List.copyOf(sources);
    }

    private void fungus(Coords at, String asset, Matrix4 pose, BoundingBox bounds) {
        if (colonies == null) {
            colonies = new LinkedHashMap<>();
            spores = new ArrayList<>();
        }
        spores.addAll(GpuFungus.emitters(asset, pose));
        colonies.computeIfAbsent(at, ignored -> new BoundingBox().inf()).ext(bounds);
    }

    /** Match GpuGeysers.vent on the indexed CPU mesh. The mineral rim is higher than the liquid. */
    private static float vent(RigidGlb.Data source) {
        for (var mesh : source.meshes) {
            for (var part : mesh.parts) {
                if (!part.id.equals("geyser-water") && !part.id.equals("geyser-lava")) { continue; }
                float top = Float.NEGATIVE_INFINITY;
                for (short index : part.indices) {
                    top = Math.max(top, mesh.vertices[Short.toUnsignedInt(index) * RigidGlb.STRIDE + 2]);
                }
                if (Float.isFinite(top)) { return top; }
            }
        }
        return 0;
    }

    /** Bind a source once, at the near mesh's installed pose, independent of camera and LOD. */
    private void source(Coords at, String asset, RigidGlb.Data model, Matrix4 pose) {
        if (asset.startsWith(GpuGeysers.GEYSERS)) {
            if (vents == null) {
                vents = new HashMap<>();
            }
            float height = vents.computeIfAbsent(asset, ignored -> vent(model));
            var emitter = GpuGeysers.emitter(asset, pose, height);
            if (emitter != null) { geysers.add(emitter); }
        } else if (BoardFungus.asset(asset)) {
            var bounds = BoardModelBounds.bounds(asset);
            if (bounds != null) {
                placed.min.set(bounds[0], bounds[1], bounds[2]);
                placed.max.set(bounds[3], bounds[4], bounds[5]);
                placed.mul(pose);
                sink.light(at, asset, placed);
                if (BoardFungus.COVER.contains(asset)) { fungus(at, asset, pose, placed); }
            }
        }
    }

    static Map<Coords, List<VulkanBuildingPick>> supports(List<VulkanBuildingPick> buildings) {
        var supports = new HashMap<Coords, List<VulkanBuildingPick>>();
        for (var part : buildings) {
            supports.computeIfAbsent(part.owner(), ignored -> new ArrayList<>()).add(part);
        }
        return supports;
    }

    /** A drag and the installed placement sample the same supporting terrain, roofs and elevated routes. */
    static Matrix4 pose(BoardScene scene, Coords at, BoardScene.Feature feature,
          Map<Coords, BoardTacticalGeometry.Surface> terrain, Map<Coords, BoardBridge.Shape> bridges,
          Map<Coords, List<VulkanBuildingPick>> supports) {
        var object = feature.decoration();
        float x = BoardGeometry.centerX(at) + (float) object.x() * BoardGeometry.width();
        float y = BoardGeometry.centerY(at) + (float) object.y() * BoardGeometry.height();
        var owner = BoardDecorationSupport.receiving(scene, scene.tile(at), object, x, y);
        var surface = terrain.get(owner.coords());
        if (surface == null) { return null; }
        var faces = surface.faces();
        float z = BoardDecorationSupport.height(scene, feature,
              BoardSurface.sampleHeight(faces, x, y, BoardGeometry.groundZ(owner)), faces,
              bridges.get(owner.coords()), (name, px, py) -> support(supports.get(owner.coords()), name, px, py),
              x, y, owner) + feature.elevation() * BoardGeometry.level();
        return Float.isFinite(z) ? BoardFeatures.decorationTransform(at, feature, z) : null;
    }

    /** Resolve objects after all chunks have supplied their roofs and decks, including adjacent owners. */
    void decorations(BoardScene scene, Map<Coords, BoardTacticalGeometry.Surface> terrain,
          Map<Coords, BoardBridge.Shape> bridges, List<VulkanBuildingPick> buildings) {
        if (deferred.isEmpty()) { return; }
        var supports = supports(buildings);
        var lamps = new HashMap<String, List<RigidGlb.NightLight>>();
        for (var chunk : deferred) {
            sink.beginObjects();
            for (var item : chunk) {
                var at = item.at();
                var feature = item.feature();
                var tile = scene.tile(at);
                var object = feature.decoration();
                Matrix4 pose;
                if (object != null) {
                    pose = pose(scene, at, feature, terrain, bridges, supports);
                    if (pose == null) { continue; }
                } else {
                    float cx = BoardGeometry.centerX(at), cy = BoardGeometry.centerY(at);
                    var ground = terrain.get(at).faces();
                    if (BoardGroundCut.digs(feature.asset())) {
                        ground = ground.stream().filter(face -> face.finish() != BoardSurface.Finish.DUG).toList();
                    }
                    float base = BoardSurface.sampleHeight(ground, cx, cy, BoardGeometry.groundZ(tile), true);
                    if (BoardBridge.standing(tile) != null) {
                        float top = BoardBridge.top(bridges.get(at), cx, cy);
                        if (Float.isFinite(top)) { base = Math.max(base, top); }
                        else if (feature.kind() != BoardScene.FeatureKind.TREE) {
                            base = Math.max(base, BoardBridge.deckZ(tile));
                        }
                    }
                    base = Math.max(base, support(supports.get(at), null, cx, cy));
                    pose = BoardFeatures.authoredTransform(cx + feature.x() * BoardGeometry.hexScale(),
                          cy + feature.y() * BoardGeometry.hexScale(), base, BoardGroundCut.fitted(scene, tile, feature));
                }
                sink.feature(tile, feature);
                sink.object(at, object, pose);
                if (BoardFlag.ASSET.equals(feature.asset())) {
                    if (object != null) { sink.flag(at, object, pose, terrain); }
                    continue;
                }
                if (object != null && BoardBillboard.ASSET.equals(feature.asset())) {
                    float legs = BoardBillboardMesh.legs(object, tile.elevation());
                    for (int i = 0; i < 3; i++) {
                        var mesh = BoardBillboardMesh.data(object.billboard(), legs, i);
                        if (i == 0) { measure(object, mesh, pose); }
                        sink.add(at, mesh, pose, false, levelMask(i, i, 2));
                    }
                    continue;
                }
                var key = new Asset(feature.asset(), BoardGroundCut.colours(tile, feature),
                      BoardFeatures.label(tile, feature), feature.parts());
                // An upright, unmodified living plant can use the same gusts and LODs as a native stand.
                if (BoardWind.sways(key.path()) && key.colours().equals(BoardDecoration.Colours.NONE)
                      && key.label().isEmpty() && key.parts() == 0 && GpuTreeInstances.placeable(pose)) {
                    var plant = trees.computeIfAbsent(key.path(), this::tree);
                    if (plant != null) {
                        sink.tree(at, key.path(), plant.levels(), pose, placed.set(plant.bounds()).mul(pose));
                        continue;
                    }
                }
                var levels = objects.computeIfAbsent(key, this::object);
                var near = (RigidGlb.Data) levels.getFirst();
                boolean measured = object != null && !BoardRail.route(feature) && !key.path().startsWith(GpuGeysers.GEYSERS)
                      && !near.meshes.isEmpty() && near.nodes.size() > 0 && !foliage(near);
                int last = measured ? measure(object, near, pose) : 2;
                emit(at, key.path(), levels, pose, false, last);
                sink.nightLights(at, pose, lamps.computeIfAbsent(key.path(), this::nightLights));
            }
            sink.endObjects();
        }
        deferred.clear();
        chunkObjects = null;
        objects.clear();
    }

    /** Register the near mesh's world dimensions and return the coarsest level its size allows. */
    private int measure(BoardDecoration object, RigidGlb.Data near, Matrix4 pose) {
        var bounds = placed.set(sink.localBounds(near)).mul(pose);
        boolean small = TreeLod.small(bounds);
        sink.placed(object.id(), TreeLod.propSide(bounds, true), small);
        return small ? 3 : 2;
    }

    private void emit(Coords at, String path, List<ModelData> levels, Matrix4 pose, boolean baked) {
        emit(at, path, levels, pose, baked, 2);
    }

    /** Duplicate and empty LOD slots keep using the previous mesh through the next real transition. */
    private void emit(Coords at, String path, List<ModelData> levels, Matrix4 pose, boolean baked, int limit) {
        int last = Math.min(limit, levels.size() - 1);
        for (int level = 0; level <= last; ) {
            int end = endLevel(levels, level, last);
            var mesh = (RigidGlb.Data) levels.get(level);
            if (!mesh.meshes.isEmpty() && !mesh.nodes.isEmpty()) {
                sink.add(at, mesh, pose, baked, levelMask(level, end, last));
                if (level == 0) { source(at, path, mesh, pose); }
            }
            level = end + 1;
        }
    }

    private static Fitted fit(BoardScene.Tile tile, BoardScene.Feature feature, BoardSurface surface) {
        var owner = tile.coords();
        float x = BoardGeometry.centerX(owner) + feature.x() * BoardGeometry.hexScale();
        float y = BoardGeometry.centerY(owner) + feature.y() * BoardGeometry.hexScale();
        return new Fitted(owner, feature, x, y, surface.height(x, y));
    }

    /** File-backed structures and props use the drawn near mesh for scale, without a second glTF decode. */
    private void rigid(BoardScene.Tile tile, Fitted point) {
        var feature = point.feature();
        var key = new Asset(feature.asset(), BoardGroundCut.colours(tile, feature), BoardFeatures.label(tile, feature),
              feature.parts());
        var levels = objects.computeIfAbsent(key, this::object);
        if (levels.isEmpty() || levels.getFirst().nodes.isEmpty() || levels.getFirst().meshes.isEmpty()) { return; }
        var bounds = sink.localBounds((RigidGlb.Data) levels.getFirst());
        var at = tile.coords();
        float x = point.x(), y = point.y(), base = point.base();
        if (feature.kind() == BoardScene.FeatureKind.LIMB) {
            BoardPropPlacement.placeLimb(world, feature, x, y, base, bounds);
        } else {
            float height = BoardPropPlacement.sourceHeight(feature, bounds);
            if (!(height > 0)) { return; }
            BoardPropPlacement.placeProp(world, feature, x, y, base, height, bounds.min.z, 0, false);
        }
        sink.beginStructure(feature);
        emit(at, key.path(), levels, world, false);
        sink.endStructure(at);
    }

    private static List<ModelData> wall(BoardWall.Layout layout) {
        var result = new ArrayList<ModelData>(BoardWall.LODS);
        for (int lod = 0; lod < BoardWall.LODS; lod++) { result.add(BoardWall.model(layout, lod)); }
        return result;
    }

    private boolean foliage(String path) {
        var key = new Asset(path, BoardDecoration.Colours.NONE, "", 0);
        return foliage(objects.computeIfAbsent(key, this::object).getFirst());
    }

    private static boolean foliage(ModelData data) {
        for (var material : data.materials) {
            if (BoardFeatures.foliageMaterial(material.id)) { return true; }
        }
        return false;
    }

    private List<ModelData> object(Asset asset) {
        if (!missing.containsKey(asset.path())) {
            var source = RigidGlb.source(root, asset.path());
            if (source.file().isFile()) {
                try {
                    return load(asset, source);
                } catch (RuntimeException failure) {
                    missing.put(asset.path(), failure.toString());
                }
            } else { missing.put(asset.path(), "No model file " + source.file()); }
        }
        if (marker == null) { marker = List.of(GeneratedMesh.missing()); }
        return marker;
    }

    /** The lamps a placed model's file lights after dusk; a model that is missing has none. */
    private List<RigidGlb.NightLight> nightLights(String path) {
        return missing.containsKey(path) ? List.of() : RigidGlb.nightLights(RigidGlb.source(root, path).file());
    }

    private List<ModelData> load(Asset asset, RigidGlb.Source source) {
        var textureRoot = asset.path().startsWith("buildings/") ? root.getParentFile() : root;
        var levels = RigidGlb.loadLods(source, textureRoot.toPath());
        ModelData previous = null;
        for (var model : levels) {
            if (model == previous) { continue; }
            previous = model;
            RigidGlb.recolour(model, asset.colours());
            recolourEmission((RigidGlb.Data) model, asset.colours());
            GpuTrafficSignal.mark(asset.path(), (RigidGlb.Data) model);
            if (!asset.label().isEmpty()) { RigidGlb.label(model, asset.label()); }
            if (asset.parts() != 0) {
                for (int i = model.nodes.size() - 1; i >= 0; i--) {
                    if (!BoardGroundCut.shown(RigidGlb.part(model.nodes.get(i).id), asset.parts())) {
                        model.nodes.remove(i);
                    }
                }
            }
        }
        return levels;
    }

    /** The generators' glowing surfaces each occupy one slot. Apply model.vert's slot ratio in linear light. */
    private static void recolourEmission(RigidGlb.Data model, BoardDecoration.Colours colours) {
        if (colours.slots().isEmpty() || model.slots.length == 0 || model.ownGlows.isEmpty()) { return; }
        var slots = new HashMap<String, Integer>();
        for (var node : model.nodes) {
            GeneratedMesh.visit(model, node, new Matrix4(), (id, vertices, indices, frame, normals, mirror) -> {
                if (!model.ownGlows.containsKey(id)) { return; }
                for (short index : indices) {
                    int slot = model.slots[Short.toUnsignedInt(index)] - 1;
                    slots.merge(id, slot, (a, b) -> a.equals(b) ? a : -1);
                }
            });
        }
        for (var material : model.materials) {
            int slot = slots.getOrDefault(material.id, -1);
            if (slot < 0 || slot >= model.colourSlots.size() || material.emissive == null) { continue; }
            String value = colours.slot(slot);
            if (value == null) { continue; }
            var from = GpuColor.linear(Color.valueOf(model.colourSlots.get(slot).colour()));
            var to = GpuColor.linear(Color.valueOf(value));
            material.emissive.mul(to.r / Math.max(from.r, 1e-4f), to.g / Math.max(from.g, 1e-4f),
                  to.b / Math.max(from.b, 1e-4f), 1);
        }
    }

    private static float support(List<VulkanBuildingPick> parts, String receiver, float x, float y) {
        float z = Float.NEGATIVE_INFINITY;
        if (parts != null) {
            for (var part : parts) {
                if (receiver == null || receiver.equals(part.receiver())) { z = Math.max(z, part.support(x, y)); }
            }
        }
        return z;
    }

    /** Editor revisions may share the decoded local meshes. Each load still resolves placements and materials. */
    record Tree(VulkanModel[] levels, BoundingBox bounds, RigidGlb.Source source, FileTime modified, long length) {
        long bytes() {
            // The file size also covers embedded texture payloads. Missing LODs alias the previous mesh.
            long bytes = length;
            VulkanModel last = null;
            for (var model : levels) {
                if (model != last) { bytes += model.bytes(); }
                last = model;
            }
            return bytes;
        }
    }
    private sealed interface Component { }
    private record PieceKey(int level, String name) implements Component { }
    private record DoorKey(int level, GpuBuilding.Recipe recipe) implements Component { }
    private record SlabKey(GpuBuilding.Recipe recipe, VulkanBrokenSlabs damage) implements Component { }
    private record RuinKey(int level, BuildingRubble layout) implements Component { }
    private record KitKey(String asset, float scale) { }
    private record KitModels(ConnectedKit.Kit kit, Map<Component, VulkanModel.Parts> parts) { }

    /** Only the preceding revision's local geometry. Poses, picking and fall records belong to the new scene. */
    static final class Models {
        private final Map<String, Tree> trees = new HashMap<>();
        private final Map<KitKey, KitModels> kits = new HashMap<>();
    }

    private final File root = new File(Configuration.dataDir(), "models/board");
    private final Models previous;
    private final Map<String, Tree> trees = new LinkedHashMap<>();
    private final Map<String, FloatArray> rubble = new HashMap<>();
    private final Map<String, BoardPlantColony.Roots> roots = new HashMap<>();
    private final Map<BoardRail.Layout, RigidGlb.Data> rails = new HashMap<>();
    private final Map<PieceKey, RigidGlb.Data> machines = new HashMap<>();
    private final Map<KitKey, Building> buildings = new LinkedHashMap<>();
    private final Matrix4 world = new Matrix4(), module = new Matrix4();
    private final BoundingBox placed = new BoundingBox();
    private final Sink sink;

    VulkanProps(Sink sink, Models previous) {
        this.sink = sink;
        this.previous = previous == null ? new Models() : previous;
    }

    /** Remove the models we keep from the set of picks that need standalone positions. */
    Models retain(long room, Set<VulkanModel> standalone) {
        var retained = new Models();
        // A city's floor outlines cost far more to intersect than an equivalent amount of static mesh
        // data costs to decode. Keep those and the clipped facades before larger interchangeable assets.
        for (var type : List.of(SlabKey.class, DoorKey.class, RuinKey.class, PieceKey.class)) {
            for (var entry : buildings.entrySet()) {
                var building = entry.getValue();
                for (var item : building.parts.entrySet()) {
                    if (!type.isInstance(item.getKey())) { continue; }
                    long size = 256L + item.getValue().bytes();
                    if (size <= room) {
                        var kit = retained.kits.computeIfAbsent(entry.getKey(),
                              key -> new KitModels(building.kit, new HashMap<>()));
                        var part = item.getValue();
                        kit.parts().put(item.getKey(), part);
                        standalone.remove(part.shape());
                        standalone.remove(part.support());
                        room -= size;
                    }
                }
            }
        }
        for (var entry : trees.entrySet()) {
            long size = entry.getValue().bytes();
            if (size <= room) {
                retained.trees.put(entry.getKey(), entry.getValue());
                for (var model : entry.getValue().levels()) { standalone.remove(model); }
                room -= size;
            }
        }
        return retained;
    }

    void preview(BoardScene scene, PreparedTerrain prepared, List<Coords> owners) {
        beginChunk();
        collect(scene, prepared, owners, null, null, null);
    }

    void preview(Coords owner, BoardScene.Feature feature) {
        deferred.add(List.of(new Pending(owner, feature)));
    }

    /** Route ghosts only need the geometry. The installed floor uses the approach road's world-space material. */
    private RigidGlb.Data portal(Portal key, GpuAssets assets) {
        var model = key.bore().model(root, key.asset());
        // These two parts have greyscale lighting in red. Keep local depth in green before wide portals
        // have their placement baked, so the daylight on the lining, floor and road paint stays aligned.
        for (var mesh : model.meshes) {
            for (var part : mesh.parts) {
                if (!part.id.equals("tunnel-floor") && !part.id.equals("tunnel-lining")) { continue; }
                for (short index : part.indices) {
                    int i = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                    mesh.vertices[i + 7] = mesh.vertices[i + 1];
                }
            }
        }
        if (assets != null) {
            for (int i = 0; i < model.materials.size(); i++) {
                if ("tunnel-floor".equals(model.materials.get(i).id)) {
                    model.materials.remove(i);
                    RigidGlb.boardMaterial(model, "tunnel-floor", key.road());
                    model.boardUVs.put("tunnel-floor", BoardRelief.detailMetres(1) * assets.roadCoverage(key.road()));
                    break;
                }
            }
        }
        return model;
    }

    /** The opposite road can change three hexes away. Refit the bore and its road shading together. */
    private void tunnels(BoardScene scene, BoardScene.Tile tile, GpuAssets assets, Section section) {
        var mouths = BoardTunnel.entrances(scene, tile);
        if (mouths.isEmpty()) { return; }
        var owner = tile.coords();
        if (section != null) { section.structures.add(new Entrance(owner)); }
        entrances.put(owner, mouths);
        for (var tunnel : mouths) {
            var key = new Portal(tunnel.asset(), GpuRoads.texture(tunnel.kind()), tunnel.bore());
            var model = portals.computeIfAbsent(key, k -> portal(k, assets));
            sink.add(owner, model, tunnel.transform(), false, 0);
        }
    }

    /** Decoration LOD and culling use the whole chunk, regardless of how many hexes were retained. */
    void beginChunk() { chunkObjects = null; }

    private void defer(List<Pending> objects) {
        if (objects == null) { return; }
        if (chunkObjects == null) {
            chunkObjects = new ArrayList<>();
            deferred.add(chunkObjects);
        }
        chunkObjects.addAll(objects);
    }

    /** Retain only sections that can be fully replayed. Missing vegetation must retry placement next time. */
    boolean collect(BoardScene scene, PreparedTerrain prepared, List<Coords> owners, Planting planting,
          GpuAssets assets, Section section) {
        boolean routes = planting == null;
        boolean complete = true;
        List<Pending> pending = null;
        for (Coords owner : owners) {
            var surface = prepared.surfaces().get(owner);
            if (surface == null) { continue; }
            var tile = scene.tile(owner);
            // Match the wall cut exactly, including raised bridge decks and widened road/rail corridors.
            if (tile.roadExits() != 0 || tile.deckRoadExits() != 0) {
                tunnels(scene, tile, assets, section);
            }
            if (!routes) {
                GpuGeysers.addLava(geysers, scene, surface);
                // Picking and support use these same fitted pieces, including the stacked logs after clearing.
                for (var piece : surface.roughModels()) {
                    complete = false;
                    var key = new Asset(piece.asset(), BoardDecoration.Colours.NONE, "", 0);
                    emit(owner, key.path(), objects.computeIfAbsent(key, this::object), piece.transform(), false);
                }
            }
            if (!routes && !surface.columns() && planting.field(tile)) {
                for (var shrub : surface.relief.shrubs()) { complete &= plant(owner, shrub.asset(), shrub.transform()); }
            }
            if (!routes && !surface.columns() && tile.surface() == BoardScene.Surface.FUNGUS) {
                var faces = new ArrayList<>(surface.faces);
                var sculpt = prepared.sculpts().get(owner);
                if (sculpt != null) { faces.addAll(sculpt.walls()); }
                else { prepared.walls().getOrDefault(owner, Map.of()).values().forEach(faces::addAll); }
                for (var shelf : BoardFungus.cliffs(scene, tile, faces)) {
                    complete &= plant(owner, shelf.asset(), shelf.transform());
                }
            }
            BoardPlantColony colony = null;
            var features = routes ? tile.features() : planting.features(tile);
            for (var feature : BoardFeatures.fittedControls(scene, tile, features)) {
                if (routes && !TerrainRoutes.routeFeature(tile, feature)) { continue; }
                if (feature.decoration() != null && feature.decoration().kind().equals("decal")) { continue; }
                if (surface.columns() && !BoardFeatures.columnFeature(tile, feature, this::foliage)) { continue; }
                sink.feature(tile, feature);
                if (GpuAuthoredBuilding.supports(feature)) {
                    complete = false;
                    var layout = GpuAuthoredBuilding.layout(scene, tile, feature);
                    sink.beginStructure(feature);
                    authored(scene, prepared.authored().get(layout));
                    sink.endStructure(owner);
                    continue;
                }
                if (feature.decoration() != null || feature.authoredPlacement()) {
                    if (BoardRail.route(feature)) {
                        complete = false;
                        var layout = BoardRail.layout(scene, tile, feature, surface, prepared.bridgeShapes()::get);
                        var model = rails.computeIfAbsent(layout, BoardRail::model);
                        if (model != null) {
                            // The layout includes the grade, bridge approaches and inset road crossings.
                            float scale = BoardGeometry.hexScale();
                            world.setToTranslation(BoardGeometry.centerX(owner), BoardGeometry.centerY(owner),
                                  BoardRail.level(tile, feature) * BoardGeometry.level()).scale(scale, scale, scale);
                            sink.add(owner, model, world, true, 0);
                        }
                        continue;
                    }
                    if (pending == null) { pending = new ArrayList<>(); }
                    pending.add(new Pending(owner, feature));
                    continue;
                }
                boolean scatter = feature.kind() == BoardScene.FeatureKind.SCATTER;
                if (scatter && !BoardScatter.plantable(tile, surface, feature)) { continue; }
                if (feature.buildingRubble()) {
                    place(owner, feature, surface, 1, true);
                    modular(scene, tile, feature, KitDoors.Layout.NONE, section);
                } else if (scatter && feature.asset().equals("scatter-plant")) {
                    var support = prepared.plantSupports().getOrDefault(owner, surface);
                    var transform = GpuScatter.bush(tile, support, feature);
                    if (transform != null) { complete &= plant(owner, BoardScatter.plantAsset(tile.surface()), transform); }
                } else if (BoardIndustrial.supports(feature)) {
                    complete = false;
                    sink.beginStructure(feature);
                    place(owner, feature, surface, 1, false);
                    industrial(owner, BoardIndustrial.layout(scene, tile));
                    sink.endStructure(owner);
                } else if (feature.kind() == BoardScene.FeatureKind.BUILDING && BoardWall.supports(feature.asset())) {
                    complete = false;
                    var layout = BoardWall.layout(scene, tile, feature);
                    sink.beginStructure(feature);
                    place(owner, feature, surface, 1, true);
                    emit(owner, feature.asset(), walls.computeIfAbsent(layout, VulkanProps::wall), world, true);
                    sink.endStructure(owner);
                } else if (feature.kind() == BoardScene.FeatureKind.BUILDING
                      && BoardMultiHexBuilding.supports(feature.asset())) {
                    complete = false;
                    sink.beginStructure(feature);
                    place(owner, feature, surface, 1, true);
                    var layout = BoardMultiHexBuilding.layout(scene, tile, feature);
                    multiHex(owner, layout, !surface.columns() && !feature.ruined());
                    sink.endStructure(owner);
                } else if (feature.kind() == BoardScene.FeatureKind.BUILDING && GpuBuilding.kitAsset(feature.asset())
                      && TilesetScenery.customBuildingFile(feature.asset()).isFile()) {
                    place(owner, feature, surface, 1, true);
                    modular(scene, tile, feature, KitDoors.layout(scene, tile, feature, prepared.surfaces()), section);
                } else if (feature.kind() == BoardScene.FeatureKind.BUILDING
                      || feature.kind() == BoardScene.FeatureKind.FUEL_TANK
                      || feature.kind() == BoardScene.FeatureKind.INDUSTRIAL || BoardFeatures.mobileGear(feature.asset())) {
                    complete = false;
                    rigid(tile, fit(tile, feature, surface));
                } else if (!surface.columns() && (feature.kind() == BoardScene.FeatureKind.LIMB
                      || feature.kind() == BoardScene.FeatureKind.METAL
                      && BoardMetalDeposits.accepts(scene, tile, surface, feature))) {
                    var point = fit(tile, feature, surface);
                    if (section != null) { section.structures.add(point); }
                    rigid(tile, point);
                } else if (feature.kind() == BoardScene.FeatureKind.TREE || scatter) {
                    var tree = trees.computeIfAbsent(feature.asset(), this::tree);
                    if (tree == null) { complete = false; continue; }
                    var support = prepared.plantSupports().getOrDefault(owner, surface);
                    if (!routes && !scatter && BoardFeatures.rigid(feature.asset())) {
                        if (colony == null) {
                            colony = new BoardPlantColony(scene, tile,
                                  next -> prepared.plantSupports().getOrDefault(next.coords(), support));
                        }
                        // A speculative section must not replay a pose whose installation was cancelled.
                        int count = planting.added.size();
                        boolean visible = placeColony(planting, colony, tile, feature, tree, support);
                        complete &= count == planting.added.size();
                        if (!visible) { continue; }
                    } else {
                        place(owner, feature, support, tree.bounds().getDepth(), false);
                    }
                    placed.set(tree.bounds()).mul(world);
                    if (scatter) {
                        var base = world.getTranslation(new Vector3());
                        if (surface.relief.obstructed(base, Math.max(placed.getWidth(), placed.getHeight()) * .5f,
                              placed.getDepth()) || !surface.relief.visibleScatter(base, placed.getDepth())) { continue; }
                    }
                    sink.tree(owner, feature.asset(), tree.levels(), world, placed);
                    if (BoardFungus.COVER.contains(feature.asset())) { fungus(owner, feature.asset(), world, placed); }
                }
            }
            sink.feature(tile, null);
        }
        defer(pending);
        if (section != null) { section.objects = pending; }
        return complete;
    }

    /** A rejected pose stays rejected even after a neighbour disappears. New decisions are provisional. */
    private boolean placeColony(Planting planting, BoardPlantColony colony, BoardScene.Tile tile, BoardScene.Feature feature,
          Tree tree, BoardSurface support) {
        var saved = planting.poses.getOrDefault(tile.coords(), Map.of()).get(feature);
        if (saved != null) {
            if (saved.isEmpty()) { return false; }
            world.set(saved.orElseThrow());
            colony.retain(feature, tree.bounds(), world, tile.elevation());
            return true;
        }
        var root = BoardPlantColony.rooted(feature.asset())
              ? roots.computeIfAbsent(feature.asset(), asset -> roots(asset, tree)) : null;
        boolean placed = colony.place(feature, tree.bounds(), root, support, world);
        if (planting.fields != null) {
            var pose = placed ? Optional.of(new Matrix4(world)) : Optional.<Matrix4>empty();
            planting.added.add(new Planting.Placement(tile.coords(), feature, pose));
        }
        return placed;
    }

    private static BoardPlantColony.Roots roots(String asset, Tree tree) {
        var roots = new BoardPlantColony.Roots(asset, tree.bounds());
        roots.include(tree.levels()[0].vertices(), 0, RigidGlb.STRIDE);
        return roots;
    }

    /** The slice has already been rotated, scaled, elevated and clipped to its cell in model units. */
    private void authored(BoardScene scene, GpuAuthoredBuilding.Prepared slice) {
        if (slice == null || slice.levels().getFirst().meshes.isEmpty()) { return; }
        var layout = slice.layout();
        var at = layout.cell();
        float scale = BoardGeometry.hexScale();
        world.setToTranslation(BoardGeometry.centerX(at), BoardGeometry.centerY(at), 0).scale(scale, scale, scale);
        var levels = slice.levels();
        int last = Math.min(2, levels.size() - 1);
        VulkanModel shell = null, floors = null;
        for (int first = 0; first <= last; ) {
            int end = endLevel(levels, first, last);
            int mask = VulkanLod.authored(levelMask(first, end, last));
            var model = sink.unique(at, (RigidGlb.Data) levels.get(first), world, mask);
            if (first == 0) { shell = model; }
            first = end + 1;
        }
        if (!slice.floors().isEmpty() && GpuAuthoredBuilding.open(scene, layout)) {
            var damage = VulkanBrokenSlabs.of(scene, scene.tile(at));
            // The original shell already encloses every room above the lost wing. Its generated
            // floor rims would poke through recessed cladding. Retain those levels for picking.
            int visible = damage == null ? slice.floors().size() : damage.openings().stream()
                  .mapToInt(VulkanBrokenSlabs.Opening::end).max().orElseThrow();
            var slabs = new Floors(damage, visible);
            for (int i = 0; i < slice.floors().size(); i++) {
                var body = slice.bodies().get(i);
                slabs.add(i, GpuAuthoredBuilding.floorHeight(layout, i), slice.floors().get(i), body,
                      GpuBuildingInterior.area(body));
            }
            var model = slabs.models();
            if (model != null) {
                sink.add(at, model, world, VulkanLod.FLOORS);
                floors = model.support();
            }
        }
        sink.authored(layout, world, shell, layout.height() == 0 ? null : slice.roof(), floors);
    }

    /** Write one set of floors for the whole stack. Only damaged openings need a separate display mesh. */
    private static final class Floors {
        private final VulkanBrokenSlabs damage;
        private final VulkanMeshWriter mesh = new VulkanMeshWriter(6);
        private final GeneratedMesh plain = new GeneratedMesh();
        private final GeneratedMesh broken;
        private final int visible;

        Floors(VulkanBrokenSlabs damage, int visible) {
            this.damage = damage;
            this.visible = visible;
            broken = damage == null ? null : new GeneratedMesh();
        }

        void add(int level, float z, List<Vector3> top, List<Vector3> body, Area outline) {
            if (top.isEmpty()) { return; }
            mesh.clear();
            GpuBuildingInterior.floor(mesh, top, body, outline, z);
            var triangles = plain.triangles("floors", mesh.indices.size / 3);
            int first = triangles.size;
            for (int j = 0; j < mesh.indices.size; j++) {
                int source = mesh.indices.items[j] * mesh.stride();
                triangles.addAll(mesh.vertices.items, source, mesh.stride());
                triangles.add(1, 1, 1, 1);
                triangles.add(0, 0);
            }
            if (damage != null && level < visible && !damage.floor(broken, mesh, top, body, outline, level, z)) {
                broken.triangles("floors", mesh.indices.size / 3).addAll(triangles.items, first, triangles.size - first);
            }
        }

        private static RigidGlb.Data material() {
            var source = new RigidGlb.Data();
            RigidGlb.plainMaterial(source, "floors", new Color(.58f, .56f, .52f, 1), .85f);
            return source;
        }

        RigidGlb.Data data() {
            return plain.parts.isEmpty() ? null : plain.data("building-floors", material());
        }

        VulkanModel.Parts models() {
            if (plain.parts.isEmpty()) { return null; }
            var source = material();
            var support = VulkanModel.generated(plain, source);
            if (broken == null || broken.parts.isEmpty()) { return new VulkanModel.Parts(support, null); }
            broken.materials(source, Map.of());
            return new VulkanModel.Parts(VulkanModel.generated(broken, source), null, support);
        }
    }

    /** Keep a visible slice when a coarser model has no triangles in this cell. */
    private static int endLevel(List<? extends ModelData> levels, int first, int last) {
        int end = first;
        while (end < last) {
            var next = levels.get(end + 1);
            if (next != levels.get(first) && !next.meshes.isEmpty()) { break; }
            end++;
        }
        return end;
    }

    private static int levelMask(int first, int end, int last) {
        int mask = first == 0 ? VulkanLod.NEAR | VulkanLod.FINE : 0;
        if (first <= 1 && (end >= 1 || end == last)) { mask |= VulkanLod.MIDDLE; }
        if (first <= 2 && (end >= 2 || end == last)) { mask |= VulkanLod.FAR; }
        if (end == last) { mask |= VulkanLod.MACHINES; }
        return mask;
    }

    private void multiHex(Coords owner, BoardMultiHexBuilding.Layout layout, boolean garden) {
        int last = BoardMultiHexBuilding.LODS - 1;
        var near = BoardMultiHexBuilding.near(layout);
        var glass = near.glass();
        sink.unique(owner, near.opaque(), world, levelMask(0, 0, last));
        for (int lod = 1; lod <= last; lod++) {
            sink.unique(owner, BoardMultiHexBuilding.model(layout, lod), world, levelMask(lod, lod, last));
        }
        if (glass == null) { return; }
        sink.glass(owner, glass, world);
        if (!garden) { return; }
        // The dome owns these trees. Anchor them to its deck so the outdoor terrain cannot move them.
        for (var tree : BoardMultiHexBuilding.gardenTrees(owner, layout)) {
            var plant = trees.computeIfAbsent(tree.species(), this::tree);
            if (plant == null) { continue; }
            module.set(world).translate(tree.x(), tree.y(), tree.z()).rotate(Vector3.Z, tree.rotation())
                  .scale(tree.scale(), tree.scale(), tree.height() / plant.bounds().getDepth())
                  .translate(0, 0, -plant.bounds().min.z);
            sink.tree(owner, tree.species(), plant.levels(), module, placed.set(plant.bounds()).mul(module));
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

    boolean plant(Coords owner, String asset, Matrix4 transform) {
        var plant = trees.computeIfAbsent(asset, this::tree);
        if (plant == null) { return false; }
        sink.tree(owner, asset, plant.levels(), transform, placed.set(plant.bounds()).mul(transform));
        return true;
    }

    private Tree tree(String asset) {
        if (missing.containsKey(asset)) { return null; }
        var thresholds = TreeLod.pixels(asset);
        var bounds = thresholds == TreeLod.SCATTER ? null : BoardModelBounds.bounds(asset);
        if (bounds == null && thresholds != TreeLod.SCATTER) { return null; }
        var source = RigidGlb.source(root, asset);
        BasicFileAttributes file;
        try {
            file = Files.readAttributes(source.file().toPath(), BasicFileAttributes.class);
        } catch (IOException unavailable) {
            return null;
        }
        if (!file.isRegularFile()) { return null; }
        var previous = this.previous.trees.get(asset);
        if (previous != null && previous.source().equals(source)
              && previous.modified().equals(file.lastModifiedTime()) && previous.length() == file.size()) {
            return previous;
        }
        List<ModelData> levels;
        try {
            levels = RigidGlb.loadLods(source, root.toPath());
        } catch (RuntimeException failure) {
            // Authored trees will use the ordinary object fallback. An unavailable scatter is retried next build.
            missing.put(asset, failure.toString());
            return null;
        }
        var models = new VulkanModel[thresholds.length];
        for (int i = 0; i < models.length; i++) {
            models[i] = i > 0 && levels.get(i) == levels.get(i - 1) ? models[i - 1]
                  : VulkanModel.from((RigidGlb.Data) levels.get(i));
        }
        // Keep the same bounds at every level, including when a tree spans two levels.
        return new Tree(models, bounds == null ? models[0].box() : new BoundingBox(new Vector3(bounds[0], bounds[1], bounds[2]),
              new Vector3(bounds[3], bounds[4], bounds[5])), source, file.lastModifiedTime(), file.size());
    }

    private void place(Coords owner, BoardScene.Feature feature, BoardSurface surface, float height, boolean assembled) {
        float x = BoardGeometry.centerX(owner) + feature.x() * BoardGeometry.hexScale();
        float y = BoardGeometry.centerY(owner) + feature.y() * BoardGeometry.hexScale();
        if (BoardPlanting.naturalPlant(feature)) {
            var spot = surface.relief.treeSpot(feature, x, y, BoardRelief.metres(BoardRelief.TREE_ROOM));
            x = spot[0];
            y = spot[1];
        }
        BoardPropPlacement.placeProp(world, feature, x, y, surface.height(x, y), height, 0, 0, assembled);
    }

    private final class Building {
        private final ConnectedKit.Kit kit;
        private final boolean junctions;
        private final Map<Component, VulkanModel.Parts> retained;
        private final Map<Component, VulkanModel.Parts> parts = new LinkedHashMap<>();
        private BoardKitGeometry geometry;

        Building(KitKey key) {
            kit = GpuBuilding.kit(key.asset(), key.scale());
            junctions = GpuBuilding.hasJunctions(kit);
            // Reloading an authored or generated kit publishes a new source, even under the same file name.
            var saved = previous.kits.get(key);
            retained = saved != null && saved.kit() == kit ? saved.parts() : Map.of();
        }

        void add(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature, KitDoors.Layout doors) {
            int height = Math.round(feature.height());
            var recipe = GpuBuilding.recipe(kit, junctions, height, ConnectedKit.reach(scene, tile, height),
                  GpuBuilding.seed(tile, feature), tile.cover().interiors(), HexAppearance.steppedBuilding(tile.appearance()),
                  ConnectedKit.corners(scene, tile), doors, feature.ruin());
            int last = Math.min(2, kit.lods().size() - 1);
            for (int first = 0; first <= last; ) {
                int end = endLevel(kit.lods(), first, last);
                add(tile.coords(), recipe, first, levelMask(first, end, last));
                first = end + 1;
            }
            if (recipe.interiors() != BuildingInteriors.NO && !BoardWall.building(tile.cover(), feature)
                  && ConnectedKit.open(scene, tile, height)) {
                place(tile.coords(), new SlabKey(recipe, VulkanBrokenSlabs.of(scene, tile)), world, VulkanLod.FLOORS);
            }
        }

        private Floors interior(SlabKey key) {
            if (geometry == null) { geometry = new BoardKitGeometry(kit); }
            var recipe = key.recipe();
            var storeys = geometry.volumes(recipe, GpuBuilding.placements(kit, recipe, 0));
            var slabs = new Floors(key.damage(), recipe.floors());
            for (int i = 0; i < recipe.floors(); i++) {
                var storey = storeys.get(i);
                slabs.add(i, GpuBuildingInterior.height(i, GpuBuilding.LEVEL_HEIGHT),
                      storey.triangles(), storey.triangles(), storey.outline());
            }
            return slabs;
        }

        private void add(Coords owner, GpuBuilding.Recipe recipe, int level, int mask) {
            if (!recipe.doors().isEmpty()) {
                place(owner, new DoorKey(level, recipe), world, mask);
                return;
            }
            for (var part : GpuBuilding.placements(kit, recipe, level)) {
                place(owner, new PieceKey(level, part.node()), module.set(world).mul(part.matrix()), mask);
            }
        }

        private void place(Coords owner, Component key, Matrix4 pose, int mask) {
            boolean baked = key instanceof SlabKey || key instanceof RuinKey;
            if (!GpuTreeInstances.instanceable(pose)) {
                // The scene bakes uneven stretches into an individual model.
                var source = build(key);
                if (source != null) { sink.add(owner, source, pose, baked, mask); }
                return;
            }
            var model = parts.computeIfAbsent(key, component -> {
                var saved = retained.get(component);
                if (saved != null) { return saved; }
                if (component instanceof RuinKey ruin) {
                    var mesh = new GeneratedMesh(ruin.level(), rubble);
                    return new VulkanModel.Parts(VulkanModel.rubble(ruin.layout(), mesh), null);
                }
                if (component instanceof SlabKey slab) { return interior(slab).models(); }
                if (component instanceof DoorKey door) { return VulkanModel.Parts.of(walls(door)); }
                var source = build(component);
                return source == null ? null : VulkanModel.Parts.of(source, new Matrix4());
            });
            if (model != null) { sink.add(owner, model, pose, mask); }
        }

        private RigidGlb.Data build(Component key) {
            return switch (key) {
                case RuinKey ruin -> ruin.layout().model(ruin.level());
                case SlabKey slab -> interior(slab).data();
                case PieceKey part -> piece(part);
                case DoorKey door -> walls(door).bake();
            };
        }

        private GeneratedMesh.Assembly walls(DoorKey door) {
            return KitDoors.assemble(kit, door.level(), GpuBuilding.placements(kit, door.recipe(), door.level()),
                  door.recipe().doors(), kit.lods().getFirst().id + "-doored-lod" + door.level());
        }

        /** Borrow the selected node and its mesh buffers. The model loader applies the authored node frame. */
        private RigidGlb.Data piece(PieceKey key) {
            var source = kit.lods().get(key.level());
            String name = key.name();
            var node = kit.node(key.level(), name);
            for (var part : node.parts) {
                if (part.materialId.endsWith(GeneratedMesh.BUILDING_FLOOR)) { continue; }
                var model = new RigidGlb.Data();
                model.id = name;
                model.inheritMaterials(source);
                model.materials.addAll(source.materials);
                model.borrowMeshes(source);
                model.nodes.add(node);
                return model;
            }
            return null;
        }
    }
}
