/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.Configuration;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BuildingInteriors;

/**
 * One shared GLB kit ({@link ConnectedKit}) and compact assembly recipes: the selected modules and the hex's connection
 * heights. Only the kit's meshes and generated interiors own GPU resources.
 */
final class GpuBuilding implements Disposable {
    /** Paint only authored wall/panel surfaces; glass, equipment and generated interiors keep their own finish. */
    static void tint(ModelInstance instance, BoardDecoration.Colours colours) {
        String value = colours.slot(0);
        var tint = value == null ? com.badlogic.gdx.graphics.Color.WHITE
              : GpuColor.linear(com.badlogic.gdx.graphics.Color.valueOf(value));
        for (var material : instance.materials) {
            if (!material.has(GpuBuildingPaint.TYPE) || AuthoredBoardClip.CAP.equals(material.id)) { continue; }
            material.set(new GpuBuildingPaint(tint));
        }
    }

    static final float LEVEL_HEIGHT = BoardGeometry.MODEL_LEVEL_HEIGHT;
    private final ConnectedKit.Kit kit;
    private final Function<ModelData, Model> upload;
    private final List<Model> models = new ArrayList<>();
    /** Each level's kit data, which its falling nodes are cut from ({@link KitFragments}). */
    private final List<RigidGlb.Data> data;
    /** Each level a fall asked about, as its nodes' cuts read it ({@link #fragmentLevel}). */
    private final Map<Model, KitFragments.Level> fragmentLevels = new java.util.IdentityHashMap<>();
    private final Map<Recipe, Assembly> assemblies = new HashMap<>();
    // Whether the kit holds junctions or notch twins where its walls meet the neighbours' at a corner, or crown twins
    // for its roofs' corners inside a building (ConnectedKit#junctions).
    private boolean junctions;
    private final BoardKitGeometry geometry;
    // Per roof piece in its authored frame: its own surface (Assembly#roof); filled on the render thread as asked for.
    private final Map<String, List<Vector3>> decks = new HashMap<>();
    private final Map<Interior, Model> interiors = new HashMap<>();
    // Per assembly whose interior was asked for (Assembly#interior): its model, one for all of the same storeys.
    private final Map<Assembly, Model> shown = new java.util.IdentityHashMap<>();
    // Per assembly: its near instance's box in its own frame (Assembly#bounds).
    private final Map<Assembly, BoundingBox> instanceBounds = new java.util.IdentityHashMap<>();

    private record Interior(List<List<Vector3>> footprints, int floors) { }
    /**
     * {@code junctions}: {@link ConnectedKit#junctions} where the kit holds them, else empty. {@code doors}: the hex's
     * large doors and wall bays blocked by terrain.
     */
    record Recipe(List<String> modules, List<Integer> reach, BuildingInteriors interiors, boolean stepped,
          List<Integer> junctions, KitDoors.Layout doors) {
        boolean brokenRoof() { return doors.damage() != null; }

        int floors() { return interiors == BuildingInteriors.NO_FLOORS ? 1 : modules.size() - 1; }
    }

    /**
     * No expanded Model is cached: each level of detail places the shared kit's nodes ({@link #instance}). A hex with
     * doors or a collapsed roof is the exception: its pieces are cut open, so it owns a model per level ({@code doored}, else null).
     */
    record Assembly(Recipe recipe, List<ConnectedKit.Placement> near, GpuBuilding kit, List<Model> doored) {
        /**
         * Its floors and struts, worked out and built when first asked for, then kept: a hex shows them only while a unit
         * stands in it or it stands open, and a city's would be hundreds of megabytes built for nothing. Null without
         * interiors ({@link megamek.common.board.BuildingInteriors#NO}).
         */
        Model interior() { return kit.interior(this); }

        int lodCount() { return kit.models.size(); }
        Model model(int lod) { return doored == null ? kit.models.get(lod) : doored.get(lod); }
        ModelInstance instance(int lod) {
            return doored != null ? new ModelInstance(doored.get(lod)) : kit.instance(lod == 0 ? near : kit.placements(recipe, lod), lod);
        }
        boolean hit(Ray ray, Vector3 result) { return kit.hit(near, ray, result, false); }

