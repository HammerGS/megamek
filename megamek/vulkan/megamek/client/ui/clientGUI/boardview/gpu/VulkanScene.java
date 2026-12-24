/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.function.BiConsumer;

import megamek.common.board.BoardBillboard;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.FloatArray;
import org.megamek.render.InstancePass;
import org.megamek.render.IntArray;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanGeometry;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanUploads;
import org.megamek.render.vulkan.VulkanWireframe;

/** One CPU revision of the board. Its graphics arrays can be released after staging. */
final class VulkanScene implements VulkanGround.Sink, VulkanProps.Sink, VulkanRoads.Sink, VulkanWater.Sink {
    record Picking(BoardScene scene, Map<Coords, BoardTacticalGeometry.Surface> surfaces,
          Map<Coords, BoardBridge.Shape> bridges, List<VulkanBuildingPick> buildings, float floor, TerrainSettings settings,
          List<VulkanBuildingPick.Group> structures, VulkanEditorObjects objects, Map<String, String> missing,
          boolean classic, boolean hasLimbs) {
        Picking(BoardScene scene, Map<Coords, BoardTacticalGeometry.Surface> surfaces, Map<Coords, BoardBridge.Shape> bridges,
              List<VulkanBuildingPick> buildings, float floor, TerrainSettings settings) {
            this(scene, surfaces, bridges, buildings, floor, settings, VulkanBuildingPick.groups(buildings), null,
                  Map.of(), false, scene.tiles().stream().anyMatch(BoardScene.Tile::hasLimb));
        }

        record Pointed(BoardGeometry.Hit surface, BoardGeometry.Hit floor) { }

        /** Keep the scene's column-major order for equal-depth picks. Include the same overhang as BoardGeometry
         * and its small retry offset for rays on a seam. */
        List<BoardScene.Tile> nearby(BoundingBox area) {
            float width = BoardGeometry.width(), height = BoardGeometry.height();
            float pitch = width * .75f, margin = BoardRelief.overhang() + .002f * BoardGeometry.hexScale();
            int left = Math.max(0, (int) Math.ceil((area.min.x - width - margin) / pitch));
            int right = Math.min(scene.width() - 1, (int) Math.floor((area.max.x + margin) / pitch));
            var result = new ArrayList<BoardScene.Tile>();
            for (int x = left; x <= right; x++) {
                float stagger = (x & 1) * height * .5f;
                int top = Math.max(0, (int) Math.ceil((-area.max.y - height - stagger - margin) / height));
                int bottom = Math.min(scene.height() - 1, (int) Math.floor((-area.min.y - stagger + margin) / height));
                for (int y = top; y <= bottom; y++) { result.add(scene.tile(x, y)); }
            }
            return result;
        }

        private BoardGeometry.Hit ground(Ray ray) {
            return BoardGeometry.hit(scene, ray, BoardGeometry.rayCandidates(scene, ray), floor, surfaces::get);
        }

        BoardGeometry.Hit hit(Ray ray) {
            return hit(ray, null);
        }

        /**
         * {@code struck}, when given, receives the model part the hit lies on. A fresh one stays empty on the terrain or
         * a bridge.
         */
        BoardGeometry.Hit hit(Ray ray, VulkanBuildingPick.Struck struck) {
            return structures(ray, ground(ray), VulkanBuildingPick.Query.IMPACT, null, struck);
        }

        /** UnitAttack performs the exact endpoint check. Limit expensive surface and model tests to this flight. */
        BoardGeometry.Hit segment(Ray ray, float length) {
            var end = ray.getEndPoint(new Vector3(), length);
            // Even a near-zero segment can reach sqrt(.001) farther under UnitAttack's squared-distance test.
            var area = new BoundingBox().inf().ext(ray.origin).ext(end, .04f);
            var ground = BoardGeometry.hit(scene, ray, nearby(area), floor, surfaces::get);
            return structures(ray, ground, VulkanBuildingPick.Query.IMPACT, area);
        }

        Pointed pointed(Ray ray) {
            var ground = ground(ray);
            var surface = structures(ray, ground, VulkanBuildingPick.Query.SELECTION, null);
            // A pier or antenna can stand in front of another hex. Both rays share the terrain intersection.
            var support = buildings.isEmpty() && (surface == null || !"bridge".equals(surface.receiver()))
                  ? surface : structures(ray, ground, VulkanBuildingPick.Query.FLOOR, null);
            return new Pointed(surface, support);
        }

        BoardGeometry.Hit placement(Ray ray) {
            return structures(ray, ground(ray), VulkanBuildingPick.Query.PLACEMENT, null);
        }

        /** Honor ground and tree crown occlusion but allow the editor to grab a submerged object through clear water. */
        VulkanEditorObjects.Item decoration(Ray ray) {
            if (objects == null) { return null; }
            var bed = BoardGeometry.hit(scene, ray, BoardGeometry.rayCandidates(scene, ray), floor, null,
                  surfaces::get, true);
            var struck = new VulkanBuildingPick.Struck();
            var surface = structures(ray, bed, VulkanBuildingPick.Query.IMPACT, null, struck);
            var item = objects.nearest(ray, struck.part, surface);
            // A crown can only hide what was found. A decal in front of the crown still takes the pick.
            var front = item == null ? surface : objects.plant(this, ray, surface);
            return front == surface ? item : objects.nearest(ray, null, front);
        }

        private BoardGeometry.Hit structures(Ray ray, BoardGeometry.Hit nearest, VulkanBuildingPick.Query query,
              BoundingBox area) {
            return structures(ray, nearest, query, area, null);
        }

        private BoardGeometry.Hit structures(Ray ray, BoardGeometry.Hit nearest, VulkanBuildingPick.Query query,
              BoundingBox area, VulkanBuildingPick.Struck struck) {
            boolean visible = query != VulkanBuildingPick.Query.FLOOR;
            for (var entry : bridges.entrySet()) {
                if (area != null && !area.intersects(entry.getValue().bounds())) { continue; }
                var span = entry.getValue().pick(scene, entry.getKey(), ray, visible,
                      nearest == null ? Float.POSITIVE_INFINITY : nearest.distance());
                if (span != null) { nearest = span; }
            }
            var parts = objects == null ? buildings : objects.parts(this);
            for (var group : objects == null ? structures : objects.groups(this)) {
                if (area == null || area.intersects(group.bounds())) {
                    nearest = group.pick(scene, parts, ray, query, nearest, struck);
                }
            }
            return nearest;
        }
    }

    record Batch(float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
          int[] commands, VulkanWireframe wire, VulkanGeometry geometry) {
        Batch(float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
              int[] commands, VulkanWireframe wire) {
            this(vertices, indices, instances, jobs, parts, bounds, commands, wire, null);
        }

        int uploadBytes(VulkanDevice gpu) { return uploadBytes(gpu, null); }

        int uploadBytes(VulkanDevice gpu, VulkanGeometry.Cache cache) {
            return VulkanIndexedBatch.uploadBytes(gpu, vertices, indices, instances, jobs, parts, bounds, commands, wire,
                  geometry, cache);
        }

        VulkanIndexedBatch upload(VulkanDevice gpu, VulkanInstancePass pass, VulkanUploads uploads, boolean offsets) {
            return upload(gpu, pass, uploads, offsets, null);
        }

        VulkanIndexedBatch upload(VulkanDevice gpu, VulkanInstancePass pass, VulkanUploads uploads, boolean offsets,
              VulkanGeometry.Cache cache) {
            return new VulkanIndexedBatch(gpu, pass, uploads, vertices, indices, instances, jobs, parts, bounds, commands,
                  offsets, wire, geometry, cache);
        }
    }

    /** The three installed palettes have independent inputs and can be replaced separately. */
    record Palettes(VulkanTextures.Palette board, VulkanSurfaceMaps.Palette ice, VulkanSurfaceMaps.Palette lava,
          int boardCapacity) {
        static final Palettes EMPTY = new Palettes(null, null, null, 0);

        Palettes(Revision revision, int capacity) {
            this(revision.textures().palette, revision.ice() == null ? null : revision.ice().maps().palette(),
                  revision.magma() == null ? null : revision.magma().maps().palette(), capacity);
        }

        boolean supports(Revision revision) {
            var frozen = revision.ice() == null ? null : revision.ice().maps();
            var molten = revision.magma() == null ? null : revision.magma().maps();
            return revision.textures().supports(board)
                  && (frozen == null || !frozen.resident() || frozen.palette() == ice)
                  && (molten == null || !molten.resident() || molten.palette() == lava);
        }
    }

    record Revision(Picking picking, Batch batch, VulkanTextures textures, VulkanMaterials.Masks masks,
          float[] terrain, boolean terrainMetalMaps, boolean projectedOnly, int altitudeLayers, int scorchSlot,
          BoundingBox box, int firstRoad, int afterRoad, int[] plainGround, int[] modelRanges, boolean treeSurfaceTable,
          int meshDraws, int firstMagma, int opaqueDraws, int translucentDraws, int paintDraws,
          VulkanMagma magma, VulkanIce.Plan ice, VulkanMaterials.Water water,
          BoundingBox[] waterBoxes, BoundingBox[] iceBoxes, Map<Coords, BoardFlow.Current> currents,
          VulkanWater.Spray spray, VulkanFlags flags,
          VulkanTrees trees, BitSet transmitting, BitSet fading, VulkanLod.Group[] groups,
          Map<Coords, BoundingBox> roofs, VulkanElevators elevators, VulkanCutaways cutaways, VulkanFalls falls,
          BoardAtmosphere.Settings atmosphere, VulkanMaterials.Cover cover, GroundCoverPlan planting,
          VulkanReeds.Plan reeds, BoardSkyVisibility.Field sky, VulkanLocalLights.Visibility lights,
          List<GpuGeysers.Emitter> geysers, List<GpuFungus.Emitter> spores) {
        boolean retained() { return batch.geometry() != null; }
        boolean hasCrust() { return magma != null && magma.crust(); }
        GpuLavaMotion melt() { return magma == null || magma.field() == null ? null : magma.motion(); }

        int desertLayers() {
            var params = cover.parameters();
            if (params.length == 0 || params[DESERT_SLOT] < 0) { return 0; }
            return params[HARDPAN_SLOT] < 0 ? 1 : 2;
        }
    }

    private record Group(VulkanModel model, Map<Integer, FloatArray> runs) { }

    private record Draw(int start, int count, int base, int first, int instances, int mask) { }
    private record Surface(VulkanModel.Material material, float scale, int index) { }

    // The two scalar slots before the cliff vectors in board-parameters.glsl.
    private static final int DESERT_SLOT = 98;
    private static final int HARDPAN_SLOT = 99;
    private static final float BANK_UP = .59f;
    private static final float SKY = -10;
    private static final float PIT = -12;
    private static final int WATER_REGION_SIZE = 4;

    private final BoardScene scene;
    private final boolean backdropOnly;
    private final GpuAssets assets = new GpuAssets();
    private final Map<String, Surface> surfaces = new LinkedHashMap<>();
    private final Map<String, VulkanModel.Material> boardMaterials = new HashMap<>();
    private int cliffFamilies;
    private final Map<RigidGlb.Data, VulkanModel.Parts> shared = new IdentityHashMap<>();
    private final Map<VulkanModel.Parts, Map<Integer, FloatArray>> placementsByModel = new IdentityHashMap<>();
    private final List<Group> placements = new ArrayList<>();
    private final IntArray modelEnds = new IntArray();
    private final List<Group> falling = new ArrayList<>();
    private final Map<VulkanStone, FloatArray> stones = new HashMap<>();
    private final VulkanDecals decals = new VulkanDecals();
    private final List<Group> panes = new ArrayList<>();
    private final Map<String, VulkanModel[]> treeModels = new LinkedHashMap<>();
    private final VulkanTrees trees = new VulkanTrees();
    private final Map<Coords, FloatArray> roots = new HashMap<>();
    private final Map<Coords, FloatArray> foundations = new HashMap<>();
    private final VulkanLocalLights lights = new VulkanLocalLights();
    private VulkanFlags flags;
    private final Map<Coords, BoardBridge.Shape> bridges = new HashMap<>();
    private final List<VulkanBuildingPick> buildings = new ArrayList<>();
    private final List<VulkanBuildingPick> placedPlants = new ArrayList<>();
    private final Map<VulkanModel, VulkanBuildingPick.Faces> pickMeshes = new IdentityHashMap<>();
    private String receiver;
    private boolean terrainOwned;
    private int buildingPaint = 0xffffff;
    private final VulkanEditorObjects.Builder editor;
    private final Map<Coords, BoundingBox> roofs = new HashMap<>();
    private final VulkanElevators elevators = new VulkanElevators();
    private final VulkanFalls falls = new VulkanFalls();
    private BoardScene.Feature currentFeature;
    private final VulkanCutaways cutaways = new VulkanCutaways();
    private boolean building;
    private final Map<VulkanLod.Placed, VulkanLod.Group> sizes = new LinkedHashMap<>();
    private VulkanLod.Group placedGroup;
    private final BoundingBox structure = new BoundingBox().inf();
    private final List<VulkanLod.Group> groups = new ArrayList<>();
    private VulkanLod.Group chunk;
    private final FloatArray placement = new FloatArray(InstancePass.INSTANCE_FLOATS);
    private final FloatArray vertices = new FloatArray(), instances = new FloatArray(), bounds = new FloatArray();
    private final IntArray indices = new IntArray();
    private final List<Draw> draws = new ArrayList<>();
    private final GeneratedMesh.Welder welded = new GeneratedMesh.Welder(vertices, 16);
    private final BoundingBox extent = new BoundingBox().inf(), box = new BoundingBox().inf();
    private Map<Coords, BoundingBox> waterRegions;
    private final Vector3 center = new Vector3(), face = new Vector3(), edge = new Vector3();
    private final Matrix4 identity = new Matrix4();
    private Coords owner;
    private int firstIndex;
    private int terrainSlots;
    private boolean hasCrust;
    private final BitSet unpowered = new BitSet();
    private final BitSet levelDraws = new BitSet();
    private final IntArray levelTriangles = new IntArray();
    private final boolean separateTops;
    private boolean perimeter;
    private final BitSet transmitting = new BitSet();
    private final BitSet fading = new BitSet();
    private boolean drawCrust;
    private final float metres = BoardRelief.metres(1);

    private final VulkanIce ice;
    private final VulkanClassic classic;
    private final GroundCoverPlan planting = new GroundCoverPlan();
    private final VulkanReeds.Plan reeds = new VulkanReeds.Plan();

    private VulkanScene(BoardScene scene, boolean editing, boolean columns) {
        this.scene = scene;
        editor = editing ? new VulkanEditorObjects.Builder() : null;
        // Clear space and unlit clouds have no ground to occlude or scorch.
        backdropOnly = scene.tiles().stream().allMatch(tile -> tile.backdrop().present() && tile.features().isEmpty());
        // Survey once before packing relief. The installed revision takes ownership of this run planner.
        planting.survey(scene);
        boolean frozen = false;
        for (int i = 0; i < scene.tiles().size(); i++) {
            var tile = scene.tiles().get(i);
            frozen |= tile.frozen() || tile.blackIce();
            if (tile.cover().structure() != 0 && !unpowered.get(i)) {
                for (var feature : tile.features()) {
                    if (feature.kind() == BoardScene.FeatureKind.BUILDING
                          && (feature.ruined() || ConnectedKit.brokenLinks(scene, tile) != 0)) {
                        ConnectedKit.blackout(scene, tile, unpowered);
                        break;
                    }
                }
            } else if (tile.cover().reference() != null && !unpowered.get(i)) {
                // Authored buildings retain the original membership of their collapsed slices.
                for (var member : GpuAuthoredBuilding.members(scene, tile.cover().reference())) {
                    unpowered.set(scene.index(member));
                }
            }
            if (tile.fireSmoke().fire() > 0) { lights.add(GpuLavaLighting.fire(i, tile), VulkanLocalLights.Kind.DISK); }
            if (tile.liquid().volcanic() && !tile.liquid().molten()) {
                lights.add(GpuLavaLighting.lava(i, tile, assets), VulkanLocalLights.Kind.DISK);
            }
        }
        ice = frozen ? new VulkanIce() : null;
        classic = columns ? new VulkanClassic(scene, assets) : null;
        separateTops = planting.needsProfile();
    }

