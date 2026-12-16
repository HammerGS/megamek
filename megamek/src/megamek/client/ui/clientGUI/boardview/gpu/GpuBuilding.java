/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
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
    // Per piece in its authored frame: near for picking and roof outlines, far for wall sections; its box. Filled on the
    // render thread as asked for: a kit holds a thousand pieces, a board shows few of them.
    private final Map<String, List<Vector3>> triangles = new HashMap<>();
    private final Map<String, List<Vector3>> farTriangles = new HashMap<>();
    private final Map<String, BoundingBox> bounds = new HashMap<>();
    // Per roof piece in its authored frame: its own surface (Assembly#roof); filled on the render thread as asked for.
    private final Map<String, List<Vector3>> decks = new HashMap<>();
    // Per piece and slab height in its authored frame: its wall faces beside a floor slab there (faces).
    private final Map<String, Faces> faces = new HashMap<>();
    // Per piece in its authored frame: its floor cap (cap).
    private final Map<String, List<Vector3>> caps = new HashMap<>();
    // Per placement of the pieces that shape a storey: its floor (storey).
    private final Map<String, GpuBuildingInterior.Storey> storeys = new HashMap<>();
    // Per roof piece's placement on the plan: the outline it covers (roof).
    private final Map<String, Area> roofs = new HashMap<>();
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
          List<Integer> junctions, KitDoors.Layout doors, boolean brokenRoof) { }

    /**
     * No expanded Model is cached: each level of detail places the shared kit's nodes ({@link #instance}). A hex with
     * doors is the exception: its pieces are cut open, so it owns a model per level ({@code doored}, else null).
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
     * A custom kit file ({@link megamek.common.board.TilesetScenery#customBuildingFile}), read once for every user. Its
     * textures may be the board's shared materials, as the walls' are.
     */
    static ConnectedKit.Kit kit(File file) {
        return ConnectedKit.kit(file, new File(Configuration.dataDir(), "models").toPath());
    }

    /**
     * A building asset's kit: its GLB, or generated from its JSON spec in the asset's footprint and variant
     * ({@link GeneratedKit}, {@link megamek.common.board.TilesetScenery#kitVariant}).
     */
    static ConnectedKit.Kit kit(String asset) {
        return kit(asset, 1);
    }

    static ConnectedKit.Kit kit(String asset, float footprintScale) {
        File file = megamek.common.board.TilesetScenery.customBuildingFile(asset);
        if (!file.getName().endsWith(".json")) { return kit(file); }
        int at = asset.indexOf('@');
        String design = at < 0 ? asset : asset.substring(0, at);
        return GeneratedKit.kit(file, design.endsWith("-square"), at < 0 ? null : asset.substring(at + 1), footprintScale);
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
        return assemble(levels, reach, seed, policy, stepped, corners, KitDoors.Layout.NONE, false);
    }

    /** Only generated kits can adapt their doors and bays to this hex. */
    Assembly assemble(int levels, int[] reach, long seed, BuildingInteriors policy, boolean stepped, int[] corners,
          KitDoors.Layout doors, boolean brokenRoof) {
        var recipe = recipe(kit, junctions, levels, reach, seed, policy, stepped, corners, doors, brokenRoof);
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
        var storeys = volumes(recipe, assembly.near());
        // The recipe's modules are its levels and its roof.
        int floors = recipe.interiors() == BuildingInteriors.NO_FLOORS ? 1 : recipe.modules().size() - 1;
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
          BuildingInteriors policy, boolean stepped, int[] corners, KitDoors.Layout doors, boolean brokenRoof) {
        // Pieces stand by the ground's connections where the kit caps the links above.
        boolean capped = ConnectedKit.capped(kit, stepped);
        List<Integer> junctions = corners == null || !hasJunctions ? List.of()
              : Arrays.stream(ConnectedKit.junctions(levels, reach, corners, capped)).boxed().toList();
        return new Recipe(select(kit.roles(), levels, seed), Arrays.stream(reach).boxed().toList(), policy, stepped,
              junctions, kit.doors() == null ? KitDoors.Layout.NONE : doors, brokenRoof);
    }

    private List<ConnectedKit.Placement> placements(Recipe recipe, int lod) {
        return placements(kit, recipe, lod);
    }

    static List<ConnectedKit.Placement> placements(ConnectedKit.Kit kit, Recipe recipe, int lod) {
        var parts = ConnectedKit.placements(kit, lod, recipe.modules(), recipe.reach().stream().mapToInt(Integer::intValue).toArray(),
              0, recipe.stepped(), recipe.junctions().isEmpty() ? null : recipe.junctions().stream().mapToInt(Integer::intValue).toArray());
        // The broken slab replaces only the top roof. Keep any roofs over the lower, stepped wings.
        return recipe.brokenRoof() ? parts.stream().filter(p -> p.level() < recipe.modules().size() - 1).toList() : parts;
    }

    /**
     * The occupied volume: the roof projection within each storey's generated floor cap. Authored kits without caps
     * use their closed mid-storey wall outlines from the simplest LOD. A storey whose walls close nothing (open towards
     * connected neighbours) leaves the roof projection as it is.
     */
    private List<GpuBuildingInterior.Storey> volumes(Recipe recipe, List<ConnectedKit.Placement> pieces) {
        // These caps fit behind the facade, including open connection ends. Closed panel boxes describe wall strips,
        // not rooms, so only kits without floor caps need the wall-section fallback.
        boolean floorCaps = pieces.stream().anyMatch(piece -> !piece.role().startsWith("roof") && !cap(piece).isEmpty());
        var far = floorCaps ? null : placements(recipe, models.size() - 1);
        List<GpuBuildingInterior.Storey> result = new ArrayList<>();
        for (int level = 0; level < recipe.modules().size() - 1; level++) { result.add(storey(pieces, far, level)); }
        return List.copyOf(result);
    }

    /**
     * Storey {@code level}'s floor outline ({@link #volumes}), its edge kept clear of the walls beside its slab
     * ({@link #clear}). Worked out once per placement of the pieces that shape it (its storey's, the roofs above and
     * those beside its slab), for every storey and assembly of the kit alike; {@code far}: the wall-section fallback's
     * pieces, or null with caps.
     */
    private GpuBuildingInterior.Storey storey(List<ConnectedKit.Placement> pieces, List<ConnectedKit.Placement> far, int level) {
        float top = level * LEVEL_HEIGHT;
        StringBuilder key = new StringBuilder(far == null ? "caps|" : "walls|");
        for (var piece : pieces) {
            boolean roof = piece.role().startsWith("roof");
            // A roof shapes the floor by its plan alone.
            if (roof ? piece.level() > level : piece.level() == level || level > 0 && faces(piece, top) != null) {
                key.append(placement(piece, roof ? null : top)).append('|');
            }
        }
        return storeys.computeIfAbsent(key.toString(), ignored -> {
            Area storey = new Area();
            for (var piece : far == null ? pieces : far) {
                if (piece.role().startsWith("roof") || piece.level() != level) { continue; }
                if (far == null) {
                    storey.add(GpuBuildingInterior.area(placed(piece, cap(piece))));
                    continue;
                }
                var shape = farTriangles.computeIfAbsent(piece.node(),
                      node -> GpuTerrain.triangles(List.of(models.getLast().getNode(node)),
                            part -> !part.material.id.equals(GeneratedMesh.BUILDING_BODY)));
                storey.add(GpuBuildingInterior.walls(placed(piece, shape), (level + .5f) * LEVEL_HEIGHT));
            }
            Area roof = new Area();
            for (var piece : pieces) {
                if (piece.role().startsWith("roof") && piece.level() > level) {
                    roof.add(roofs.computeIfAbsent(placement(piece, null),
                          plan -> GpuBuildingInterior.area(placed(piece, triangles(piece.node())))));
                }
            }
            require(!roof.isEmpty(), kit.lods().getFirst().id + " requires a roof footprint above storey " + level);
            // Each floor follows its own shell. A lower terrace must not enlarge the floors above it.
            if (!storey.isEmpty()) { roof.intersect(storey); }
            // The ground floor's slab lies under the terrain.
            return GpuBuildingInterior.Storey.of(GpuBuildingInterior.triangles(level == 0 ? roof : clear(roof, top, pieces)));
        });
    }

    /** A piece's floor cap in its authored frame, cached. */
    private List<Vector3> cap(ConnectedKit.Placement piece) {
        return caps.computeIfAbsent(piece.node(), node -> GpuTerrain.triangles(List.of(models.getFirst().getNode(node)),
              part -> part.material.id.endsWith(GeneratedMesh.BUILDING_FLOOR)));
    }

    /** A piece's near triangles but its floors' in its authored frame, for picking and roof outlines, cached. */
    private List<Vector3> triangles(String node) {
        return triangles.computeIfAbsent(node, id -> GpuTerrain.triangles(List.of(models.getFirst().getNode(id)),
              part -> !part.material.id.endsWith(GeneratedMesh.BUILDING_FLOOR)));
    }

    /** A piece's near box in its authored frame, cached. */
    private BoundingBox bounds(String node) {
        return bounds.computeIfAbsent(node, id -> models.getFirst().getNode(id).calculateBoundingBox(new BoundingBox()));
    }

    /**
     * {@code floor}, topped at {@code top}, kept clear of the faces of the pieces beside its slab
     * ({@link GpuBuildingInterior#keepClear}): its edge never lies on a wall's outside, at an open end either.
     */
    private Area clear(Area floor, float top, List<ConnectedKit.Placement> pieces) {
        var bounds = floor.getBounds2D();
        List<float[]> placed = new ArrayList<>();
        for (var piece : pieces) {
            Faces faces = piece.role().startsWith("roof") ? null : faces(piece, top);
            if (faces == null || !transform(piece).createTransformedShape(faces.bounds()).getBounds2D().intersects(bounds)) { continue; }
            float[] m = piece.matrix().val;
            for (float[] face : faces.segments()) {
                placed.add(new float[] { m[Matrix4.M00] * face[0] + m[Matrix4.M01] * face[1] + m[Matrix4.M03],
                      m[Matrix4.M10] * face[0] + m[Matrix4.M11] * face[1] + m[Matrix4.M13],
                      m[Matrix4.M00] * face[2] + m[Matrix4.M01] * face[3] + m[Matrix4.M03],
                      m[Matrix4.M10] * face[2] + m[Matrix4.M11] * face[3] + m[Matrix4.M13] });
            }
        }
        return placed.isEmpty() ? floor : GpuBuildingInterior.keepClear(floor, placed);
    }

    /** A piece's wall faces in its authored frame, and their bounds widened by the clearance a floor keeps from them. */
    private record Faces(List<float[]> segments, java.awt.geom.Rectangle2D bounds) { }

    /** A piece's faces beside a slab topped at {@code top} ({@link GpuBuildingInterior#faces}), cached; null without any. */
    private Faces faces(ConnectedKit.Placement piece, float top) {
        float local = top - piece.matrix().val[Matrix4.M23];
        BoundingBox box = bounds(piece.node());
        if (box.min.z > local || box.max.z < local - GpuBuildingInterior.SLAB) { return null; }
        var faces = this.faces.computeIfAbsent(piece.node() + "@" + local, ignored -> {
            var segments = GpuBuildingInterior.faces(triangles(piece.node()), local);
            var path = new java.awt.geom.Path2D.Float();
            for (float[] face : segments) { path.moveTo(face[0], face[1]); path.lineTo(face[2], face[3]); }
            var bounds = path.getBounds2D();
            float reach = GpuBuildingInterior.CLEARANCE;
            bounds.setRect(bounds.getX() - reach, bounds.getY() - reach, bounds.getWidth() + 2 * reach, bounds.getHeight() + 2 * reach);
            return new Faces(segments, bounds);
        });
        return faces.segments().isEmpty() ? null : faces;
    }

    /**
     * A placement's identity for {@link #storeys}: its piece, how it stands on the plan and its height against the
     * slab topped at {@code top} (null: its plan alone), so every storey alike shares one entry.
     */
    private static String placement(ConnectedKit.Placement piece, Float top) {
        float[] m = piece.matrix().val;
        return piece.node() + ' ' + m[Matrix4.M00] + ' ' + m[Matrix4.M01] + ' ' + m[Matrix4.M03] + ' ' + m[Matrix4.M10]
              + ' ' + m[Matrix4.M11] + ' ' + m[Matrix4.M13] + (top == null ? "" : " " + (m[Matrix4.M23] - top));
    }

    /** The plan transform of a placement: its turn, squash and offset. */
    private static AffineTransform transform(ConnectedKit.Placement piece) {
        float[] m = piece.matrix().val;
        return new AffineTransform(m[Matrix4.M00], m[Matrix4.M10], m[Matrix4.M01], m[Matrix4.M11], m[Matrix4.M03], m[Matrix4.M13]);
    }

    private static List<Vector3> placed(ConnectedKit.Placement piece, List<Vector3> triangles) {
        return triangles.stream().map(point -> new Vector3(point).mul(piece.matrix())).toList();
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
            if (!Intersector.intersectRayBoundsFast(local, bounds(piece.node()))) { continue; }
            var shape = !deck ? triangles(piece.node()) : decks.computeIfAbsent(piece.node(),
                  node -> GpuTerrain.triangles(List.of(models.getFirst().getNode(node)),
                        part -> part.material.id.contains(GeneratedMesh.ROOF_DECK)));
            if (!shape.isEmpty() && Intersector.intersectRayTriangles(local, shape, point)) {
                point.mul(piece.matrix());
                float distance = point.dst2(ray.origin);
                if (distance < nearest) { nearest = distance; result.set(point); }
            }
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
        triangles.clear();
        decks.clear();
        farTriangles.clear();
        bounds.clear();
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalArgumentException(message); }
    }
}