        /**
         * Where {@code ray}, in the assembly's frame, meets its roofs' own surface ({@link GeneratedMesh#ROOF_DECK}):
         * what a unit on the roof stands on, whatever parapets, fittings and lights stand there. False for a kit that
         * marks none.
         */
        boolean roof(Ray ray, Vector3 result) { return kit.hit(near, ray, result, true); }

        /** A copy of the near instance's box in its own frame, scanned from {@code instance} once per assembly. */
        BoundingBox bounds(ModelInstance instance) {
            return new BoundingBox(kit.instanceBounds.computeIfAbsent(this, ignored -> instance.calculateBoundingBox(new BoundingBox())));
        }
    }

    GpuBuilding(ConnectedKit.Kit kit, Function<ModelData, Model> upload) {
        this.kit = kit;
        geometry = new BoardKitGeometry(kit);
        this.upload = upload;
        data = lods(kit.lods());
        try {
            for (int lod = 0; lod < data.size(); lod++) {
                int previous = data.indexOf(data.get(lod));
                models.add(previous < lod ? models.get(previous) : upload.apply(data.get(lod)));
            }
            junctions = hasJunctions(kit);
        } catch (RuntimeException | Error error) {
            dispose();
            throw error;
        }
    }

    /**
     * A building asset's kit: its GLB, or generated from its JSON spec in the asset's footprint and variant
     * ({@link GeneratedKit}, {@link megamek.common.board.TilesetScenery#kitVariant}).
     */
    static ConnectedKit.Kit kit(String asset) {
        return kit(asset, 1);
    }

    static ConnectedKit.Kit kit(String asset, float footprintScale) {
        return kit(asset, megamek.common.board.TilesetScenery.customBuildingFile(asset), footprintScale, false);
    }

    /** Detached editor cards only draw the near mesh. Gameplay kits share all their levels for the session. */
    static ConnectedKit.Kit kit(String asset, File file, float footprintScale, boolean preview) {
        if (!file.getName().endsWith(".json")) {
            var root = new File(Configuration.dataDir(), "models").toPath();
            return preview ? ConnectedKit.load(RigidGlb.loadLods(new RigidGlb.Source(file, false), root, 1))
                  : ConnectedKit.kit(file, root);
        }
        int at = asset.indexOf('@');
        String design = at < 0 ? asset : asset.substring(0, at);
        return GeneratedKit.kit(file, design.endsWith("-square"), at < 0 ? null : asset.substring(at + 1),
              footprintScale, preview);
    }

    /**
     * A building asset's footprint on a hex whose kit links across {@code links} (GeneratedKit#footprint), in model
     * units; null where the asset has no generated kit.
     */
    static GeneratedKit.Footprint footprint(String asset, float footprintScale, int links) {
        if (!kitAsset(asset)) { return null; }
        File file = megamek.common.board.TilesetScenery.customBuildingFile(asset);
        if (!file.getName().endsWith(".json")) { return null; }
        int at = asset.indexOf('@');
        String design = at < 0 ? asset : asset.substring(0, at);
        return GeneratedKit.footprint(file, design.endsWith("-square"), at < 0 ? null : asset.substring(at + 1), footprintScale, links);
    }

    /** The walkway a building asset's kit lays round its ground storey (GeneratedKit#walkway), in model units; 0 for none. */
    static double walkway(String asset) {
        if (!kitAsset(asset)) { return 0; }
        File file = megamek.common.board.TilesetScenery.customBuildingFile(asset);
        if (!file.getName().endsWith(".json")) { return 0; }
        int at = asset.indexOf('@');
        return GeneratedKit.walkway(file, at < 0 ? null : asset.substring(at + 1));
    }

    /** Whether {@code asset} draws as a kit ({@link #kit(String, float)}) where it has a kit file: a building's, not a wall's. */
    static boolean kitAsset(String asset) {
        return asset.startsWith("buildings/") && !BoardWall.supports(asset);
    }