    /** One board window owns this snapshot. A cancelled build never publishes partial geometry. */
    static final class EditCache {
        private Snapshot last;
        private final GpuRoads.Masks masks = new GpuRoads.Masks();
        int reused() { return last == null ? 0 : last.reused; }
        int keptRoads() { return last == null ? 0 : last.keptRoads; }
    }

    private record Range(Coords owner, int count, BoundingBox box, float diameter, boolean crust, int levelCount) { }
    private record Plant(Coords owner, String species, Matrix4 pose, BoardScene.Feature feature) { }
    private record CachedStone(Coords owner, BoardScene.Surface family, BoardRelief.Stone pose) { }

    private record Section(VulkanGround.Mesh mesh, List<Range> ranges, List<Plant> plants, List<CachedStone> stones,
          Map<Coords, BoardTacticalGeometry.Surface> picking, List<String> slots, int firstSlot, int terrainSlots,
          int cliffFamilies,
          VulkanWater.Section water, VulkanReeds.Section reeds, List<VulkanIce.Patch> ice,
          VulkanProps.Section structures) {
        long bytes() {
            return 448L + mesh.bytes() + ice.stream().mapToLong(VulkanIce.Patch::bytes).sum()
                  + 192L * (ranges.size() + plants.size()) + 128L * picking.size()
                  + 96L * stones.size() + (water == null ? 0 : water.bytes()) + (reeds == null ? 0 : reeds.bytes())
                  + structures.bytes();
        }

        void ground(VulkanScene builder, Map<Coords, BoardTacticalGeometry.Surface> hits) {
            // Replay materials introduced here in their original order. The mesh contains packed blend indices.
            for (int i = builder.surfaces.size(); i < slots.size(); i++) {
                builder.surfaces.computeIfAbsent(slots.get(i), builder::surface);
            }
            builder.terrainSlots = Math.max(builder.terrainSlots, terrainSlots);
            hits.putAll(picking);
            builder.cliffFamilies |= cliffFamilies;
            int end = 0;
            for (Range range : ranges) {
                end += range.count();
                builder.owner = range.owner();
                builder.box.set(range.box());
                builder.drawCrust = range.crust();
                builder.endHex(range.diameter(), range.levelCount(), end);
            }
            builder.stageGround(mesh);
            if (builder.ice != null) { builder.ice.append(ice); }
            for (CachedStone stone : stones) { builder.stone(stone.owner(), stone.family(), stone.pose()); }
        }

        void props(VulkanScene builder, VulkanProps props) {
            for (Plant plant : plants) {
                builder.currentFeature = plant.feature();
                props.plant(plant.owner(), plant.species(), plant.pose());
            }
            builder.currentFeature = null;
            props.append(builder.scene, structures, builder.assets);
        }
    }

    private static final class Snapshot {
        // The picking faces already belong to the installed board. Never retain a Prepared or its scene-backed relief.
        private static final long LIMIT = Math.min(192L << 20, Runtime.getRuntime().maxMemory() / 16);
        private final Map<Coords, Section> sections = new HashMap<>();
        private final Map<Coords, BoardSkyVisibility.Roof> roofs = new HashMap<>();
        private final Map<Coords, VulkanRoads.Section> streets = new HashMap<>();
        private final BitSet streetSlots = new BitSet();
        private int keptRoads;
        private final Map<BoardScene.Pixels, VulkanRoads.Encoded> masks = new HashMap<>();
        private final BoardScene scene;
        private final TerrainSettings settings;
        private final TerrainLod lod;
        private final float floor;
        private final boolean profile;
        private final boolean riverbed;
        private final boolean playing;
        private final boolean classic;
        private long bytes;
        private int reused;
        private VulkanProps.Models models;
        private final VulkanGeometry geometry = new VulkanGeometry();
        private VulkanWater.Layout water;

        Snapshot(VulkanScene builder, Load load, float floor) {
            this.scene = builder.scene;
            this.settings = load.settings;
            this.lod = load.lod;
            this.floor = floor;
            profile = builder.planting.needsProfile();
            riverbed = builder.planting.riverbed();
            playing = load.playing;
            classic = load.classic;
        }

        Map<Coords, Section> candidates(Snapshot previous, VulkanRoads roads) {
            // Grid shade and unit sizes do not affect saved ground. Fallen limbs retain their support
            // point and take the current unit scale when VulkanProps replays them.
            if (previous == null || classic != previous.classic || lod != previous.lod
                  || playing != previous.playing || settings.revision() != previous.settings.revision()
                  || !settings.switches().equals(previous.settings.switches())) { return Map.of(); }
            if (classic && !playing) { return Map.of(); }
            var changed = playing ? TerrainEdits.gameTiles(previous.scene, scene)
                  : TerrainEdits.changedChunks(previous.scene, scene, previous.floor, floor);
            if (changed == null) { return Map.of(); }
            if (playing) {
                streetSlots.or(previous.streetSlots);
                roads.retain(previous.scene, previous.streets, previous.masks, changed);
            }
            // Classic art pages are packed afresh. Their layout and the enhanced soil palette do not affect roads.
            if (classic || profile != previous.profile || riverbed != previous.riverbed) { return Map.of(); }
            // Even when the entire footprint was hit, its shared kit can supply the next set of ruins.
            models = previous.models;
            var result = new HashMap<>(previous.sections);
            if (playing) {
                result.values().removeIf(s -> !Collections.disjoint(s.picking().keySet(), changed)
                      || floor != previous.floor && s.picking().keySet().stream().anyMatch(at -> TerrainEdits.boundary(scene, at)));
                // Each roof is a per-hex contribution, even where a whole chunk shares one ground section.
                // Recompute changed footprints and their dependents, then combine them over the new terrain.
                previous.roofs.forEach((at, roof) -> {
                    if (!changed.contains(at)) { roofs.put(at, roof); }
                });
            } else {
                changed.forEach(key -> result.remove(new Coords(key.getX() * TerrainLod.CHUNK_SIZE,
                      key.getY() * TerrainLod.CHUNK_SIZE)));
            }
            return result;
        }

        boolean keepRoad(Coords at, VulkanRoads.Section road) {
            long size = 128L + road.bytes(masks.keySet());
            if (bytes + size > LIMIT) { return false; }
            bytes += size;
            road.index(masks);
            streets.put(at, road);
            return true;
        }

        void keepRoofs() {
            roofs.entrySet().removeIf(entry -> {
                long size = entry.getValue().bytes();
                if (bytes + size > LIMIT) { return true; }
                bytes += size;
                return false;
            });
        }

        void keep(Coords key, Section section) {
            long size = section.bytes();
            if (bytes + size <= LIMIT) {
                bytes += size;
                sections.put(key, section);
            }
        }
    }

    /** A transient recorder lives only while packing an eligible chunk on the loader thread. */
    private final class Capture {
        final int slotCount = surfaces.size();
        int slots;
        int cliffs;
        final List<Range> ranges = new ArrayList<>();
        final List<Plant> plants = new ArrayList<>();
        final List<CachedStone> stones = new ArrayList<>();
        VulkanReeds.Section reedSection;
        final VulkanProps.Section structures = new VulkanProps.Section();
        VulkanWater.Section waterSection;
        List<VulkanIce.Patch> iceSection = List.of();

        VulkanGround.Mesh mesh;
        List<String> names;

        void save(Snapshot next, Coords first, Map<Coords, BoardTacticalGeometry.Surface> hits) {
            if (next.bytes + mesh.bytes() > Snapshot.LIMIT) { return; }
            next.keep(first, new Section(mesh, ranges, plants, stones,
                  hits, names, slotCount, slots, cliffs, waterSection, reedSection, iceSection,
                  structures));
        }
    }

    private boolean cacheable(PreparedTerrain terrain, List<Coords> owners) {
        if (owners.isEmpty() || terrain.lava() != null || editor != null && !terrain.roads().isEmpty()
              || !terrain.authored().isEmpty()) { return false; }
        for (Coords at : owners) {
            var tile = scene.tile(at);
            // Keep the span and its picking shape live without evicting the rest of a dry chunk.
            if (tile.liquid().molten() || tile.backdrop().present() || tile.ultraSublevel()
                  || tile.surface() == BoardScene.Surface.FUNGUS || BoardFeatures.shaft(tile)
                  || BoardBridge.feature(tile) != null
                  || editor != null && !TerrainEdits.natural(tile)) { return false; }
            for (var feature : tile.features()) {
                if (BoardFungus.asset(feature.asset())) { return false; }
                if (editor != null && feature.kind() != BoardScene.FeatureKind.SCATTER
                      && feature.kind() != BoardScene.FeatureKind.TREE) { return false; }
            }
        }
        return true;
    }

    /** A dry game hex can keep its own geometry while its neighbours change. Water fields and editor
     * revisions still travel as complete chunks. Neither choice changes the draw or culling boundaries. */
    private static final class Slice {
        final List<Coords> owners;
        final Section kept;
        List<VulkanRoads.Run> runs;
        Capture record;

        Slice(List<Coords> owners, Section kept) {
            this.owners = owners;
            this.kept = kept;
        }
    }

    private record Packing(List<Slice> slices, ForkJoinTask<PreparedTerrain> work) { }

    private List<Slice> slices(List<Coords> owners, boolean individual, Map<Coords, Section> candidates) {
        if (!individual || owners.size() < 2) {
            var saved = owners.isEmpty() ? null : candidates.get(owners.getFirst());
            if (saved != null && (saved.picking().size() != owners.size()
                  || !matches(saved, List.copyOf(surfaces.keySet())))) { saved = null; }
            return List.of(new Slice(owners, saved));
        }
        var slices = new ArrayList<Slice>(owners.size());
        var names = candidates.isEmpty() ? List.<String>of() : List.copyOf(surfaces.keySet());
        boolean prefix = true;
        for (var at : owners) {
            var saved = candidates.get(at);
            // A rebuilt predecessor might add a different material. Only replay slots already accounted for.
            if (saved == null || saved.picking().size() != 1 || !matches(saved, names)
                  || !prefix && names.size() < saved.slots().size()) {
                saved = null;
                prefix = false;
            } else if (names.size() < saved.slots().size()) {
                names = saved.slots();
            }
            slices.add(new Slice(List.of(at), saved));
        }
        return slices;
    }

    private static boolean matches(Section section, List<String> names) {
        if (names.size() < section.firstSlot()) { return false; }
        int count = Math.min(section.slots().size(), names.size());
        for (int i = 0; i < count; i++) {
            if (!section.slots().get(i).equals(names.get(i))) { return false; }
        }
        return true;
    }

    private Capture capture;
    private VulkanGeometry geometry;

    /** Capture on the window thread. Only the worker builds meshes, and only the window installs them. */
    static final class Load {
        final VulkanLoadProgress progress;
        private final int[] columns, rows;
        final BoardScene scene;
        final VulkanProps.Planting planting;
        final BoardPlanting roots;
        VulkanFalls.Source fallSource;
        Palettes palette = Palettes.EMPTY;
        final TerrainLod lod;
        final boolean classic, hasLimbs;
        private final boolean playing;
        private final BoardAtmosphere.Settings atmosphere;
        private final TerrainSettings settings;
        private volatile boolean cancelled;

        Load(BoardScene scene, BoardCamera camera, BoardAtmosphere.Settings atmosphere) {
            this(scene, camera, atmosphere, null, false);
        }

        Load(BoardScene scene, BoardCamera camera, BoardAtmosphere.Settings atmosphere, GpuBoardState state,
              boolean reviewing) {
            this(BoardScene.Landscape.of(new GpuGroundDamage.Dressing().apply(scene, null), atmosphere, null),
                  camera, atmosphere, state, reviewing, BoardSwitches.BASE, false);
        }

        Load(BoardScene.Landscape landscape, BoardCamera camera, BoardAtmosphere.Settings atmosphere, GpuBoardState state,
              boolean reviewing, BoardSwitches switches, boolean classic) {
            this.classic = classic;
            settings = TerrainSettings.capture(switches);
            // Record real losses even during a lunar preview. Never seed the airless ground with the game's reeds.
            var live = state == null || reviewing ? landscape.source() : state.update(landscape.source(), settings);
            roots = state == null || landscape.airless() ? null : state.planting();
            if (reviewing && roots != null && TerrainEdits.sameBoard(roots.scene, live)) {
                // Reconstruct the recorded road cuts without advancing live damage or plant history.
                live = live.withGround(BoardGround.since(null, live.tiles(), roots.scene));
            }
            playing = state != null || !live.units().isEmpty();
            scene = landscape.airless() ? landscape.shown() : live;
            hasLimbs = scene.tiles().stream().anyMatch(BoardScene.Tile::hasLimb);
            boolean splitRim = playing && !classic && Math.max(scene.width(), scene.height()) > TerrainLod.CHUNK_SIZE;
            columns = divisions(scene.width(), splitRim);
            rows = divisions(scene.height(), splitRim);
            progress = new VulkanLoadProgress(columns.length - 1, rows.length - 1);
            planting = new VulkanProps.Planting(scene, roots);
            lod = detail(camera, switches.get(BoardSwitch.DETAIL_SCALE));
            this.atmosphere = atmosphere;
        }

        /** A deep crater lowers the outside walls. Split the one-hex border off large game maps so a
         * new minimum does not also invalidate the next seven rows of intact buildings and roads. */
        private static int[] divisions(int size, boolean splitRim) {
            int rim = splitRim && size > 2 ? 1 : 0;
            int middle = Math.ceilDiv(size - 2 * rim, TerrainLod.CHUNK_SIZE);
            int[] edges = new int[middle + 2 * rim + 1];
            for (int i = 0; i < middle; i++) { edges[i + rim] = rim + i * TerrainLod.CHUNK_SIZE; }
            edges[middle + rim] = size - rim;
            edges[edges.length - 1] = size;
            return edges;
        }

        static TerrainLod detail(BoardCamera camera, float scale) {
            float pixels = 1 / BoardCamera.worldUnitsPerPixel(camera.camera);
            return TerrainLod.select(BoardGeometry.width() * pixels, null, scale);
        }

        boolean current(BoardSwitches switches) {
            return settings.geometryCurrent(hasLimbs) && sameLayers(settings.switches(), switches)
                  && settings.switches().get(BoardSwitch.DETAIL_SCALE) == switches.get(BoardSwitch.DETAIL_SCALE);
        }

        Revision build() { return build(null); }
        Revision build(EditCache cache) { return build(cache, false); }
        Revision build(EditCache cache, boolean printable) {
            return settings.call(() -> prepare(this, cache, false, printable));
        }
        Revision sample(boolean theme) {
            return settings.call(() -> prepare(this, null, theme, false));
        }
        void cancel() { cancelled = true; }
        void check() { if (cancelled) { throw new CancellationException(); } }
    }