    /**
     * Reads the kits of {@code tile}'s buildings, on the worker preparing its chunk, so that the render thread drawing them
     * ({@link GpuAssets#building}) never waits for one: a generated kit's first build takes about a second. One that
     * cannot load is reported where it is drawn.
     */
    static void readKits(BoardScene.Tile tile) {
        for (var feature : tile.features()) {
            String read = feature.asset() + "@" + feature.footprintScale();
            if (!kitAsset(feature.asset()) || UNREAD.contains(read)
                  || !megamek.common.board.TilesetScenery.customBuildingFile(feature.asset()).isFile()) {
                continue;
            }
            try {
                kit(feature.asset(), feature.footprintScale());
            } catch (RuntimeException failure) {
                // Not again for every chunk: a failed kit is not kept (BoardKit). A worker interrupted by a closing board
                // failed for that alone.
                if (!Thread.currentThread().isInterrupted()) { UNREAD.add(read); }
            }
        }
    }

    /** The kits {@link #readKits} could not read, until assets reload: left to the render thread, which reports them. */
    private static final Set<String> UNREAD = ConcurrentHashMap.newKeySet();

    static void reload() { UNREAD.clear(); }

    /** Trim trailing fallbacks, retaining authored level numbers and any gaps filled by the generic reader. */
    static <T extends ModelData> List<T> lods(List<T> loaded) {
        require(MeshLod.level(loaded.getFirst().id) == 0, "Building requires -lod0");
        int last = loaded.size() - 1;
        while (last > 0 && loaded.get(last) == loaded.get(last - 1)) { last--; }
        return List.copyOf(loaded.subList(0, last + 1));
    }

    /** A stable per-placement seed, independent of camera, height, LOD, frame order and JVM hash randomization. */
    static long seed(BoardScene.Tile tile, BoardScene.Feature feature) {
        return seed(tile.coords(), feature.asset());
    }

    static long seed(megamek.common.board.Coords coords, String asset) {
        return coords.getX() * 73_856_093L ^ coords.getY() * 19_349_663L ^ asset.hashCode();
    }

    /** A stable per-placement seed, independent of camera, height, LOD, frame order and JVM hash randomization. */
    static List<String> select(Map<String, String> parts, int levels, long seed) {
        require(levels >= 1, "A building needs at least one level");
        return megamek.common.board.BuildingVolumes.select(parts.keySet(), levels, seed);
    }

    /**
     * {@code reach}: how many levels the hex connects towards each direction ({@link ConnectedKit#reach}). Industrial
     * terrain and fuel tanks borrow the same modules without allocating occupiable interiors.
     */
    Assembly assemble(int levels, int[] reach, long seed, boolean withInterior) {
        return assemble(levels, reach, seed, withInterior ? BuildingInteriors.YES : BuildingInteriors.NO);
    }

    Assembly assemble(int levels, int[] reach, long seed, BuildingInteriors policy) {
        return assemble(levels, reach, seed, policy, false);
    }

    Assembly assemble(int levels, int[] reach, long seed, BuildingInteriors policy, boolean stepped) {
        return assemble(levels, reach, seed, policy, stepped, null);
    }

    /** {@code corners}: {@link ConnectedKit#corners}, or null for none of its walls' junctions with the neighbours'. */
    Assembly assemble(int levels, int[] reach, long seed, BuildingInteriors policy, boolean stepped, int[] corners) {
        return assemble(levels, reach, seed, policy, stepped, corners, KitDoors.Layout.NONE, BoardScene.Ruin.NONE);
    }

    /** Only generated kits can adapt their doors and bays to this hex. */
    Assembly assemble(int levels, int[] reach, long seed, BuildingInteriors policy, boolean stepped, int[] corners,
          KitDoors.Layout doors, BoardScene.Ruin ruin) {
        var recipe = recipe(kit, junctions, levels, reach, seed, policy, stepped, corners, doors, ruin);
        return assemblies.computeIfAbsent(recipe, key -> {
            var near = placements(key, 0);
            return new Assembly(key, near, this, key.doors().isEmpty() ? null : doored(key, near));
        });
    }

    private Model interior(Assembly assembly) {
        Recipe recipe = assembly.recipe();
        if (recipe.interiors() == BuildingInteriors.NO) { return null; }
        Model known = shown.get(assembly);
        if (known != null) { return known; }
        var storeys = geometry.volumes(recipe, assembly.near());
        int floors = recipe.floors();
        var footprints = storeys.stream().map(GpuBuildingInterior.Storey::triangles).toList();
        Model interior = interiors.computeIfAbsent(new Interior(footprints, floors),
              ignored -> GpuBuildingInterior.buildStoreys(storeys, LEVEL_HEIGHT, floors));
        shown.put(assembly, interior);
        return interior;
    }