    private static Revision prepare(Load load, EditCache cache, boolean theme, boolean printable) {
        load.check();
        var scene = load.scene;
        var settings = load.settings;
        load.progress.task.begin("layout", 1);
        var builder = new VulkanScene(scene, cache != null && !load.playing, load.classic);
        if (cache != null && !load.classic) { builder.falls.capture(scene); }
        load.progress.task.begin("currents", 1);
        float floor = BoardGeometry.floor(scene);
        var snapshot = cache == null ? null : new Snapshot(builder, load, floor);
        var classic = builder.classic;
        boolean keepStreets = snapshot != null && load.playing;
        var roads = new VulkanRoads(builder.assets, scene, load.roots, keepStreets ? snapshot.streetSlots : null);
        var candidates = snapshot == null ? Map.<Coords, Section>of()
              : snapshot.candidates(cache.last, roads);
        var props = new VulkanProps(builder, snapshot == null ? null : snapshot.models);
        if (snapshot != null) { builder.geometry = snapshot.geometry; }
        // Map viewers use the same fingerprints, with one dense section and no editor CPU cache.
        else if (printable) { builder.geometry = new VulkanGeometry(); }
        // Even a change to the board-wide fit can keep the same device addresses for unmodified chunks.
        var previousGeometry = cache == null || cache.last == null ? null : cache.last.geometry;
        var currents = WaterField.surfaceCurrents(scene, BoardFlow.calculate(scene));
        var water = new VulkanWater(false, cache != null);
        var magma = new VulkanWater(true, false);
        var masks = cache == null ? new GpuRoads.Masks() : cache.masks;
        // Coords hashes cluster on tall maps. Keep the private chained map when publishing
        // the revision to avoid quadratic probes in Map.copyOf's linear-probing table.
        var picking = HashMap.<Coords, BoardTacticalGeometry.Surface>newHashMap(scene.tiles().size());
        var paint = BoardDecals.index(scene);
        BiConsumer<Packing, ForkJoinPool> emit = (job, workers) -> {
            load.check();
            var prepared = job.work() == null ? null : job.work().join();
            if (prepared != null) {
                picking.putAll(prepared.topography());
                builder.bridges.putAll(prepared.bridgeShapes());
            }
            builder.chunk = new VulkanLod.Group();
            var packing = load.progress.packing();
            packing.begin("meshes", 4);
            for (var slice : job.slices()) {
                slice.runs = roads.queueMasks(prepared, slice.owners, workers);
            }
            // Ground and then props in the same order for both a cold build and a partially retained chunk.
            for (var slice : job.slices()) {
                if (slice.kept != null) {
                    slice.kept.ground(builder, picking);
                    continue;
                }
                if (classic == null && snapshot != null && snapshot.bytes < Snapshot.LIMIT
                      && builder.cacheable(prepared, slice.owners)) {
                    slice.record = builder.capture = builder.new Capture();
                }
                if (classic == null) {
                    VulkanGround.emit(scene, prepared, slice.owners, builder, load.planting, builder.elevators);
                }
                else { classic.emit(scene, prepared, slice.owners, builder); }
                builder.endHex();
                var mesh = VulkanGround.Mesh.copy(builder.vertices, builder.indices, slice.record != null);
                builder.stageGround(mesh);
                if (slice.record != null) {
                    slice.record.mesh = mesh;
                    slice.record.names = List.copyOf(builder.surfaces.keySet());
                    builder.capture = null;
                }
            }
            if (snapshot != null) { builder.endSection(previousGeometry); }
            packing.advance();
            props.beginChunk();
            for (var slice : job.slices()) {
                if (slice.kept != null) {
                    builder.reeds.append(slice.kept.reeds());
                    slice.kept.props(builder, props);
                    continue;
                }
                builder.capture = slice.record;
                if (classic == null) {
                    if (slice.record == null) { builder.reeds.collect(scene, prepared, slice.owners); }
                    else { slice.record.reedSection = builder.reeds.capture(scene, prepared, slice.owners); }
                }
                if (!props.collect(scene, prepared, slice.owners, load.planting, builder.assets,
                      slice.record == null ? null : slice.record.structures)) { slice.record = null; }
                builder.capture = null;
            }
            if (keepStreets) { builder.modelEnds.add(builder.placements.size()); }
            if (builder.chunk.box.isValid()) { builder.groups.add(builder.chunk); }
            packing.advance();
            for (var slice : job.slices()) {
                boolean saved = true;
                for (var run : slice.runs) {
                    // The bridge deck and its paint travel together. The remaining road coats are independent.
                    boolean retain = keepStreets && BoardBridge.feature(scene.tile(run.owner())) == null;
                    var coat = roads.collect(run, retain);
                    saved &= retain && snapshot.keepRoad(run.owner(), coat);
                }
                // Never cache the ground of a street dropped by the byte budget. It needs its support next build.
                if (!saved) { slice.record = null; }
                if (slice.kept != null) {
                    water.append(slice.kept.water());
                    if (saved) { snapshot.keep(slice.owners.getFirst(), slice.kept); }
                    continue;
                }
                if (builder.ice != null) {
                    var sheets = builder.ice.collect(prepared, slice.owners);
                    if (slice.record != null) { slice.record.iceSection = sheets; }
                }
                if (slice.record == null) { water.collect(scene, prepared, slice.owners); }
                else {
                    slice.record.waterSection = water.capture(scene, prepared, slice.owners);
                    var at = slice.owners.getFirst();
                    var hits = slice.owners.size() == 1 ? Map.of(at, prepared.topography().get(at)) : prepared.topography();
                    slice.record.save(snapshot, at, hits);
                }
            }
            packing.advance();
            if (prepared != null && prepared.lava() != null) {
                magma.collect(scene, prepared, job.slices().getFirst().owners);
            }
            packing.advance();
            load.progress.finish();
        };
        BoardSkyVisibility.Field sky;
        // Prepare at most one chunk ahead. Only the caller packs meshes, in board order.
        try (var workers = TerrainSettings.workers(TerrainSettings.DEFAULT_WORKERS)) {
            // Kit generation uses this same pool. Finish it before parallel terrain jobs contend for
            // the kit while calculating building footprints.
            load.progress.task.begin("models", scene.tiles().size());
            workers.submit(() -> settings.run(() -> scene.tiles().forEach(tile -> {
                load.check();
                GpuBuilding.readKits(tile);
                load.progress.task.advance();
            }))).join();
            // Sample the terrain and building footprints alongside the chunks. The GPU searches the horizons.
            var roofs = snapshot != null && load.playing && !load.classic ? snapshot.roofs : null;
            var heights = workers.submit(() -> settings.call(() -> builder.backdropOnly
                  || BoardSkyVisibility.STRENGTH == 0 ? null : BoardSkyVisibility.field(scene, roofs)));
            load.progress.task.begin("sections", load.progress.count());
            Packing previous = null;
            for (int x = 0; x + 1 < load.columns.length; x++) {
                for (int y = 0; y + 1 < load.rows.length; y++) {
                    load.check();
                    int column = load.columns[x], row = load.rows[y];
                    int endX = load.columns[x + 1], endY = load.rows[y + 1];
                    var owners = new ArrayList<Coords>((endX - column) * (endY - row));
                    boolean individual = load.playing && snapshot != null && !load.classic;
                    boolean pendingMaterial = false;
                    for (int cx = column; cx < endX; cx++) {
                        for (int cy = row; cy < endY; cy++) {
                            var tile = scene.tile(cx, cy);
                            var at = tile.coords();
                            if (theme && !GpuEditorTerrainPreviews.THEME_HEXES.contains(at)) { continue; }
                            owners.add(at);
                            var saved = candidates.get(at);
                            pendingMaterial |= saved != null && saved.slots().size() > builder.surfaces.size();
                            individual &= !tile.liquid().present() && tile.biome() == BoardScene.Biome.NONE
                                  && !tile.frozen() && !tile.blackIce();
                        }
                    }
                    // The palette only grows. A predecessor cannot change an assigned slot, so wait only
                    // when the saved mesh could depend on a material the predecessor has yet to introduce.
                    if (pendingMaterial && previous != null) {
                        emit.accept(previous, workers);
                        previous = null;
                    }
                    var slices = builder.slices(owners, individual, candidates);
                    var kept = new HashSet<Coords>();
                    for (var slice : slices) {
                        if (slice.kept != null) { kept.addAll(slice.owners); }
                    }
                    var section = load.progress.start();
                    ForkJoinTask<PreparedTerrain> next = null;
                    if (!kept.isEmpty() && kept.size() == owners.size()) {
                        snapshot.reused++;
                    } else {
                        next = workers.submit(() -> settings.call(() -> load.classic
                              ? PreparedTerrain.prepareColumns(scene, column, row, floor, currents, settings, load::check,
                                    section, masks, roads::roadbed)
                              : PreparedTerrain.preparePersistent(scene, column, row, endX, endY, floor, load.lod,
                                    currents, settings, paint, load::check, section, masks, load.roots, kept, roads::roadbed)));
                    }
                    if (previous != null) { emit.accept(previous, workers); }
                    previous = new Packing(slices, next);
                }
            }
            if (previous != null) { emit.accept(previous, workers); }
            sky = heights.join();
        }
        props.decorations(scene, picking, builder.bridges, builder.buildings);
        builder.falls.prepare(load.fallSource, builder.bridges, builder.assets,
              (model, records) -> builder.falling.add(new Group(model, Map.of(0, records))));
        builder.decals.collect(builder.assets, paint, picking, builder.bridges, builder.buildings, builder.editor);
        builder.prepareFlags(load.atmosphere);
        // Flags already account for these trunks via the tree stands.
        builder.buildings.addAll(builder.placedPlants);
        // Terrain takes priority. Only picks backed by this revision's retained models can share full vertices.
        if (snapshot != null) {
            snapshot.keepRoofs();
            snapshot.models = props.retain(Snapshot.LIMIT - snapshot.bytes, builder.pickMeshes.keySet());
        }
        builder.pickMeshes.values().forEach(VulkanBuildingPick.Faces::compact);
        var hits = new Picking(scene, Collections.unmodifiableMap(picking), Collections.unmodifiableMap(builder.bridges),
              List.copyOf(builder.buildings), floor, settings, VulkanBuildingPick.groups(builder.buildings),
              builder.editor == null ? null : builder.editor.build(), props.missing(), load.classic, load.hasLimbs);
        if (cache != null && cache.last != null) { water.layout = cache.last.water; }
        int writable = cache != null && load.playing && !printable ? load.palette.boardCapacity() : 0;
        var revision = builder.finish(hits, roads, water, magma, load, sky, currents, props, previousGeometry, writable);
        load.check();
        if (cache != null) {
            snapshot.water = water.layout;
            snapshot.keptRoads = roads.retained();
            cache.last = snapshot;
        }
        return revision;
    }

    static int id(BoardScene scene, Coords owner) {
        return 1 + scene.index(owner);
    }

    static VulkanModel.Material boardMaterial(String name) {
        var source = new RigidGlb.Data();
        RigidGlb.boardMaterial(source, name, name);
        return VulkanModel.Material.read(source, source.materials.getFirst());
    }

    VulkanModel.Material sharedMaterial(String name) {
        return boardMaterials.computeIfAbsent(name, VulkanScene::boardMaterial);
    }

    private Surface surface(String name) {
        if (name.startsWith("mesh/")) { return new Surface(sharedMaterial(name.substring(5)), 1, surfaces.size()); }
        float repeat = name.startsWith("roads/") ? BoardRelief.detailMetres(1) * assets.roadCoverage(name)
              : BoardRelief.metres(assets.sculptTile(name.substring("terrain/surfaces/".length())));
        return new Surface(sharedMaterial(name), 1 / repeat, surfaces.size());
    }

    private void beginHex(Coords next) {
        if (!next.equals(owner)) {
            endHex();
            owner = next;
            perimeter = next.getX() == 0 || next.getY() == 0 || next.getX() + 1 == scene.width()
                  || next.getY() + 1 == scene.height();
        }
    }

    @Override
    public void plane(BoardScene.Tile tile, BoardSurface surface) {
        // Space has a selectable CPU plane but contributes no color, depth, or object ID.
        // Include its extent even if the entire board is transparent.
        if (tile.backdrop() == BoardBackdrop.SPACE) {
            for (var face : surface.faces) { extent.ext(face.a()).ext(face.b()).ext(face.c()); }
            return;
        }
        // A pit is sealed one level below the mouth. Keep the shared surface's depth and owner.
        float kind = tile.ultraSublevel() ? PIT : SKY;
        beginHex(tile.coords());
        for (var face : surface.faces) {
            planePoint(face.a(), kind);
            planePoint(face.b(), kind);
            planePoint(face.c(), kind);
        }
    }

    private void planePoint(Vector3 p, float kind) {
        vertices.add(p.x, p.y, p.z);
        vertices.add(0, 0, 1);
        vertices.add(p.x / BoardGeometry.width(), p.y / BoardGeometry.width());
        vertices.add(1, 1, 1, 1);
        vertices.add(1, kind, 0, 0);
        weld(p);
    }

    @Override
    public void triangle(Coords at, VulkanGround.Layer material, Vector3 a, Vector3 b, Vector3 c,
          Vector3 na, Vector3 nb, Vector3 nc, BoardSurface surface) {
        beginHex(at);
        if (!prepareFace(a, b, c)) { return; }
        int family = material.family();
        var sa = surface == null ? null : surface.relief.shade(a);
        var sb = surface == null ? null : surface.relief.shade(b);
        var sc = surface == null ? null : surface.relief.shade(c);
        if (surface != null && naturalCliff(sa) && naturalCliff(sb) && naturalCliff(sc)
              && layeredBank(surface.tile, family)) {
            int palette = cliffPalette(family, family, family, family);
            cliffPoint(a, sa, palette);
            cliffPoint(b, sb, palette);
            cliffPoint(c, sc, palette);
            return;
        }
        var layer = surfaces.computeIfAbsent(material.name(), this::surface);
        drawCrust |= family >= BoardSurfaceBlend.CRUST;
        point(a, na, layer, surface, material, sa);
        point(b, nb, layer, surface, material, sb);
        point(c, nc, layer, surface, material, sc);
        if (separateTops && surface != null && level(sa, na) && level(sb, nb) && level(sc, nc)
              && !surface.tile.liquid().present()) {
            deferTop();
        }
    }

    int classicLayer(VulkanModel.Material material) {
        return surfaces.computeIfAbsent(material.id(), id -> new Surface(material, 1, surfaces.size())).index();
    }

    void classicPoint(Coords at, Vector3 p, Vector3 normal, float u, float v, VulkanClassic.Style style) {
        beginHex(at);
        vertices.add(p.x, p.y, p.z);
        vertices.add(normal.x, normal.y, normal.z);
        vertices.add(u, v);
        vertices.add(style.r(), style.g(), style.b(), style.a());
        vertices.add(style.roughness(), style.finish(), 0, style.index());
        weld(p);
    }

    private boolean prepareFace(Vector3 a, Vector3 b, Vector3 c) {
        face.set(b).sub(a).crs(edge.set(c).sub(a));
        if (face.isZero()) { return false; }
        face.nor();
        return true;
    }

    @Override
    public void blended(Coords at, TerrainBlend.Palette palette, TerrainBlend.Triangle t) {
        var a = t.a().vertex();
        var b = t.b().vertex();
        var c = t.c().vertex();
        // TerrainSculpt.shadeColor encodes cliffs above the foliage range, followed by pits and rocks.
        boolean wall = a.color.b > .375f;
        int base = palette.base();
        if (base == palette.first() && base == palette.second() && base == palette.third()) {
            ground(at, VulkanGround.material(base, wall), a, b, c, null);
            return;
        }
        beginHex(at);
        if (!prepareFace(a.position, b.position, c.position)) { return; }
        drawCrust |= palette.volcanic();
        if (wall && naturalBank(a, b, c) && sculptedBank(scene.tile(at))) {
            int packed = cliffPalette(base, palette.first(), palette.second(), palette.third());
            cliffPoint(t.a(), palette, packed);
            cliffPoint(t.b(), palette, packed);
            cliffPoint(t.c(), palette, packed);
            return;
        }
        // Main index (6 bits) and four logical families (4 bits each) fit exactly in the flat material word.
        int main = terrainSlot(base, wall) | families(base, palette.first(), palette.second(), palette.third());
        int first = terrainSlot(palette.first(), wall);
        int second = terrainSlot(palette.second(), wall);
        int third = terrainSlot(palette.third(), wall);
        blendPoint(t.a(), palette, main, first, second, third);
        blendPoint(t.b(), palette, main, first, second, third);
        blendPoint(t.c(), palette, main, first, second, third);
        if (separateTops && level(a) && level(b) && level(c)) { deferTop(); }
    }