    /** A hex's own model per level of detail, its kit pieces cut open over its doors, with the doors ({@link KitDoors#model}). */
    private List<Model> doored(Recipe recipe, List<ConnectedKit.Placement> near) {
        List<Model> result = new ArrayList<>();
        try {
            for (int lod = 0; lod < data.size(); lod++) {
                // A level the kit repeats is one model here too.
                int previous = data.indexOf(data.get(lod));
                result.add(previous < lod ? result.get(previous) : upload.apply(KitDoors.model(kit, lod,
                      lod == 0 ? near : placements(recipe, lod), recipe.doors(), kit.lods().getFirst().id + "-doored-lod" + lod)));
            }
        } catch (RuntimeException | Error error) {
            result.stream().distinct().forEach(Model::dispose);
            throw error;
        }
        return List.copyOf(result);
    }

    static boolean hasJunctions(ConnectedKit.Kit kit) {
        var nodes = kit.lods().getFirst().nodes;
        for (int i = 0; i < nodes.size; i++) {
            String id = nodes.get(i).id;
            if (id.contains("-junction-") || id.contains("-notch-") || id.endsWith("-crown")) { return true; }
        }
        return false;
    }

    /** Choose the modules and connected corners before either renderer places the kit. */
    static Recipe recipe(ConnectedKit.Kit kit, boolean hasJunctions, int levels, int[] reach, long seed,
          BuildingInteriors policy, boolean stepped, int[] corners, KitDoors.Layout doors, BoardScene.Ruin ruin) {
        // Pieces stand by the ground's connections where the kit caps the links above.
        boolean capped = ConnectedKit.capped(kit, stepped);
        List<Integer> junctions = corners == null || !hasJunctions ? List.of()
              : Arrays.stream(ConnectedKit.junctions(levels, reach, corners, capped)).boxed().toList();
        if (kit.doors() == null) {
            doors = KitDoors.Layout.NONE;
        } else if (ruin != BoardScene.Ruin.NONE) {
            doors = new KitDoors.Layout(doors.doors(), doors.blocks(), BuildingDamage.of(levels, reach, capped, seed, ruin));
        }
        return new Recipe(select(kit.roles(), levels, seed), Arrays.stream(reach).boxed().toList(), policy, stepped,
              junctions, doors);
    }

    private List<ConnectedKit.Placement> placements(Recipe recipe, int lod) {
        return placements(kit, recipe, lod);
    }

    static List<ConnectedKit.Placement> placements(ConnectedKit.Kit kit, Recipe recipe, int lod) {
        var parts = modules(kit, recipe, lod);
        // The broken slab replaces only the top roof. Keep any roofs over the lower, stepped wings.
        return recipe.brokenRoof() ? parts.stream().filter(p -> p.level() < recipe.modules().size() - 1).toList() : parts;
    }

    static List<ConnectedKit.Placement> modules(ConnectedKit.Kit kit, Recipe recipe, int lod) {
        return ConnectedKit.placements(kit, lod, recipe.modules(), recipe.reach().stream().mapToInt(Integer::intValue).toArray(),
              0, recipe.stepped(), recipe.junctions().isEmpty() ? null : recipe.junctions().stream().mapToInt(Integer::intValue).toArray());
    }

    /** Create only the scene instance, at load/edit or a LOD transition; mesh buffers stay in the shared kit. */
    private ModelInstance instance(List<ConnectedKit.Placement> pieces, int lod) {
        Model source = models.get(lod);
        ModelInstance instance = new ModelInstance(source, new String[0]);
        // Placement materials carry its own tint (#tint); their textures remain shared.
        for (var material : source.materials) { instance.materials.add(material.copy()); }
        for (var piece : pieces) {
            Node node = source.getNode(piece.node()).copy();
            node.id = piece.prefix();
            // The placement turns and lifts the authored node frame.
            Matrix4 frame = new Matrix4(piece.matrix()).mul(new Matrix4(node.translation, node.rotation, node.scale));
            frame.getTranslation(node.translation);
            frame.getRotation(node.rotation, true);
            frame.getScale(node.scale);
            // Floor caps describe the room outline. Its visible slabs and picking belong to the interior.
            for (int i = node.parts.size - 1; i >= 0; i--) {
                if (node.parts.get(i).material.id.endsWith(GeneratedMesh.BUILDING_FLOOR)) { node.parts.removeIndex(i); }
            }
            for (var part : node.parts) { part.material = instance.getMaterial(part.material.id); }
            instance.nodes.add(node);
        }
        instance.calculateTransforms();
        return instance;
    }