    @Override
    public void ground(Coords at, VulkanGround.Layer material, TerrainVertex a, TerrainVertex b, TerrainVertex c,
          BoardSurface shore) {
        beginHex(at);
        if (!prepareFace(a.position, b.position, c.position)) { return; }
        int family = material.family();
        // TerrainSculpt.shadeColor tags unprojected cliffs with .5. Keep clipped wet rock and fixed panels intact.
        if (naturalBank(a, b, c) && layeredBank(scene.tile(at), family)) {
            int packed = cliffPalette(family, family, family, family);
            cliffPoint(a, packed);
            cliffPoint(b, packed);
            cliffPoint(c, packed);
            return;
        }
        if (a.color.b == .5f && planting.riverbed() && TerrainShore.clearWater(scene.tile(at))
              && family < BoardSurfaceBlend.CRUST && family != BoardScene.Surface.CONCRETE.ordinal()
              && bankSlope(a.normal, b.normal, c.normal)) {
            int main = terrainSlot(family, true) | families(family, family, family, family);
            int top = terrainSlot(family, false);
            bankPoint(a, main, top);
            bankPoint(b, main, top);
            bankPoint(c, main, top);
            return;
        }
        var layer = surfaces.computeIfAbsent(material.name(), this::surface);
        drawCrust |= family >= BoardSurfaceBlend.CRUST;
        groundPoint(a, layer, material, shore);
        groundPoint(b, layer, material, shore);
        groundPoint(c, layer, material, shore);
        if (separateTops && level(a) && level(b) && level(c)) { deferTop(); }
    }

    private static boolean naturalCliff(BoardRelief.Shade shade) {
        return shade != null && shade.kind() == BoardRelief.Kind.CLIFF && !Float.isFinite(shade.projection());
    }

    // A cliff can be owned by the pool above it. Continue the surrounding ground's layers
    // on all exposed natural faces, including volcanic banks and dry slopes under a stream.
    private static boolean sculptedBank(BoardScene.Tile tile) {
        return BoardSurfaceBlend.naturalBank(tile) || tile != null && (tile.liquid().volcanic()
              || TerrainShore.clearWater(tile) && tile.surface() != BoardScene.Surface.CONCRETE);
    }

    private static boolean layeredBank(BoardScene.Tile tile, int family) {
        return family < BoardSurfaceBlend.CRUST && family != BoardScene.Surface.CONCRETE.ordinal()
              && sculptedBank(tile);
    }

    private static boolean bankSlope(Vector3 a, Vector3 b, Vector3 c) {
        return a != null && b != null && c != null && Math.max(a.z, Math.max(b.z, c.z)) > BANK_UP;
    }

    private static boolean naturalBank(TerrainVertex a, TerrainVertex b, TerrainVertex c) {
        return a.color.b == .5f && b.color.b == .5f && c.color.b == .5f;
    }

    private static int families(int base, int first, int second, int third) {
        return base << 6 | first << 10 | second << 14 | third << 18;
    }

    // A cliff resolves its layers by family. This frees the three secondary slots for the lower
    // ground's four shares, and the main slot for the authored blend, without widening a vertex.
    private int cliffPalette(int base, int first, int second, int third) {
        int mask = 1 << base | 1 << first | 1 << second | 1 << third;
        cliffFamilies |= mask;
        if (capture != null) { capture.cliffs |= mask; }
        return families(base, first, second, third);
    }

    // A wall's negative scale carries both its exposure and the hardness of the bed forming its ledges.
    // Leave a full unit between exposure ranges so mesh.vert can recover both before interpolation.
    private static float cliffScale(float exposure, float hardness) {
        return -1 - Math.clamp(exposure, 0, 1) - 2 * share(hardness);
    }

    private void cliffPoint(Vector3 p, BoardRelief.Shade shade, int packed) {
        position(p, shade.normal(), cliffScale(shade.level(), shade.tint()), shade.occlusion());
        vertices.add(1, 0, 0, 0);
        vertices.add(-2, shade.foot(), 1 + Math.max(0, shade.rim()), -1 - packed);
        weld(p);
    }

    private void cliffPoint(TerrainVertex v, int packed) {
        position(v.position, v.normal, cliffScale(v.color.g, v.color.a), v.color.r);
        vertices.add(1, 0, 0, 0);
        profile(v, -2, packed);
        weld(v.position);
    }

    private static int share(float value) {
        return Math.round(63 * Math.clamp(value, 0, 1));
    }

    private void cliffPoint(TerrainBlend.Point point, TerrainBlend.Palette palette, int packed) {
        var v = point.vertex();
        position(v.position, v.normal, cliffScale(v.color.g, v.color.a), v.color.r);
        weights(point.cover(), palette);
        var foot = point.foot();
        int lower = foot == BoardSurfaceBlend.NO_FOOT ? 0 : share(foot.weight(palette.base()))
              | share(palette.slot(foot, palette.first())) << 6
              | share(palette.slot(foot, palette.second())) << 12
              | share(palette.slot(foot, palette.third())) << 18;
        profile(v, -2 - lower, packed | share(point.cover().interpolation()));
        weld(v.position);
    }

    private void bankPoint(TerrainVertex v, int main, int top) {
        float cover = BoardRelief.smooth((v.normal.z - BANK_UP) / .29f);
        position(v.position, v.normal, 1, v.color.r);
        vertices.add(1 - cover, cover, 0, 0);
        profile(v, -2 - top, main);
        weld(v.position);
    }

    @Override
    public void arch(Coords owner, int family, BoardBridge.Facet face, Map<Vector3, Vector3> normals,
          Set<Vector3> top, float crest) {
        boolean rim = face.part() == BoardBridge.Part.RIM;
        boolean ramp = face.part() == BoardBridge.Part.TOP;
        boolean profile = planting.needsProfile();
        if (!rim && !profile) {
            triangle(owner, VulkanGround.material(family, !ramp), face.a(), face.b(), face.c(),
                  normals.get(face.a()), normals.get(face.b()), normals.get(face.c()), null);
            return;
        }
        beginHex(owner);
        if (!prepareFace(face.a(), face.b(), face.c())) { return; }
        if (!rim) {
            // Continue the bank's exposed strata under the span. No soil cap or talus at the soffit.
            // A ramp carries the incline beside it: soil, with its worn lip at the crest.
            int packed = cliffPalette(family, family, family, family);
            for (var p : List.of(face.a(), face.b(), face.c())) {
                var n = normals.get(p);
                float light = 1 + .19f * Math.min(0, n.z);
                cliffPoint(p, ramp ? new BoardRelief.Shade(n, BoardRelief.Kind.CLIFF, light, 0, 99, (crest - p.z) / metres, 1)
                      : new BoardRelief.Shade(n, BoardRelief.Kind.CLIFF, light, 1, 99, 99, .5f), packed);
            }
            return;
        }
        // Fade from the walking surface to exposed rock across the rim. Use the same height-aware
        // weights for colour, normals and finish, with each material at its own physical scale.
        int main = terrainSlot(family, false) | families(family, family, family, family);
        int wall = terrainSlot(family, true);
        for (var p : List.of(face.a(), face.b(), face.c())) {
            var n = normals.get(p);
            float rock = top.contains(p) ? 0 : .48f + .52f * BoardRelief.smooth((1 - n.z) / .22f);
            position(p, n, profile ? 1.72f : 1 / metres, 1);
            vertices.add(1 - rock, rock, 0, 0);
            if (profile) { vertices.add(-2 - wall, 99, groundTag(99, 0), -1 - main); }
            else { vertices.add(wall, 0, 0, -1 - main); }
            weld(p);
        }
    }

    @Override
    public void muddyDeck(Coords owner, VulkanGround.Layer material, BoardBridge.Facet face,
          Map<Vector3, Vector3> normals, Map<Vector3, Float> drop) {
        beginHex(owner);
        if (!prepareFace(face.a(), face.b(), face.c())) { return; }
        var layer = surfaces.computeIfAbsent(material.name(), this::surface);
        for (var p : List.of(face.a(), face.b(), face.c())) {
            position(p, normals.get(p), layer.scale(), 1);
            // The signed drop from the local walking surface must bypass the clamped colour channels.
            vertices.add(1, -1 - Math.min(8, drop.getOrDefault(p, 0f)), 1, material.family());
            single(layer);
            weld(p);
        }
    }

    private void groundPoint(TerrainVertex v, Surface layer, VulkanGround.Layer material, BoardSurface shore) {
        if (material == VulkanGround.CONCRETE_WALL && v.color.b < .625f) {
            // Water clipping preserves both wall distances. Depth-zero water tags the rim by its sign.
            float projection = v.color.b == .45f ? (v.color.a - .5f) * (2 * (float) Math.PI) : Float.NaN;
            float column = v.color.b == .45f ? v.color.g : .5f;
            slabPoint(v.position, v.normal, layer, column, v.uv.x, v.uv.y < 0 ? -1 - v.uv.y : v.uv.y, projection);
        } else {
            // Clipping into a water sheet moves the rock's tint from alpha to the spare UV.
            float tint = material.stone() ? (v.color.b < .999f ? v.uv.y : v.color.a) : -1;
            terrainPoint(v.position, v.normal, layer, material.family(), groundLight(v), tint);
        }
        if (!planting.needsProfile()) {
            single(layer);
        } else if (shore != null && v.color.b >= .999f) {
            // Spray coats exposed rocks near a cascade. Continue the shore profile onto them
            // with a nonnegative height so they never receive an underwater tint.
            float height = (v.position.z - shore.bankWaterHeight(v.position)) / metres;
            float tag = shore.steppedWater() ? shoreTag(true, false, false, v.uv.x) : groundTag(99, 0);
            vertices.add(-1, height, tag, -1 - terrainSlot(layer));
        } else {
            profile(v, -1, terrainSlot(layer));
        }
        weld(v.position);
    }

    // Negative roughness identifies projected ground in the lit pass. Authored mesh UVs remain untouched.
    private void single(Surface layer) {
        vertices.add(-1 - layer.material().roughness(), layer.material().metallic(), 0, layer.index());
    }

    private int terrainSlot(int family, boolean wall) {
        return terrainSlot(surfaces.computeIfAbsent(VulkanGround.material(family, wall).name(), this::surface));
    }

    // Profiled single-material vertices need the same lookup as blended ground, even on a bare board.
    private int terrainSlot(Surface layer) {
        terrainSlots = Math.max(terrainSlots, layer.index() + 1);
        if (capture != null) { capture.slots = Math.max(capture.slots, layer.index() + 1); }
        return layer.index();
    }

    private void weights(BoardSurfaceBlend.Cover cover, TerrainBlend.Palette palette) {
        vertices.add(cover.weight(palette.base()), palette.slot(cover, palette.first()),
              palette.slot(cover, palette.second()),
              palette.slot(cover, palette.third()));
    }

    private void blendPoint(TerrainBlend.Point point, TerrainBlend.Palette palette,
          int main, int first, int second, int third) {
        var v = point.vertex();
        float scale = planting.needsProfile() ? 1 + point.cover().interpolation() : 1 / metres;
        position(v.position, v.normal, scale, groundLight(v));
        weights(point.cover(), palette);
        // Negative W selects the terrain table. Other surfaces retain ordinary texture array indices.
        if (planting.needsProfile()) {
            // Three 6-bit indices fit exactly in one float, freeing two components without widening the mesh.
            profile(v, -2 - (first | second << 6 | third << 12), main);
        } else {
            vertices.add(first, second, third, -1 - main);
        }
        weld(v.position);
    }

    // Clear depth-zero bars use -0.5, deeper water -1, frozen beds -1.5 and other liquids -2.
    // Each half step also stores 99 metres of cliff-foot distance. Decode before interpolation in mesh.vert.
    private static float shoreTag(boolean clear, boolean shallow, boolean frozen, float foot) {
        float kind = frozen ? -1.5f : clear ? (shallow ? -.5f : -1) : -2;
        return kind - Math.clamp(foot, 0, 99) / 256;
    }

    // BoardRelief.cliffTint stores the nearest step as .3 + .1 per level. Each level gets
    // a 128-metre interval with room for the entire 0..99 m distance to the foot.
    private static float groundTag(float foot, float tint) {
        return -3 - foot - 128 * Math.round(Math.clamp((tint - .3f) * 10, 0, 7));
    }

    // Only actual crater vertices carry the plateau level. As with groundTag, retain the 0..99 m distance.
    private static float impactRim(float rim, float level) {
        return rim + 128 * (65 + Math.round(level));
    }

    // In mesh.vert: (rim, groundTag) on dry ground, (depth, 1 + height) on walls.
    private void profile(TerrainVertex v, int slots, int main) {
        // GpuWaterCover stores a fractional level in blue bytes 224..254 on clipped rock. 255 is dry.
        boolean wetRock = v.color.b >= .875f && v.color.b < .999f;
        if (wetRock || (v.color.b < .125f && v.color.a < .25f)) {
            float fraction = wetRock ? (v.color.b * 255 - 224) / 30 : 8 * v.color.b;
            float water = (v.color.g * 255 - 64 + fraction) * BoardGeometry.level() - BoardGeometry.hexScale();
            // TerrainShore.shoreTint reserves the first 16 alpha codes for clear water.
            float tag = shoreTag(v.color.a < 16 / 255f, !wetRock && v.uv.y < 0, false, v.uv.x);
            vertices.add(slots, (v.position.z - water) / metres, tag, -1 - main);
        } else if (v.color.b >= .375f && v.color.b < .625f) {
            vertices.add(slots, v.uv.y, 1 + Math.max(0, v.uv.x), -1 - main);
        } else {
            float foot = v.color.b < .125f ? Math.max(0, v.uv.y) : 99;
            float rim = v.color.b < .125f ? v.uv.x : 99;
            if (v.color.b == TerrainSculpt.IMPACT) { rim = impactRim(rim, v.color.g * 255 - 64); }
            vertices.add(slots, rim, groundTag(foot, v.color.a), -1 - main);
        }
    }

    @Override
    public void textured(Coords at, String name, TerrainVertex a, TerrainVertex b, TerrainVertex c) {
        beginHex(at);
        // Explicit UVs and vertex colours are independent of the same finish projected onto terrain.
        var layer = surfaces.computeIfAbsent("mesh/" + name, this::surface);
        texturedPoint(a, layer);
        texturedPoint(b, layer);
        texturedPoint(c, layer);
    }

    private void texturedPoint(TerrainVertex v, Surface layer) {
        vertices.add(v.position.x, v.position.y, v.position.z);
        vertices.add(v.normal.x, v.normal.y, v.normal.z);
        vertices.add(v.uv.x, v.uv.y);
        vertices.add(v.color.r, v.color.g, v.color.b, v.color.a);
        vertices.add(layer.material().roughness(), layer.material().metallic(), 0, layer.index());
        weld(v.position);
    }

    private void terrainPoint(Vector3 p, Vector3 n, Surface layer, int family, float occlusion, float rockTint) {
        // Both sides of a clipped waterline must use the same bedding and mineral tint.
        if (rockTint >= 0 && GpuScatter.arid(family)) {
            // Dust settles on the upper faces of a sandstone fragment.
            float dust = Math.max(0, n == null ? face.z : n.z);
            float pigment = (.57f + .51f * rockTint) * (.79f + .32f * dust);
            position(p, n, layer.scale() * (.72f + .65f * rockTint), -occlusion);
            vertices.add(pigment, pigment * (.92f + .08f * dust), pigment * (.86f + .14f * dust), family);
        } else if (rockTint >= 0) {
            boolean granite = layer.material().id().equals(GpuScatter.GRANITE);
            float pigment = granite ? .52f + .59f * rockTint : .65f + .45f * rockTint;
            float warmth = .08f * (2 * rockTint - 1) - (granite ? .065f : 0);
            float grain = granite ? 3.4f + 1.8f * rockTint : 2 + 1.4f * rockTint;
            position(p, n, layer.scale() * grain, -occlusion);
            vertices.add(pigment * (1 + warmth), pigment, pigment * (1 - warmth), family);
        } else {
            position(p, n, layer.scale(), occlusion);
            vertices.add(1, 1, 1, family);
        }
    }