    /** Keep only assemblies used by installed/cached chunks, at the scene commit boundary on the GL thread. */
    void retain(Set<Assembly> live) {
        assemblies.values().removeIf(assembly -> {
            if (live.contains(assembly)) { return false; }
            if (assembly.doored() != null) { assembly.doored().stream().distinct().forEach(Model::dispose); }
            return true;
        });
        instanceBounds.keySet().removeIf(assembly -> !live.contains(assembly));
        shown.keySet().removeIf(assembly -> !live.contains(assembly));
        Set<Model> needed = new java.util.HashSet<>(shown.values());
        interiors.values().removeIf(model -> {
            if (needed.contains(model)) { return false; }
            model.dispose();
            return true;
        });
    }

    /**
     * Picking borrows one triangle set per piece, never expands every floor of every random combination. {@code deck}:
     * only the roofs' own surface.
     */
    private boolean hit(List<ConnectedKit.Placement> pieces, Ray ray, Vector3 result, boolean deck) {
        float nearest = Float.POSITIVE_INFINITY;
        Vector3 point = new Vector3();
        Ray local = new Ray();
        Matrix4 inverse = new Matrix4();
        for (var piece : pieces) {
            inverse.set(piece.matrix()).inv();
            local.origin.set(ray.origin).mul(inverse);
            local.direction.set(ray.direction).rot(inverse);
            if (deck && !piece.role().startsWith("roof")) { continue; }
            if (!Intersector.intersectRayBoundsFast(local, geometry.bounds(piece.node()))) { continue; }
            var shape = !deck ? geometry.triangles(piece.node()) : decks.computeIfAbsent(piece.node(),
                  node -> GpuTerrain.triangles(List.of(models.getFirst().getNode(node)),
                        part -> part.material.id.contains(GeneratedMesh.ROOF_DECK)));
            float t = BoardGeometry.meshDistance(local, shape);
            if (!Float.isFinite(t)) { continue; }
            local.getEndPoint(point, t).mul(piece.matrix());
            float distance = point.dst2(ray.origin);
            if (distance < nearest) { nearest = distance; result.set(point); }
        }
        return Float.isFinite(nearest);
    }

    /**
     * The level as the cuts of its falling nodes read it (KitFragments.Cuts), made when a fall first asks; null for a
     * model that is not the kit's own, a hex's with doors, whose pieces fall whole. Render thread.
     */
    KitFragments.Level fragmentLevel(Model level) {
        int lod = models.indexOf(level);
        if (lod < 0) { return null; }
        return fragmentLevels.computeIfAbsent(level, key -> {
            // As a falling piece leaves them out (GpuTerrain#addPieces, #instance): glass and the floor caps.
            Set<String> skipped = new java.util.HashSet<>();
            for (var material : level.materials) {
                if (GpuTerrain.blended(material) || material.id.endsWith(GeneratedMesh.BUILDING_FLOOR)) { skipped.add(material.id); }
            }
            return new KitFragments.Level(data.get(lod), skipped);
        });
    }

    int assemblyCount() { return assemblies.size(); }
    int interiorCount() { return interiors.size(); }

    @Override
    public void dispose() {
        fragmentLevels.clear();
        interiors.values().forEach(Model::dispose);
        interiors.clear();
        shown.clear();
        models.stream().distinct().forEach(Model::dispose);
        models.clear();
        assemblies.values().stream().filter(assembly -> assembly.doored() != null)
              .forEach(assembly -> assembly.doored().stream().distinct().forEach(Model::dispose));
        assemblies.clear();
        decks.clear();
        geometry.clear();
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalArgumentException(message); }
    }
}