    // A cast wall uses the three pigment channels for height, depth and fixed rim azimuth, even on a board
    // without a ground profile. Negative red distinguishes it from a tinted surface in mesh.frag.
    // Contact shading is evaluated per fragment, leaving the other UV free for the corner position.
    private void slabPoint(Vector3 p, Vector3 n, Surface layer, float column, float height, float depth,
          float projection) {
        position(p, n, layer.scale(), column);
        if (!Float.isFinite(projection)) { projection = (float) Math.atan2(face.y, face.x); }
        vertices.add(-1 - Math.max(0, height), depth, projection, VulkanGround.CONCRETE_WALL.family());
    }

    private void point(Vector3 p, Vector3 n, Surface layer, BoardSurface surface, VulkanGround.Layer material,
          BoardRelief.Shade shade) {
        boolean rock = shade != null && shade.kind() == BoardRelief.Kind.ROCK;
        float occlusion = shade == null ? 1 : shade.occlusion();
        if (shade != null && shade.kind() == BoardRelief.Kind.PIT_WALL) { occlusion = pitHeight(shade.rim()); }
        if (material == VulkanGround.CONCRETE_WALL && shade != null && !rock) {
            slabPoint(p, n, layer, shade.level(), shade.rim(), shade.foot(), shade.projection());
        } else if (shade == null && surface != null && surface.tile.bare()) {
            float dust = 1 - surface.drySediment(p);
            position(p, n, layer.scale(), occlusion);
            vertices.add(dust, dust, dust, material.family());
        } else {
            terrainPoint(p, n, layer, material.family(), occlusion, rock ? shade.tint() : -1);
        }
        if (surface == null || !planting.needsProfile()) {
            single(layer);
        } else {
            int main = terrainSlot(layer);
            boolean ground = shade != null && shade.kind() == BoardRelief.Kind.GROUND;
            boolean drowned = shade != null && shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
            float foot = ground ? Math.max(0, shade.foot()) : 99;
            if (surface.tile.liquid().present() && !surface.tile.liquid().molten() && !surface.tile.vacuumIce()
                  && (shade == null || ground || drowned || rock)) {
                float water = ground ? surface.bankWaterHeight(p) : surface.waterHeight(p.x, p.y);
                float tag = shoreTag(TerrainShore.clearWater(surface.tile), !rock && surface.tile.waterDepth() == 0,
                      surface.tile.frozen(), drowned || rock ? shade.rim() : foot);
                vertices.add(-1, (p.z - water) / metres, tag, -1 - main);
            } else if (shade != null && shade.kind().cliff()) {
                vertices.add(-1, shade.foot(), 1 + Math.max(0, shade.rim()), -1 - main);
            } else {
                float rim = ground ? shade.rim() : 99;
                if (ground && shade.impact()) { rim = impactRim(rim, shade.level()); }
                vertices.add(-1, rim, groundTag(foot, ground ? shade.tint() : 0), -1 - main);
            }
        }
        weld(p);
    }

    // Ordinary projected surfaces carry occlusion in [0, 1]. On abyss walls carry the height
    // above the cap in levels instead. All six sides share this datum even at unequal rims.
    private float pitHeight(float metresAboveCap) {
        return 2 + metresAboveCap * metres / BoardGeometry.level();
    }

    private float groundLight(TerrainVertex v) {
        return v.color.b == .6f ? pitHeight(v.uv.x) : v.color.r;
    }

    private void position(Vector3 p, Vector3 n, float scale, float occlusion) {
        if (n == null || n.isZero()) { n = face; }
        vertices.add(p.x, p.y, p.z);
        vertices.add(n.x, n.y, n.z);
        // Projected surfaces carry scale and AO. Negative AO marks loose rock for mesh.frag.
        vertices.add(scale, occlusion);
    }

    private void weld(Vector3 p) {
        int size = vertices.size;
        indices.add(welded.weldLast());
        if (vertices.size == size) { box.ext(p); }
    }

    @Override
    public void patch(Coords at, String name, float[] data, int count, short[] order, int length) {
        beginHex(at);
        var layer = surfaces.computeIfAbsent(name, this::surface);
        // The mask region occupies the second lane. Both road finish factors fit in the first as UNORM12.
        int finish = Math.round(Math.clamp(layer.material().roughness(), 0, 1) * 4095) << 12
              | Math.round(Math.clamp(layer.material().metallic(), 0, 1) * 4095);
        int base = vertices.size / 16;
        for (int i = 0; i < count * 16; i += 16) {
            box.ext(data[i], data[i + 1], data[i + 2]);
            data[i + 12] = finish;
            data[i + 15] = layer.index();
        }
        vertices.addAll(data, 0, count * 16);
        for (int i = 0; i < length; i++) { indices.add(base + Short.toUnsignedInt(order[i])); }
    }

    @Override
    public void water(Coords at, float[] data, int[] order, VulkanWater.Layout atlas) {
        beginHex(at);
        int base = vertices.size / 16;
        // Cull the displaced surface and include offscreen crests in the refractive snapshot.
        float lift = BoardRelief.metres(atlas == null ? GpuWaterWaves.MAX_LAVA_LIFT : .5f * GpuOcean.MAX_WAVE_HEIGHT);
        for (int i = 0; i < data.length; i += 16) {
            box.ext(data[i], data[i + 1], data[i + 2] - lift);
            box.ext(data[i], data[i + 1], data[i + 2] + lift);
        }
        // Magma shares this sink but never samples the refractive snapshot.
        if (waterRegions != null) {
            var key = new Coords(at.getX() / WATER_REGION_SIZE, at.getY() / WATER_REGION_SIZE);
            waterRegions.computeIfAbsent(key, ignored -> new BoundingBox().inf()).ext(box);
        }
        vertices.addAll(data);
        // Field placement belongs to this upload. Cached water vertices can serve a later atlas.
        if (atlas != null) {
            float inverse = 1 / atlas.spacing();
            for (int i = base * 16; i < vertices.size; i += 16) {
                vertices.items[i + 13] = inverse;
                vertices.items[i + 14] = atlas.firstX();
                vertices.items[i + 15] = atlas.firstY();
            }
        }
        for (int index : order) { indices.add(base + index); }
    }

    private void endSection(VulkanGeometry previous) {
        geometry.section(groundFloats / 16, groundIndices, draws.size(), previous);
    }

    private void endHex() { endHex(0); }

    @Override
    public void bridge(boolean active) {
        if (editor == null) { return; }
        endHex();
        editor.route = active;
    }

    @Override
    public void feature(BoardScene.Tile tile, BoardScene.Feature feature) {
        currentFeature = feature;
        if (editor != null) {
            editor.route = feature != null && TerrainRoutes.routeFeature(tile, feature);
            editor.authored = feature != null && GpuAuthoredBuilding.supports(feature) ? feature.decoration().id() : null;
        }
    }

    @Override
    public void endHex(float stoneDiameter) {
        // Whole crust draws retain all projections. Only dry ground can use the top pipeline.
        int count = levelTriangles.size;
        if (count > 0) {
            indices.addAll(levelTriangles);
            levelTriangles.clear();
        }
        if (indices.size > firstIndex) { endHex(stoneDiameter, drawCrust || stoneDiameter > 0 ? 0 : count, indices.size); }
    }

    // Only the top axis contributes for n.z >= .87 in mesh.frag. This cone is convex, so a
    // triangle with all three normals inside stays there under perspective interpolation.
    private static boolean level(Vector3 n) {
        return n != null && n.z > 0 && n.x * n.x + n.y * n.y < .32f * n.z * n.z;
    }

    private static boolean level(BoardRelief.Shade shade, Vector3 n) {
        return shade != null && shade.kind() == BoardRelief.Kind.GROUND && shade.foot() > 0 && level(n);
    }

    private static boolean level(TerrainVertex v) {
        // Keep rocks, banks and the ground touching a wall in their original tie order.
        return v.color.b < .125f && v.color.a >= .25f && v.uv.y > 0 && level(v.normal);
    }

    private void deferTop() {
        // Keep the exposed board cut ahead of any later tops along its shared rim.
        if (perimeter && indices.size != firstIndex + 3) { return; }
        // Move only the indices. Welding and the editor cache still share all vertices.
        levelTriangles.addAll(indices.items, indices.size - 3, 3);
        indices.size -= 3;
    }

    private void endHex(float stoneDiameter, int levelCount, int end) {
        if (capture != null) {
            capture.ranges.add(new Range(owner, end - firstIndex, new BoundingBox(box), stoneDiameter,
                  drawCrust, levelCount));
        }
        int limit = end - levelCount;
        if (limit > firstIndex) { appendGround(stoneDiameter, limit); }
        if (levelCount > 0) {
            levelDraws.set(draws.size());
            appendGround(0, end);
        }
        box.inf();
        welded.clear();
    }

    private void appendGround(float stoneDiameter, int end) {
        if (drawCrust) {
            hasCrust = true;
            drawCrust = false;
        }
        box.getCenter(center);
        bounds.add(center.x, center.y, center.z, center.dst(box.max));
        extent.ext(box);
        int first = instances.size / InstancePass.INSTANCE_FLOATS;
        place(instances, owner, identity);
        if (stoneDiameter > 0) {
            chunk.box.ext(box);
            chunk.stoneDiameter = Math.max(chunk.stoneDiameter, stoneDiameter);
            instances.items[instances.size - 1] = groups.size();
        }
        draws.add(new Draw(groundIndices + firstIndex, end - firstIndex, 0, first, 1,
              stoneDiameter > 0 ? VulkanLod.STONES | VulkanLod.FINE_STONES : 0));
        firstIndex = end;
    }

    @Override
    public void stone(Coords at, BoardScene.Surface family, BoardRelief.Stone pose) {
        if (capture != null) { capture.stones.add(new CachedStone(at, family, pose)); }
        var output = stones.computeIfAbsent(VulkanStone.key(family, pose), key -> {
            var records = new FloatArray();
            var material = sharedMaterial(GpuScatter.stoneMaterial(key.family()));
            placements.add(new Group(key.model(material, assets, 0), Map.of(VulkanLod.FINE_STONES, records)));
            placements.add(new Group(key.model(material, assets, 1), Map.of(VulkanLod.STONES, records)));
            return records;
        });
        // The model has unit radius and height. Pack the two scales directly into the rigid instance.
        float radius = pose.radius(), height = pose.height();
        output.add(pose.x(), pose.y(), pose.z(), radius);
        output.add((float) Math.cos(pose.turn()), (float) Math.sin(pose.turn()), height, 0);
        output.add(0, 0, 0, 0);
        output.add(0, id(scene, at), 0, groups.size());
        float diameter = (float) Math.hypot(2 * radius, height);
        chunk.stoneDiameter = Math.max(chunk.stoneDiameter, diameter);
        center.set(pose.x(), pose.y(), pose.z() + height * .5f);
        chunk.box.ext(center, diameter * .5f);
        extent.ext(center, diameter * .5f);
    }

    private void place(FloatArray output, Coords at, Matrix4 transform) {
        GpuTreeInstances.append(output, transform);
        // The wind lanes are unused before culling. Consume the editor tags at pack time.
        output.add(editor == null ? 0 : editor.identifier(), editor != null && editor.route ? 1 : 0, 0, 0);
        output.add(0, id(scene, at), 0, 0);
    }

    private void prop(FloatArray output, Coords at, Matrix4 transform, VulkanModel model, int mask) {
        place(output, at, transform);
        int first = output.size - InstancePass.INSTANCE_FLOATS;
        // An installed floor cut cannot follow a moved shell. Restore it with the rebuilt footprint.
        if (editor != null && editor.authored != null && mask == VulkanLod.FLOORS) { output.items[first + 10] = 1; }
        // Placed objects can share the cutaway, but only the building and its panes lose power.
        if (building || placedGroup != null) {
            output.items[first + 11] = building && unpowered.get(scene.index(at)) ? -1 : 1;
        }
        // Negative x marks structures for surface damage. White retains the original -1.
        output.items[first + 12] = buildingPaint - (1 << 24);
        output.items[first + 15] = placedGroup == null ? groups.size() : placedGroup.index;
        float[] sphere = model.bounds();
        center.set(sphere[0], sphere[1], sphere[2]).mul(transform);
        float radius = sphere[3] * Math.max(Math.abs(output.items[first + 3]), output.items[first + 6]);
        chunk.hasStructures = true;
        chunk.box.ext(center, radius);
        // Each near part once, including standard pipes. Fine pipe tessellation and distant LODs are alternatives.
        if (receiver != null && (mask & VulkanLod.NEAR) != 0) {
            var part = pick(at, transform, model);
            buildings.add(part);
            if (building || "industrial".equals(receiver)
                  || currentFeature != null && currentFeature.asset().startsWith("scenery/sport/")) {
                foundation(part);
            }
            if (placedGroup != null) { cutaways.include(scene.tile(at), part.bounds()); }
        }
        // Fit a label to the complete near assembly, independent of the view's current detail level.
        if ((mask & (VulkanLod.NEAR | VulkanLod.authored(VulkanLod.NEAR))) != 0) {
            structure.ext(model.box(), transform);
        }
    }

    private VulkanBuildingPick pick(Coords at, Matrix4 transform, VulkanModel model) {
        var faces = pickMeshes.computeIfAbsent(model, VulkanBuildingPick.Faces::borrow);
        var part = new VulkanBuildingPick(at, transform, receiver, model.box(), faces, terrainOwned, placedGroup);
        if (editor != null) { editor.include(part, model.box()); }
        return part;
    }

    @Override
    public void beginObjects() {
        chunk = new VulkanLod.Group();
        receiver = "ground";
    }

    @Override
    public void object(Coords at, BoardDecoration object, Matrix4 transform) {
        placedGroup = null;
        terrainOwned = object != null && BoardFeatures.terrainOwned(object);
        if (editor != null) { editor.begin(at, object, transform); }
        if (object != null && BoardBillboard.ASSET.equals(object.asset())) {
            nightLights(at, transform, BoardBillboardMesh.lights(object.billboard()));
        }
    }

    @Override
    public void placed(String id, float side, boolean small) {
        String pin = editor != null && small && !terrainOwned ? id : null;
        var size = new VulkanLod.Placed(side, small, pin);
        // The chunk's own group comes first. Keep batching by shared mesh, even for different object scales.
        placedGroup = sizes.computeIfAbsent(size,
              key -> new VulkanLod.Group(chunk.box, key, groups.size() + 1 + sizes.size()));
    }

    @Override
    public void endObjects() {
        currentFeature = null;
        if (editor != null) { editor.end(); }
        if (chunk.box.isValid()) { groups.add(chunk); }
        groups.addAll(sizes.values());
        sizes.clear();
        placedGroup = null;
        receiver = null;
        terrainOwned = false;
        structure.inf();
    }

    @Override
    public void flag(Coords at, BoardDecoration object, Matrix4 pose, Map<Coords, BoardTacticalGeometry.Surface> terrain) {
        if (flags == null) { flags = new VulkanFlags(); }
        var flag = flags.add(at, object, pose, point -> {
            var tile = BoardGeometry.tile(scene, point.x, point.y);
            var surface = tile == null ? null : terrain.get(tile.coords());
            return surface == null ? Float.NEGATIVE_INFINITY
                  : BoardSurface.sampleHeight(surface.faces(), point.x, point.y, BoardGeometry.groundZ(tile), true);
        });
        if (editor != null) { editor.flag(flag); }
    }

    private void prepareFlags(BoardAtmosphere.Settings settings) {
        if (flags == null) { return; }
        var wind = settings.effects().windVector(new Vector3());
        int rigid = buildings.size();
        for (var flag : flags.flags) {
            for (int i = 0; i < rigid; i++) {
                var solid = buildings.get(i).bounds();
                if (solid.intersects(flag.reach)) { flag.fixed.add(solid); }
            }
            trees.obstacles(flag.reach, treeModels, flag.fixed);
            float phase = BoardWind.flagPhase(flag.transform, wind, 0);
            flag.solve(phase, wind, settings.pressure().isVacuum(), List.of());
            // The broad phase uses the full reach. The narrow phase borrows this pose's exact positions.
            var part = new VulkanBuildingPick(flag.owner, identity, "ground", flag.reach, flag.faces,
                  flag.terrainOwned, null);
            buildings.add(part);
            if (editor != null) { editor.cloth(flag, part); }
        }
    }

    private void appendFlags(VulkanTextures textures) {
        flags.firstDraw = draws.size();
        flags.firstIndex = indices.size;
        flags.firstInstance = instances.size / InstancePass.INSTANCE_FLOATS;
        for (var flag : flags.flags) {
            flag.prepare(vertices.size / 16, textures.layer(flag.material));
            flag.reach.getCenter(center);
            bounds.add(center.x, center.y, center.z, center.dst(flag.reach.max));
            draws.add(new Draw(indices.size, VulkanFlags.ORDER.length, flag.firstVertex,
                  instances.size / InstancePass.INSTANCE_FLOATS, 1, 0));
            place(instances, flag.owner, identity);
            if (editor != null) { instances.items[instances.size - 8] = editor.cloth(flag); }
            vertices.addAll(flag.packed);
            indices.addAll(VulkanFlags.ORDER);
        }
        extent.ext(flags.bounds);
    }

    @Override
    public void beginStructure(BoardScene.Feature feature) {
        building = feature.kind() == BoardScene.FeatureKind.BUILDING;
        receiver = BoardFeatures.receiver(feature);
        buildingPaint = RigidGlb.buildingPaint(feature.colours());
    }

    @Override
    public void endStructure(Coords at) {
        if (building) { cutaways.include(scene.tile(at), structure); }
        building = false;
        receiver = null;
        buildingPaint = 0xffffff;
        if (!structure.isValid()) { return; }
        roof(at, structure);
        structure.inf();
    }

    /** Keep the tallest prop or all the props on a bridge. */
    private void roof(Coords at, BoundingBox placed) {
        var current = roofs.get(at);
        if (current == null) { roofs.put(at, new BoundingBox(placed)); }
        else if (bridges.containsKey(at)) { current.ext(placed); }
        else if (placed.max.z > current.max.z) { current.set(placed); }
    }

    @Override
    public void add(Coords at, RigidGlb.Data source, Matrix4 transform, boolean baked, int mask) {
        VulkanModel.Parts group;
        if (!GpuTreeInstances.instanceable(transform)) {
            // Tilt and unequal scales do not fit the instance format. Transform indexed primitives directly,
            // keeping each crystal closed and avoiding a triangle-list copy at large world coordinates.
            var local = new Matrix4(transform).setTranslation(0, 0, 0);
            transform = new Matrix4().setToTranslation(transform.getTranslation(new Vector3()));
            group = VulkanModel.Parts.of(source, local);
        } else {
            group = sharedModel(source, baked);
        }
        add(at, group, transform, mask);
    }

    @Override
    public void add(Coords at, VulkanModel.Parts group, Matrix4 transform, int mask) {
        var runs = placementsByModel.computeIfAbsent(group, ignored -> new LinkedHashMap<>());
        if (runs.isEmpty()) {
            if (group.solid() != null) { placements.add(new Group(group.solid(), runs)); }
            if (group.glass() != null) { panes.add(new Group(group.glass(), runs)); }
        }
        int key = placedGroup != null && placedGroup.placed.small() ? VulkanLod.small(mask) : mask;
        prop(runs.computeIfAbsent(key, ignored -> new FloatArray()), at, transform, group.shape(),
              group.solid() == null ? 0 : mask);
        falls.structure(at, currentFeature, group.solid(), transform, mask, buildingPaint, unpowered);
        // Authored slices include their floors in the same picking record as their shell.
        if (mask == VulkanLod.FLOORS && receiver != null && group.support() != null
              && scene.tile(at).cover().reference() == null) {
            buildings.add(pick(at, transform, group.support()));
        }
    }

    private VulkanModel.Parts sharedModel(RigidGlb.Data source, boolean baked) {
        return shared.computeIfAbsent(source, data -> baked
              ? new VulkanModel.Parts(VulkanModel.baked(data), null) : VulkanModel.Parts.of(data, identity));
    }

    @Override
    public BoundingBox localBounds(RigidGlb.Data source) {
        return sharedModel(source, false).shape().box();
    }

    /** Routed pipes and baked transforms are used once. Release the unwelded input after conversion. */
    @Override
    public VulkanModel unique(Coords at, RigidGlb.Data source, Matrix4 transform, int mask) {
        var solid = new VulkanModel.Builder();
        var glass = new VulkanModel.Builder();
        solid.add(source, Vector3.Zero, glass);
        // Authored panes follow the same LOD as their frame, without joining its picking or shadow mesh.
        if (!glass.empty()) { panes.add(baked(at, glass.build(), transform, mask)); }
        if (solid.empty()) { return null; }
        var group = baked(at, solid.build(), transform, mask);
        falls.structure(at, currentFeature, group.model(), transform, mask, buildingPaint, unpowered);
        placements.add(group);
        return group.model();
    }

    @Override
    public void glass(Coords at, RigidGlb.Data source, Matrix4 transform) {
        // As for floor slabs, all levels share the panes. They neither cast shadows nor join the pick shell.
        panes.add(baked(at, VulkanModel.baked(source), transform, VulkanLod.FLOORS));
    }

    private Group baked(Coords at, VulkanModel model, Matrix4 transform, int mask) {
        var record = new FloatArray(InstancePass.INSTANCE_FLOATS);
        prop(record, at, transform, model, mask);
        return new Group(model, Map.of(mask, record));
    }

    @Override
    public void authored(GpuAuthoredBuilding.Layout layout, Matrix4 transform, VulkanModel shell, List<Vector3> roof,
          VulkanModel floors) {
        if (!building || !unpowered.get(scene.index(layout.cell()))) {
            nightLights(layout.cell(), transform, GpuAuthoredBuilding.nightLights(layout));
        }
        if (shell == null) { return; }
        var part = new VulkanBuildingPick(layout.cell(), transform, shell, roof, floors);
        buildings.add(part);
        if (building) { foundation(part); }
        if (editor != null) { editor.building(layout, part); }
    }

    @Override
    public void nightLights(Coords at, Matrix4 transform, List<RigidGlb.NightLight> lamps) {
        if (lamps.isEmpty()) { return; }
        for (var lamp : BoardPropPlacement.placedLights(lamps, transform, id(scene, at) - 1)) {
            lights.add(lamp, VulkanLocalLights.Kind.NIGHT_LAMP);
        }
    }

    @Override
    public void light(Coords at, String asset, BoundingBox placed) {
        var source = GpuFungus.light(scene.height(), at, asset, placed);
        if (source != null) { lights.add(source, VulkanLocalLights.Kind.VOLUME); }
    }

    @Override
    public void tree(Coords at, String species, VulkanModel[] levels, Matrix4 transform, BoundingBox placed) {
        if (capture != null) { capture.plants.add(new Plant(at, species, new Matrix4(transform), currentFeature)); }
        falls.tree(at, currentFeature, levels, transform);
        // Retain the placed object's near pick proxy, independent of visual wind and camera LOD.
        if (receiver != null) { placedPlants.add(pick(at, transform, levels[0])); }
        else if (editor != null) {
            editor.plant(new VulkanBuildingPick(at, transform, "vegetation", levels[0].box(),
                  pickMeshes.computeIfAbsent(levels[0], VulkanBuildingPick.Faces::borrow), false, null));
        }
        light(at, species, placed);
        treeModels.putIfAbsent(species, levels);
        placement.clear();
        place(placement, at, transform);
        chunk.box.ext(placed);
        float diameter;
        if (TreeLod.pixels(species) == TreeLod.SCATTER) {
            diameter = placed.getDimensions(center).len();
            double turns = Math.atan2(placement.items[5], placement.items[4]) / (2 * Math.PI);
            placement.items[14] = BoardFeatures.SCATTER_TINT * (float) (2 * (turns - Math.floor(turns)) - 1);
        } else {
            diameter = TreeLod.diameter(levels[0].box(), transform);
        }
        if (dressing(species)) {
            chunk.shrubDiameter = Math.max(chunk.shrubDiameter, diameter);
            placement.items[15] = groups.size();
        } else if (scene.tile(at).cover().structure() > 0 || bridges.containsKey(at)) {
            roof(at, placed);
        } else {
            woodland(scene.tile(at), transform, diameter);
        }
        trees.add(chunk, species, diameter, placement.items, levels, transform);
    }

    // Long lower edges of vertical near-mesh faces locate the actual feet of walls and court kerbs.
    // Roofs, railings and the diagonals inside a face never leave a mark on the underlying pavement.
    private void foundation(VulkanBuildingPick part) {
        if (classic != null || !planting.needsProfile()) { return; }
        var mesh = part.shell();
        var a = new Vector3();
        var b = new Vector3();
        var c = new Vector3();
        for (int i = 0; i < mesh.indices().length; i += 3) {
            mesh.vertex(i, a).mul(part.transform());
            mesh.vertex(i + 1, b).mul(part.transform());
            mesh.vertex(i + 2, c).mul(part.transform());
            if (a.z > c.z) {
                var old = c;
                c = a;
                a = old;
            }
            if (b.z > c.z) {
                var old = c;
                c = b;
                b = old;
            }
            if (Math.abs(a.z - b.z) > .04f * metres || c.z < a.z + .1f * metres || a.dst2(b) < metres * metres
                  || BoardRelief.distance(c.x, c.y, a.x, a.y, b.x, b.y) > .18f * metres) { continue; }
            var under = BoardGeometry.tile(scene, (a.x + b.x) * .5f, (a.y + b.y) * .5f);
            var centre = under == null ? part.owner() : under.coords();
            int rings = (int) Math.ceil(a.dst(b) / BoardGeometry.height());
            for (var at : centre.allAtDistanceOrLess(rings)) {
                var tile = scene.tile(at);
                if (tile == null) { continue; }
                float ground = BoardGeometry.groundZ(tile);
                if (ground < a.z - .23f * metres || ground > c.z + .06f * metres) { continue; }
                float d = BoardRelief.distance(BoardGeometry.centerX(at), BoardGeometry.centerY(at), a.x, a.y, b.x, b.y);
                if (d > BoardGeometry.width() * .5f + 1.8f * metres) { continue; }
                var list = foundations.computeIfAbsent(at, key -> new FloatArray());
                // Subdividing a straight kerb for vertex colours must not multiply the fragment work.
                float ax = a.x / metres, ay = a.y / metres, bx = b.x / metres, by = b.y / metres;
                int end = list.size;
                if (end > 0 && Math.abs(list.items[end - 2] - ax) < .002f && Math.abs(list.items[end - 1] - ay) < .002f
                      && BoardRelief.distance(ax, ay, list.items[end - 4], list.items[end - 3], bx, by) < .01f) {
                    list.items[end - 2] = bx;
                    list.items[end - 1] = by;
                } else {
                    list.add(ax, ay, bx, by);
                }
            }
        }
    }

    // Only trees planted in actual woods shed a litter layer. Share a root with any neighbouring
    // ground its crown reaches, including the strip of land a sloping bank borrows from that hex.
    private void woodland(BoardScene.Tile tile, Matrix4 pose, float diameter) {
        int density = tile.cover().woods();
        if (density <= 0 || (tile.groundCover().mask() & GpuGroundMap.GRASS) == 0) { return; }
        float x = pose.val[Matrix4.M03], y = pose.val[Matrix4.M13], z = pose.val[Matrix4.M23];
        float crown = .39f + .23f * BoardTreeCoverage.target(density);
        float radius = Math.clamp(diameter * crown, 4 * metres, 11 * metres);
        for (int d = -1; d < 6; d++) {
            var receiver = d < 0 ? tile : scene.neighbor(tile, d);
            if (receiver == null) { continue; }
            var at = receiver.coords();
            float dx = Math.abs(x - BoardGeometry.centerX(at)), dy = Math.abs(y - BoardGeometry.centerY(at));
            if (BoardBiome.hexDistance(dx, dy) <= radius + BoardRelief.metres(BoardSurfaceBlend.WIDTH_METRES)) {
                roots.computeIfAbsent(at, key -> new FloatArray()).add(x / metres, y / metres, z / metres, metres / radius);
            }
        }
    }

    // Shelf and scatter fungi retain their own meshes and pigment, but disappear with shrubs in Tactical View.
    private static boolean dressing(String species) {
        return TreeLod.pixels(species) == TreeLod.SCATTER
              || BoardFungus.SCATTER.contains(species) || BoardFungus.CLIFF.contains(species);
    }

    private boolean appendTrees(VulkanTextures textures, boolean impostors) {
        boolean usesTable = false;
        for (var entry : treeModels.entrySet()) {
            var name = entry.getKey();
            var models = entry.getValue();
            int mask = dressing(name) ? VulkanLod.SHRUBS : 0;
            int start = 0, base = 0;
            VulkanModel previous = null;
            for (int level = 0; level < models.length; level++) {
                var model = models[level];
                if (impostors != model.impostor()) { continue; }
                if (model != previous) {
                    start = indices.size;
                    base = vertices.size / 16;
                    usesTable |= model.appendTo(textures, vertices, false, level);
                    if (impostors) {
                        var source = models[level - 1];
                        int address = textures.treeSurface(source, model);
                        // Each luminous colony has one tissue material. Carry its light through the last switch.
                        var tissue = source.ranges().getFirst().material();
                        float glow = tissue.fungal() ? textures.modelSurface(tissue) : 0;
                        for (int i = base * 16 + 12; i < vertices.size; i += 16) {
                            vertices.items[i] = address;
                            vertices.items[i + 1] = glow;
                        }
                    }
                    indices.addAll(model.indices());
                    previous = model;
                }
                int first = instances.size / InstancePass.INSTANCE_FLOATS;
                trees.reserve(name, level, instances, impostors);
                if (model.transmits()) { transmitting.set(draws.size()); }
                if (model.fades()) { fading.set(draws.size()); }
                draws.add(new Draw(start, model.indices().length, base, first, 0, mask));
                bounds.addAll(model.bounds());
            }
        }
        return usesTable;
    }

    static FloatArray beachEdges(BoardScene scene, Map<Coords, BoardFlow.Current> currents) {
        var open = TerrainShore.openWaters(scene);
        int cells = scene.width() * scene.height();
        // No banks at sea. Rivers and small ponds only tint sand already painted on their shores.
        if (open.cardinality() == cells || (open.isEmpty()
              && scene.tiles().stream().noneMatch(tile -> tile != null && tile.groundCover().sand() > 0))) {
            return null;
        }
        return groundRanges(scene, (tile, edges) -> {
            if (TerrainShore.nearBeach(scene, tile, currents, open)) {
                TerrainShore.appendBeach(scene, tile, currents, open, edges);
            }
        });
    }

    // Ground and planting share these lists, keyed by hex picking ID. Vector offsets keep the
    // directory and the entries together in the existing material buffer.
    private static FloatArray groundRanges(BoardScene scene, BiConsumer<BoardScene.Tile, FloatArray> append) {
        int cells = scene.width() * scene.height();
        int words = (cells + 4) & ~3;
        var edges = new FloatArray(words);
        edges.setSize(words);
        // Scene storage and the picking directory both run down each column, including empty slots.
        for (int index = 0; index < cells; index++) {
            edges.items[index] = edges.size / 4;
            var tile = scene.tiles().get(index);
            if (tile != null) { append.accept(tile, edges); }
        }
        edges.items[cells] = edges.size / 4;
        return edges.size == words ? null : edges;
    }

    private FloatArray groundRanges(Map<Coords, FloatArray> ranges) {
        return ranges.isEmpty() ? null : groundRanges(scene, (tile, records) -> {
            var local = ranges.get(tile.coords());
            if (local != null) { records.addAll(local); }
        });
    }

    private static int storeRanges(VulkanTextures textures, FloatArray ranges) {
        if (ranges == null) { return -1; }
        var data = textures.storage(ranges.size);
        int start = data.size / 4;
        data.addAll(ranges);
        return start;
    }

    private Surface terrainSurface(String material) {
        return surfaces.computeIfAbsent("terrain/surfaces/" + material, this::surface);
    }

    private int terrainSlot(String material) {
        return terrainSlot(terrainSurface(material));
    }

    /** Only these switches change the set of texture array layers reserved by the terrain build. */
    static boolean sameLayers(BoardSwitches built, BoardSwitches active) {
        if (built == active) { return true; }
        boolean second = active.on(BoardSwitch.GROUND_SECOND_LAYER);
        return built.on(BoardSwitch.GROUND_SECOND_LAYER) == second
              && (!second || built.on(BoardSwitch.GROUND_WEAR_THROUGH) == active.on(BoardSwitch.GROUND_WEAR_THROUGH));
    }

    static void coverSettings(float[] params, BoardSwitches switches) {
        if (params.length == 0) { return; }
        params[12] = switches.get(BoardSwitch.MEADOW_SHARE);
        params[13] = switches.get(BoardSwitch.CROP_SHARE);
        params[14] = switches.get(BoardSwitch.DETAIL_SCALE);
        params[23] = switches.get(BoardSwitch.DETAILED_SKY);
    }

    /** Board-static inputs. The map itself follows the camera and samples only the installed ground. */
    private VulkanMaterials.Cover cover(VulkanTextures textures, BoardSwitches switches, Surface soil, int mantle,
          int gravel, int arid, int cap, int hardpan, float[] cliffs, Surface[] variants, FloatArray beaches,
          VulkanWater water) {
        // Rain can start after installation even on a bare board. Walls also need neighbouring water levels.
        var noise = WaterDetail.rainNoisePixels();
        int size = noise.width();
        ByteBuffer copy = ByteBuffer.wrap(noise.bytes());
        if (reeds.empty() && !planting.has(GroundCoverPlan.Kind.GRASS) && !planting.needsProfile()) {
            return new VulkanMaterials.Cover(size, copy, 0, 0, null, new float[0]);
        }
        // board-parameters.glsl: light projection (written per frame), density, height, crop thresholds and flags.
        int variantStart = 100 + cliffs.length;
        int directory = variantStart + 4 * variants.length;
        float[] params = new float[directory + 4];
        params[directory] = storeRanges(textures, beaches);
        params[directory + 1] = storeRanges(textures, groundRanges(roots));
        params[directory + 2] = storeRanges(textures, groundRanges(foundations));
        System.arraycopy(cliffs, 0, params, 100, cliffs.length);
        for (int i = 0; i < variants.length; i++) {
            int at = variantStart + 4 * i;
            var layer = variants[i];
            params[at] = layer == null ? -1 : textures.coordinate(layer.material());
            if (layer == null) { continue; }
            params[at + 1] = layer.scale() * metres;
            params[at + 2] = layer.material().roughness();
            params[at + 3] = layer.material().metallic();
        }
        params[88] = mantle;
        params[89] = gravel;
        params[90] = arid;
        params[91] = BoardScene.Surface.DESERT.ordinal();
        params[92] = BoardScene.Surface.LUNAR.ordinal();
        params[93] = BoardScene.Surface.FUNGUS.ordinal();
        params[94] = BoardScene.Surface.MARS.ordinal();
        params[95] = BoardScene.Surface.TROPICAL.ordinal();
        params[96] = BoardScene.Surface.VOLCANO.ordinal();
        params[97] = cap;
        params[DESERT_SLOT] = -1;
        params[HARDPAN_SLOT] = hardpan;
        coverSettings(params, switches);
        params[15] = -1;
        params[22] = soil == null ? -1 : soil.index();
        // The ground contact pass lowers each structure by the maximum blade height.
        params[16] = extent.min.z - metres - GroundCoverPlan.MAX_HEIGHT_FRACTION * BoardGeometry.width();
        params[17] = params[16] - extent.max.z - metres;
        System.arraycopy(GpuBiomeVegetation.CROP_KEEP, 0, params, 18, 2);
        System.arraycopy(GpuBiomeVegetation.CROP_FADE, 0, params, 20, 2);
        for (var family : BoardScene.Surface.FAMILIES) {
            var surface = surfaces.get(VulkanGround.material(family.ordinal(), false).name());
            if (surface == null) { continue; }
            int layer = textures.layer(surface.material());
            int bit = 1 << family.ordinal();
            int flags = ((GpuGroundMap.GRASS & bit) != 0 ? 1 : 0) | ((GpuGroundMap.EARTH & bit) != 0 ? 2 : 0)
                  | ((GpuGroundMap.SNOW & bit) != 0 ? 4 : 0);
            if (family == BoardScene.Surface.SAND) { flags |= 8; }
            if (family == BoardScene.Surface.CONCRETE) { flags |= 16; }
            if (family == BoardScene.Surface.DESERT) { params[DESERT_SLOT] = surface.index(); }
            if (flags == 0) { continue; }
            if (layer >= 64) { throw new IllegalArgumentException("Too many ground layers"); }
            params[24 + layer] = (int) params[24 + layer] | flags;
            if (family == BoardScene.Surface.GRASS) {
                params[15] = surface.index();
            }
        }
        if (!planting.needsSoil() && !planting.has(GroundCoverPlan.Kind.GRASS) && !water.hasSurface()) {
            return new VulkanMaterials.Cover(size, copy, 0, 0, null, params);
        }
        int[] pixels = GpuBiomeSurface.table(scene).pixels();
        // RGBA8888 stores red in the high byte, so use ByteBuffer's default big-endian int view.
        var hexes = ByteBuffer.allocateDirect(pixels.length * Integer.BYTES * (water.hasWaterfalls() ? 2 : 1));
        var table = hexes.asIntBuffer().put(pixels);
        // Only maps with waterfalls carry a second layer. One nibble per side, in compass order.
        water.writeSprayRates(table, scene.width());
        return new VulkanMaterials.Cover(size, copy, scene.width(), scene.height(), hexes, params);
    }

    // Bound writable scratch to the largest section. The editor retains the same section arrays
    // that the loader uses to size the board, without keeping another copy of the packed mesh.
    private final List<VulkanGround.Mesh> groundMeshes = new ArrayList<>();
    private int groundFloats;
    private int groundIndices;

    private void stageGround(VulkanGround.Mesh mesh) {
        groundMeshes.add(mesh);
        groundFloats = Math.addExact(groundFloats, mesh.floats());
        groundIndices = Math.addExact(groundIndices, mesh.count());
        vertices.clear();
        indices.clear();
        firstIndex = 0;
    }

    private void packGround(int vertexFloats, int indexCount) {
        vertices.items = new float[vertexFloats];
        indices.items = new int[indexCount];
        for (var mesh : groundMeshes) {
            mesh.append(vertices, indices);
        }
        firstIndex = indices.size;
        groundMeshes.clear();
        groundFloats = 0;
        groundIndices = 0;
    }

    /** Reserve the final arrays before the road atlas expands the compact coats into full vertices. */
    private List<VulkanModel.Material> reserveMeshes(VulkanRoads roads, VulkanWater water, VulkanWater magma) {
        var materials = new ArrayList<VulkanModel.Material>();
        int vertexFloats = Math.addExact(groundFloats, Math.addExact(roads.vertexFloats(), water.vertexFloats()));
        int indexCount = Math.addExact(groundIndices, Math.addExact(roads.indexCount(), water.indexCount()));
        vertexFloats = Math.addExact(vertexFloats, magma.vertexFloats());
        indexCount = Math.addExact(indexCount, magma.indexCount());
        if (ice != null) {
            vertexFloats = Math.addExact(vertexFloats, ice.vertexFloats());
            indexCount = Math.addExact(indexCount, ice.indexCount());
        }
        if (flags != null) {
            materials.addAll(flags.paints.values());
            vertexFloats = Math.addExact(vertexFloats, flags.flags.size() * VulkanFlags.POINTS * 16);
            indexCount = Math.addExact(indexCount, flags.flags.size() * VulkanFlags.ORDER.length);
        }
        decals.materials(materials);
        vertexFloats = Math.addExact(vertexFloats, decals.vertexFloats);
        indexCount = Math.addExact(indexCount, decals.indexCount);
        if (classic != null) {
            vertexFloats = Math.addExact(vertexFloats, classic.blendedVertices * 16);
            indexCount = Math.addExact(indexCount, classic.blendedIndices);
        }
        // Reserve tree layers before structures so rubble can enter the palette without renumbering foliage.
        for (var models : treeModels.values()) {
            for (int i = 0; i < models.length; i++) {
                if (i > 0 && models[i] == models[i - 1]) { continue; }
                models[i].ranges().forEach(range -> materials.add(range.material()));
                vertexFloats = Math.addExact(vertexFloats, models[i].packedSize());
                indexCount = Math.addExact(indexCount, models[i].indices().length);
            }
        }
        int firstModel = materials.size();
        for (var pass : List.of(placements, falling, panes)) {
            for (var group : pass) {
                var model = group.model();
                model.ranges().forEach(range -> materials.add(range.material()));
                vertexFloats = Math.addExact(vertexFloats, model.packedSize());
                indexCount = Math.addExact(indexCount, model.indices().length);
            }
        }
        // Losing the first building that uses a finish must not renumber the intact district's textures.
        // Keep new rubble at the end so a first collapse can append it without shifting existing layers.
        materials.subList(firstModel, materials.size()).sort(Comparator
              .comparing((VulkanModel.Material m) -> m.id().startsWith(BuildingRubble.FINISH_PREFIX))
              .thenComparing(VulkanModel.Material::id));
        packGround(vertexFloats, indexCount);
        return materials;
    }

    private void appendPaint(VulkanTextures textures) {
        if (decals.meshes.isEmpty()) { return; }
        var slots = decals.slots(textures);
        for (var mesh : decals.meshes) {
            beginHex(mesh.at());
            int base = vertices.size / 16;
            vertices.addAll(mesh.vertices());
            for (int i = base * 16 + 15; i < vertices.size; i += 16) {
                vertices.items[i] = slots[(int) vertices.items[i]];
            }
            for (int index : mesh.indices()) { indices.add(base + index); }
            box.ext(mesh.box());
        }
        endHex();
        decals.meshes.clear();
    }

    private void appendGroups(List<Group> pass, VulkanTextures textures, IntArray modelRanges) {
        int first = instances.size;
        for (var group : pass) {
            int start = draws.size();
            var model = group.model();
            boolean filter = model.transmits(), fade = model.fades();
            for (var run : group.runs().entrySet()) {
                if (filter) { transmitting.set(draws.size()); }
                if (fade) { fading.set(draws.size()); }
                var records = run.getValue();
                falls.rubble(model, records, instances.size / InstancePass.INSTANCE_FLOATS);
                draws.add(new Draw(indices.size, model.indices().length, vertices.size / 16,
                      instances.size / InstancePass.INSTANCE_FLOATS, records.size / InstancePass.INSTANCE_FLOATS, run.getKey()));
                bounds.addAll(model.bounds());
                instances.addAll(records);
            }
            boolean projected = group.runs().containsKey(VulkanLod.STONES)
                  || group.runs().containsKey(VulkanLod.FINE_STONES);
            model.appendTo(textures, vertices, projected, -1);
            // Coalesce adjacent UV meshes in place. Moving the stones would change depth ties and picks.
            if (!projected && modelRanges != null && start < draws.size()) {
                if (!modelRanges.isEmpty() && modelRanges.peek() == start) {
                    modelRanges.set(modelRanges.size - 1, draws.size());
                } else {
                    modelRanges.add(start, draws.size());
                }
            }
            indices.addAll(model.indices());
        }
        cutaways.index(scene, instances, first);
    }

    private Revision finish(Picking picking, VulkanRoads roads, VulkanWater water, VulkanWater magma, Load load,
          BoardSkyVisibility.Field sky, Map<Coords, BoardFlow.Current> currents, VulkanProps scenery,
          VulkanGeometry previousGeometry, int writableLayers) {
        load.check();
        // Keep coats in their own draw range, even if the first road shares the last ground hex.
        endHex();
        int firstRoad = draws.size();
        load.progress.task.begin("roads", 1);
        var materials = reserveMeshes(roads, water, magma);
        int groundEnd = vertices.size;
        if (editor != null) { editor.route = true; }
        if (roads.split()) { roads.sections(geometry, previousGeometry, vertices.size / 16, indices.size, firstRoad); }
        var atlas = roads.pack(this, scenery.entrances());
        endHex();
        if (editor != null) { editor.route = false; }
        int afterRoad = draws.size();
        // A change to one building should not also upload every fitted road on the map.
        if (geometry != null && !roads.split() && afterRoad > firstRoad) {
            geometry.section(vertices.size / 16, indices.size, afterRoad, previousGeometry);
        }
        load.check();
        var atmosphere = load.atmosphere;
        shared.clear();
        placementsByModel.clear();
        Surface soil = null;
        if (planting.wetland()) { WaterDetail.prepareDetail(); }
        if (planting.needsSoil()) {
            soil = surfaces.computeIfAbsent("terrain/surfaces/biome-soil", this::surface);
            terrainSlot(soil);
        }
        var switches = picking.settings().switches();
        boolean relief = planting.highest > planting.lowest && switches.on(BoardSwitch.GROUND_SECOND_LAYER);
        boolean grass = surfaces.containsKey(VulkanGround.material(BoardScene.Surface.GRASS.ordinal(), false).name());
        int gravel = planting.riverbed() || (relief && grass)
              ? terrainSlot(BoardScene.Surface.DIRT.debrisMaterial()) : -1;
        int arid = -1, cap = -1, hardpan = -1;
        if (surfaces.containsKey(VulkanGround.material(BoardScene.Surface.DESERT.ordinal(), false).name())) {
            // Both uniform and mixed tops use the same physical scale and albedo layer.
            terrainSlot(BoardScene.Surface.DESERT.ordinal(), false);
            cap = terrainSlot(BoardScene.Surface.DESERT.mantleMaterial());
            if (switches.on(BoardSwitch.GROUND_SECOND_LAYER)) {
                hardpan = terrainSlot("desert-floor");
            }
            if (planting.riverbed() || relief) {
                arid = terrainSlot(BoardScene.Surface.DESERT.debrisMaterial());
            }
        }
        int mantle = -1;
        if (grass && switches.on(BoardSwitch.GROUND_SECOND_LAYER) && switches.on(BoardSwitch.GROUND_WEAR_THROUGH)) {
            mantle = terrainSlot(BoardScene.Surface.GRASS.mantleMaterial());
        }
        // Resolve the roles used on each bank, including cached editor sections and boards without relief.
        float[] cliffs = new float[4 * BoardSurfaceBlend.FAMILIES];
        Arrays.fill(cliffs, -1);
        var families = BoardScene.Surface.FAMILIES;
        for (int id = 0; id < BoardSurfaceBlend.FAMILIES; id++) {
            boolean wall = (cliffFamilies & (1 << id)) != 0;
            if (id >= BoardSurfaceBlend.CRUST) {
                // The planting pass sees bare ground. The color pass uses the shared volcanic surface.
                if (wall) { cliffs[4 * id] = terrainSlot(id, true); }
                continue;
            }
            var family = families.get(id);
            if (!wall && !surfaces.containsKey(VulkanGround.material(id, false).name())) { continue; }
            // Wind exposes the same cap on a plain and on a plateau. Adding the first cliff
            // in the editor must not change the ground across the rest of the board.
            if (wall || family == BoardScene.Surface.MARS || family == BoardScene.Surface.VOLCANO) {
                cliffs[4 * id] = terrainSlot(id, false);
                cliffs[4 * id + 1] = terrainSlot(family.mantleMaterial());
            }
            if (wall || family == BoardScene.Surface.LUNAR || family == BoardScene.Surface.ROCK
                  || family == BoardScene.Surface.DIRT) {
                cliffs[4 * id + 2] = terrainSlot(family.debrisMaterial());
            }
            // Worn dirt exposes this rock even on boards without a cliff.
            if (wall || family == BoardScene.Surface.DIRT) { cliffs[4 * id + 3] = terrainSlot(id, true); }
        }
        // A match can receive an area strike without another terrain installation.
        int scorch = -1;
        Surface burnPattern = null;
        if (!backdropOnly && (load.playing
              || scene.tiles().stream().anyMatch(t -> t.roadCuts() != 0 || HexAppearance.scorch(t.appearance()) > 0))) {
            scorch = terrainSlot("scorch-detail");
            burnPattern = terrainSurface("ground-scorch");
        }
        if (terrainSlots > 64) { throw new IllegalArgumentException("Too many terrain palette slots"); }
        // Keep the 6-bit cliff palette free for mixed ground. Direct layers in board-parameters.glsl
        // follow the per-family floors with fungal crust, exposed rock and the four tundra carpets.
        int tundraStart = families.size() + 2;
        var variants = new Surface[tundraStart + 6];
        int altitudeLayers = switches.on(BoardSwitch.GROUND_SECOND_LAYER)
              && (cliffs[4 * BoardScene.Surface.VOLCANO.ordinal() + 1] >= 0
              || cliffs[4 * BoardScene.Surface.MARS.ordinal() + 1] >= 0) ? 4 : 0;
        for (var family : families) {
            if ((planting.lowerFamilies() & (1 << family.ordinal())) == 0) { continue; }
            String floor = family.floorMaterial;
            if (floor != null) {
                variants[family.ordinal()] = terrainSurface(floor);
                altitudeLayers |= 1;
            }
        }
        if (!grass || !switches.on(BoardSwitch.GROUND_SECOND_LAYER)) { roots.clear(); }
        if (!roots.isEmpty()) {
            var meadow = BoardScene.Surface.GRASS;
            variants[meadow.ordinal()] = terrainSurface(meadow.floorMaterial);
        }
        if (surfaces.containsKey(VulkanGround.material(BoardScene.Surface.FUNGUS.ordinal(), false).name())) {
            variants[families.size()] = terrainSurface(BoardScene.Surface.FUNGUS.debrisMaterial());
            variants[families.size() + 1] = terrainSurface(BoardScene.Surface.FUNGUS.wallMaterial());
            altitudeLayers |= 2;
        }
        if (planting.has(GroundCoverPlan.Kind.TUSSOCK)) {
            // The biome blends through the neighbouring ground, including other geology.
            for (var family : families) {
                if (!surfaces.containsKey(VulkanGround.material(family.ordinal(), false).name())) { continue; }
                switch (family) {
                    case FUNGUS -> variants[tundraStart + 1] = terrainSurface("tundra-mat");
                    case LUNAR, MARS, VOLCANO -> variants[tundraStart + 2] = terrainSurface("tundra-crust");
                    default -> {
                        variants[tundraStart] = terrainSurface(GpuAssets.TUNDRA_CARPETS.get(0));
                        variants[tundraStart + 3] = terrainSurface(GpuAssets.TUNDRA_CARPETS.get(1));
                    }
                }
            }
        }
        if (planting.mud()) { variants[tundraStart + 4] = terrainSurface("biome-mud"); }
        var beaches = planting.riverbed() ? beachEdges(scene, currents) : null;
        if (beaches != null) { variants[tundraStart + 5] = terrainSurface(TerrainShore.BEACH_MATERIAL); }
        // Keep the terrain and coat layers ahead of model materials in the texture array.
        materials.addAll(0, surfaces.values().stream().map(Surface::material).toList());
        load.check();
        var sedge = reeds.empty() ? null : boardMaterial(GpuBiomeVegetation.SEDGE);
        if (sedge != null) { materials.add(sedge); }
        var walls = new LinkedHashMap<BoardScene.Surface, Surface>();
        if (editor != null) {
            for (var family : families) {
                var wall = surfaces.get(VulkanGround.material(family.ordinal(), true).name());
                if (wall == null) { wall = surfaces.get(VulkanGround.material(family.ordinal(), false).name()); }
                if (wall != null) { walls.put(family, wall); }
            }
        }
        var textures = new VulkanTextures(materials, load.progress.task, () -> load.cancelled,
              flags == null ? Map.of() : flags.paints, load.palette.board(), writableLayers,
              walls.values().stream().map(Surface::material).toList(), treeModels.values());
        // Model vertices contain offsets into the data following the relief vectors. Keep those offsets stable
        // across small palette changes with at most 31 spare vectors, independent of board size.
        int reliefWords = textures.surfaceData().length;
        if (!placements.isEmpty() && reliefWords % 128 != 0) {
            int aligned = Math.ceilDiv(reliefWords, 128) * 128;
            textures.storage(aligned - reliefWords).setSize(aligned);
        }
        if (sedge != null) { reeds.layer = textures.layer(sedge); }
        load.check();
        load.progress.task.begin("meshes", 1);
        var groundCover = backdropOnly && draws.isEmpty() && materials.isEmpty()
              ? new VulkanMaterials.Cover(1, ByteBuffer.allocateDirect(4), 0, 0, null, new float[0])
              : cover(textures, switches, soil, mantle, gravel, arid, cap, hardpan, cliffs, variants, beaches, water);
        float[] layers = new float[surfaces.size()];
        // The field transform and material scales are shared by the molten sheet and its surrounding banks.
        var terrain = new FloatArray(8 + 16 + terrainSlots * 4);
        terrain.setSize(8 + 16);
        Arrays.fill(terrain.items, 8, 24, -1);
        for (var family : BoardScene.Surface.FAMILIES) {
            terrain.items[8 + family.ordinal()] = family.waterFilm;
        }
        boolean terrainMetalMaps = false;
        float[] roadLights = new float[layers.length];
        for (var surface : surfaces.values()) {
            float layer = textures.coordinate(surface.material());
            terrainMetalMaps |= VulkanTextures.hasChannelMap(layer);
            layers[surface.index()] = layer;
            if (surface.material().light() != null && surface.material().id().startsWith("roads/")) {
                roadLights[surface.index()] = textures.modelSurface(surface.material());
            }
            if (surface.index() < terrainSlots) {
                float repeats = surface.scale() * metres;
                if (surface == soil) { repeats /= .45f; }
                if (surface.index() == scorch) {
                    // Scorched finishes come from severity. The two spare fields carry the detail layer and scale.
                    terrain.add(textures.coordinate(burnPattern.material()), burnPattern.scale() * metres, layer, repeats);
                } else {
                    terrain.add(layer, repeats, surface.material().roughness(), surface.material().metallic());
                }
            }
        }
        // Check the panel tag (negative red) before skipping profiles. terrainMaterial decodes a
        // profiled single layer back into a regular surface, including cast concrete walls.
        boolean projectedOnly = true;
        for (int i = 15; i < vertices.size; i += 16) {
            boolean profile = vertices.items[i] < 0;
            if (projectedOnly && i < groundEnd
                  && (vertices.items[i - 7] < 0 || (!profile && vertices.items[i - 3] >= 0))) {
                projectedOnly = false;
            }
            if (profile || vertices.items[i - 2] == SKY || vertices.items[i - 2] == PIT) { continue; }
            int index = (int) vertices.items[i];
            if (vertices.items[i - 1] < 0 && roadLights[index] != 0) { vertices.items[i - 3] = roadLights[index]; }
            vertices.items[i] = layers[index];
        }
        var modelRanges = new IntArray();
        // Keep one boundary per terrain chunk, including empty chunks. A new ruin can then
        // replace its local models without moving every later building or changing draw order.
        int firstModel = 0;
        for (int i = 0; i + 1 < modelEnds.size; i++) {
            int end = modelEnds.get(i);
            appendGroups(placements.subList(firstModel, end), textures, modelRanges);
            geometry.piece(vertices.size / 16, indices.size, draws.size(), previousGeometry);
            firstModel = end;
        }
        appendGroups(placements.subList(firstModel, placements.size()), textures, modelRanges);
        placements.clear();
        falls.first(instances.size / InstancePass.INSTANCE_FLOATS);
        appendGroups(falling, textures, modelRanges);
        falling.clear();
        // Keep large tree meshes at stable addresses when a structure is added or removed.
        if (geometry != null && draws.size() > afterRoad && (flags != null || !treeModels.isEmpty())) {
            geometry.section(vertices.size / 16, indices.size, draws.size(), previousGeometry);
        }
        if (flags != null) {
            appendFlags(textures);
            if (geometry != null) {
                // Wind rewrites these vertices in place. Keep cloth in its own section so the next edit
                // can still reuse the adjacent structures, trees and water.
                geometry.section(vertices.size / 16, indices.size, draws.size(), previousGeometry);
                flags.firstIndex += geometry.tailIndexShift();
                for (var flag : flags.flags) { flag.firstVertex += geometry.tailVertexShift(); }
            }
        }
        trees.prepare(instances, draws.size());
        boolean treeSurfaceTable = appendTrees(textures, false);
        int meshDraws = draws.size();
        appendTrees(textures, true);
        treeModels.clear();
        // Opaque and refractive ranges share one staging allocation, arena, visibility pass and command stream.
        int firstMagma = draws.size();
        firstIndex = indices.size;
        load.check();
        var volcanic = magma.magma(this, assets, hasCrust, load.palette.lava());
        if (volcanic != null) {
            System.arraycopy(volcanic.parameters(), 0, terrain.items, 0, 8);
            // The ground pass uses family IDs in place of the molten sheet's repeat and emission.
            terrain.items[4] = BoardSurfaceBlend.CRUST;
            terrain.items[5] = BoardSurfaceBlend.BANK;
            if (volcanic.field() != null) {
                // One area sample per hot tile, binned with the other static lights at board installation.
                for (int i = 0; i < scene.tiles().size(); i++) {
                    var tile = scene.tiles().get(i);
                    if (!tile.liquid().molten() || tile.frozen()) { continue; }
                    var source = GpuLavaLighting.lava(i, tile, assets);
                    if (source == null) { continue; }
                    lights.addMelt(source, volcanic.motion(), tile,
                          currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL));
                    var p = source.position();
                    volcanic.heat().add(p.x, p.y, p.z + BoardRelief.metres(1.5f), source.size() * .72f,
                          BoardRelief.metres(5.5f));
                }
                volcanic.motion().install(scene, scenery.geysers());
                // Narrow plumes join the upper and lower pools at each falling stream.
                for (var vent : scenery.geysers()) {
                    if (!vent.magma() || !vent.falling()) { continue; }
                    var foot = vent.origin();
                    var lip = vent.inlet();
                    float radius = Math.max(BoardRelief.metres(2.2f), 6 * vent.scale());
                    volcanic.heat().add((foot.x + lip.x) * .5f, (foot.y + lip.y) * .5f,
                          (foot.z + lip.z) * .5f, radius, (lip.z - foot.z) * .5f + radius);
                }
            }
        }
        endHex();
        waterRegions = new LinkedHashMap<>();
        int firstIce = draws.size();
        if (ice != null) {
            ice.emit(this);
            endHex();
        }
        var iceBoxes = waterRegions.values().toArray(BoundingBox[]::new);
        waterRegions.clear();
        int opaqueDraws = draws.size();
        var liquid = water.pack(this, planting.wetland(), scene);
        endHex();
        var waterBoxes = waterRegions.values().toArray(BoundingBox[]::new);
        waterRegions = null;
        int firstTranslucent = draws.size();
        if (classic != null) {
            classic.blend(this, textures);
            endHex();
        }
        appendPaint(textures);
        int paintDraws = draws.size() - firstTranslucent;
        int firstPane = draws.size();
        appendGroups(panes, textures, null);
        panes.clear();
        var visibility = lights.pack(scene, textures, terrain.items);
        water.habitat(scene, textures, groundCover);
        int jobsCount = draws.size() + trees.casterCount();
        int[] jobs = new int[jobsCount * InstancePass.JOB_WORDS];
        int[] parts = new int[(draws.size() + trees.casterDraws()) * InstancePass.PART_WORDS];
        int[] commands = new int[draws.size() * InstancePass.COMMAND_WORDS];
        for (int i = 0; i < draws.size(); i++) {
            var draw = draws.get(i);
            InstancePass.writeJob(jobs, i, draw.first(), draw.first(), draw.instances(), draw.mask());
            InstancePass.writePart(parts, i, i, 1, i, draw.first());
            InstancePass.writeCommand(commands, i, draw.count(), draw.instances(), draw.start(), draw.base(), draw.first());
        }
        // Append the per-chunk mask table after the draw spheres, using the existing descriptor.
        for (int i = 0; i < groups.size(); i++) { bounds.add(0, 0, 0, 0); }
        if (trees.casterCount() > 0) {
            for (int i = 0; i < GpuArtilleryBlast.MAX_SHOCKS; i++) { bounds.add(0, 0, 0, 0); }
        }
        int[] order = indices.shrink();
        load.check();
        var points = vertices.shrink();
        // EID reuses the indexed stream through the last physical pane. Leave the entire water and
        // decal tail out of its storage windows on boards without glass.
        int wireDraws = firstPane == draws.size() ? opaqueDraws : draws.size();
        // When terrain or rubble grows, move the intact roads and trees without rewriting every index.
        var wire = geometry == null ? VulkanWireframe.prepare(order, commands, vertices.size / 16, wireDraws)
              : geometry.prepare(order, commands, vertices.size / 16, wireDraws,
                    firstRoad < afterRoad ? firstRoad : -1, trees.firstDraw() < firstMagma ? trees.firstDraw() : -1);
        if (geometry != null) { geometry.seal(points, order); }
        // Keep just two soil pipelines, including on boards with magma. The full pipeline can
        // handle walls and banks without a volcanic contribution. Flat draws skip both paths.
        int[] plain = VulkanGround.clusterTops(wire, levelDraws, firstRoad, commands, jobs,
              bounds.items, instances.items);
        var frozen = ice == null ? null : ice.prepare(scene, assets, groundCover, firstIce, firstRoad, afterRoad,
              instances.items, commands, jobs, load.palette.ice());
        commands = trees.appendCasters(jobs, parts, commands, instances, transmitting);
        var batch = new Batch(points, order, instances.shrink(), jobs, parts, bounds.shrink(), commands, wire, geometry);
        if (editor != null) {
            var section = new VulkanSection.Index(scene, batch, trees, firstTranslucent, editor.identifiers);
            picking.objects().instances.index(scene, batch, editor.identifiers, trees, flags);
            walls.forEach((family, wall) -> section.layer(family, textures.bed(wall.material()), wall.scale()));
            picking.objects().section = section;
        }
        // Use the static coats' spare wind lanes once the editor has consumed its temporary ownership tags.
        for (int i = firstRoad; i < afterRoad; i++) {
            int record = draws.get(i).first() * InstancePass.INSTANCE_FLOATS;
            var tile = scene.tiles().get((int) batch.instances()[record + 13] - 1);
            if (tile.roadCuts() == 0) { continue; }
            batch.instances()[record + 8] = BoardGeometry.centerX(tile.coords());
            batch.instances()[record + 9] = BoardGeometry.centerY(tile.coords());
            batch.instances()[record + 10] = tile.roadCuts();
        }
        bridges.forEach((at, span) -> {
            var props = roofs.putIfAbsent(at, span.bounds());
            if (props != null) { props.ext(span.bounds()); }
        });
        return new Revision(picking, batch, textures, atlas, terrain.toArray(), terrainMetalMaps, projectedOnly,
              altitudeLayers, scorch, extent, firstRoad, afterRoad, plain, modelRanges.toArray(), treeSurfaceTable,
              meshDraws, firstMagma, opaqueDraws, draws.size() - firstTranslucent, paintDraws, volcanic, frozen, liquid,
              waterBoxes, iceBoxes, currents, water.spray(), flags, trees, transmitting, fading,
              groups.toArray(VulkanLod.Group[]::new),
              Collections.unmodifiableMap(roofs), elevators, cutaways, falls, atmosphere, groundCover, planting, reeds, sky,
              visibility, scenery.geysers(), scenery.spores());
    }
}
