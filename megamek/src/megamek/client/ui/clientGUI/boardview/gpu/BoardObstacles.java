/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.concurrent.ConcurrentHashMap;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.Configuration;
import megamek.common.board.ConcreteFit;
import megamek.common.board.Coords;
import megamek.common.board.TilesetScenery;

/** Authored structure footprints used by cosmetic placement; no GPU resources or game occupancy state. */
final class BoardObstacles {
    private static final ThreadLocal<Cache> ACTIVE = new ThreadLocal<>();

    /** A terrain preparation's shared immutable footprints. Neighbour queries reuse them; no board-wide cache survives. */
    static final class Cache {
        private record Key(Coords at, boolean plants, boolean structures) { }
        private record Module(RigidGlb.Data data, String id) { }
        private final Map<Module, Part> modules = new ConcurrentHashMap<>();
        private final List<BoardScene.Tile> tiles;
        private final Map<Key, List<Footprint>> footprints = new ConcurrentHashMap<>();

        Cache(BoardScene scene) { tiles = scene.tiles(); }

        private Part module(ConnectedKit.Kit kit, ConnectedKit.Placement piece, boolean roof) {
            // Only roofs use a plane selected after placement. With zero board turns the prefix identifies
            // the exact node, role, orientation and level. Other pieces share a node across all storeys.
            var module = new Module(kit.lods().getFirst(), roof ? piece.prefix() : piece.node());
            return modules.computeIfAbsent(module, key -> Part.of(-1, roof ? clearance(kit, piece)
                  : ConnectedKit.clearanceCorners(key.data(), kit.node(0, piece.node()), material -> true)));
        }

        <T> T call(java.util.function.Supplier<T> work) {
            Cache previous = ACTIVE.get();
            ACTIVE.set(this);
            try { return work.get(); }
            finally { if (previous == null) { ACTIVE.remove(); } else { ACTIVE.set(previous); } }
        }

        void run(Runnable work) { call(() -> { work.run(); return null; }); }
    }

    private static final Map<File, BoardKit<Geometry>> MODELS = new ConcurrentHashMap<>();
    /** How thick an earthwork's spoil lies, in metres, where grass and plants still grow through it. */
    private static final float EARTHWORK_THIN = .2f;
    private final List<Footprint> footprints = new ArrayList<>();
    private final boolean plants;
    private final List<BoardSurface.Face> ground;
    private final float plantHeight, plantRadius;
    private final List<BoardGroundFootprint> groundFootprints = new ArrayList<>();

    /** Model and kit files that could not be read: their features keep no clearance, and are not read again. */
    private static final java.util.Set<File> UNREADABLE = ConcurrentHashMap.newKeySet();
    /** Whether each model or kit file exists, asked once: every hex's pass reads its neighbours' structures again. */
    private static final Map<File, Boolean> FILES = new ConcurrentHashMap<>();

    /** The ordered triangle corners of a file node or a building module, indexed once in model space. */
    private record Part(int number, List<Vector3> vertices, int[] indices) {
        static Part of(int number, List<Vector3> corners) {
            var ids = new HashMap<Vector3, Integer>();
            var vertices = new ArrayList<Vector3>();
            int[] indices = new int[corners.size()];
            int at = 0;
            for (var point : corners) {
                Integer id = ids.get(point);
                if (id == null) {
                    id = vertices.size();
                    ids.put(point, id);
                    vertices.add(point);
                }
                indices[at++] = id;
            }
            return new Part(number, List.copyOf(vertices), indices);
        }

        void append(ArrayList<Vector3> points, Matrix4 frame) {
            points.ensureCapacity(points.size() + vertices.size());
            for (var vertex : vertices) {
                var point = new Vector3(vertex);
                points.add(frame == null ? point : point.mul(frame));
            }
        }

        /** Keep the file's triangle order, sharing each vertex only within its own placed footprint. */
        static List<Vector3> triangles(List<Part> parts, List<Vector3> vertices) {
            if (parts.isEmpty()) { return Collections.unmodifiableList(vertices); }
            if (parts.size() == 1) { return new Triangles(vertices, parts.getFirst().indices()); }
            int count = 0;
            for (var part : parts) { count += part.indices().length; }
            var triangles = new ArrayList<Vector3>(count);
            int start = 0;
            for (var part : parts) {
                for (int index : part.indices()) { triangles.add(vertices.get(start + index)); }
                start += part.vertices().size();
            }
            return Collections.unmodifiableList(triangles);
        }
    }

    /** A single node (most trees, rocks and debris) can share its triangle indices across all placements. */
    private static final class Triangles extends AbstractList<Vector3> implements RandomAccess {
        private final List<Vector3> vertices;
        private final int[] indices;

        Triangles(List<Vector3> vertices, int[] indices) {
            this.vertices = vertices;
            this.indices = indices;
        }

        @Override
        public Vector3 get(int index) { return vertices.get(indices[index]); }

        @Override
        public int size() { return indices.length; }
    }

    private record Geometry(List<Part> parts, BoundingBox bounds) { }

    /** Reload assets publishes fresh models on the next terrain build; workers retain their immutable snapshot. */
    static void reload() {
        MODELS.clear(); UNREADABLE.clear(); FILES.clear(); BoardWall.reload(); BoardMultiHexBuilding.reload(); BoardIndustrial.reload();
    }

    private static boolean isFile(File file) { return FILES.computeIfAbsent(file, File::isFile); }

    /** Remembers a file that cannot be read, unless the read failed because a closing board interrupted its worker. */
    private static void unreadable(File file, RuntimeException failure) {
        if (Thread.currentThread().isInterrupted()) { throw failure; }
        UNREADABLE.add(file);
    }

    /**
     * Projected triangles retain empty courtyards and gaps between tanks. An earthwork's ({@code thin} above zero: scenery
     * that digs its hex, BoardGroundCut) keep their world heights, and its {@code ground} is its hex's.
     */
    record Footprint(List<Vector3> triangles, float low, float high, BoundingBox bounds, boolean localHeight, float thin,
          float ground, BoardKit<TriangleGrid> index) {
        Footprint(List<Vector3> triangles, float low, float high, BoundingBox bounds, boolean localHeight, float thin,
              float ground) {
            // Sky visibility walks the triangles directly. Build bins only when a plant reaches this footprint.
            this(triangles, low, high, bounds, localHeight, thin, ground,
                  new BoardKit<>(() -> new TriangleGrid(triangles, bounds)));
        }

        Footprint(List<Vector3> triangles, float low, float high, BoundingBox bounds, boolean localHeight) {
            this(triangles, low, high, bounds, localHeight, 0, 0);
        }

        Footprint(List<Vector3> triangles, float low, float high, BoundingBox bounds) {
            this(triangles, low, high, bounds, false);
        }

        boolean obstructs(Vector3 base, float radius, float height) {
            if (thin > 0) { return earthwork(base); }
            if (base.z + height < low || base.z > high || base.x + radius < bounds.min.x
                  || base.x - radius > bounds.max.x || base.y + radius < bounds.min.y
                  || base.y - radius > bounds.max.y) { return false; }
            var grid = index.get();
            for (int x = grid.column(base.x - radius); x <= grid.column(base.x + radius); x++) {
                for (int y = grid.row(base.y - radius); y <= grid.row(base.y + radius); y++) {
                    for (int i : grid.cells[x * grid.size + y]) {
                        if (!grid.nearBounds(i, base, radius)) { continue; }
                        Vector3 a = triangles.get(i), b = triangles.get(i + 1), c = triangles.get(i + 2);
                        if (localHeight && base.z > Math.max(a.z, Math.max(b.z, c.z))) { continue; }
                        if (near(a, b, c, base.x, base.y, radius)) { return true; }
                    }
                }
            }
            return false;
        }

        /** Whether the board point (x, y) lies on the triangle abc seen from above, or within {@code radius} of it. */
        static boolean near(Vector3 a, Vector3 b, Vector3 c, float x, float y, float radius) {
            float area = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
            return Math.abs(area) > .00001f && Intersector.isPointInTriangle(x, y, a.x, a.y, b.x, b.y, c.x, c.y)
                  || BoardRelief.distance(x, y, a.x, a.y, b.x, b.y) <= radius
                  || BoardRelief.distance(x, y, b.x, b.y, c.x, c.y) <= radius
                  || BoardRelief.distance(x, y, c.x, c.y, a.x, a.y) <= radius;
        }

        /**
         * An earthwork is ground that what grows round it grows to, and through where its spoil lies no thicker than
         * {@code thin}, so the heap's foot meets the grass without a cleared band. What it digs below the ground and its
         * thicker heap stay clear.
         */
        private boolean earthwork(Vector3 base) {
            if (base.x < bounds.min.x || base.x > bounds.max.x || base.y < bounds.min.y || base.y > bounds.max.y) {
                return false;
            }
            boolean dug = base.z < ground - thin;
            var grid = index.get();
            for (int i : grid.cells[grid.column(base.x) * grid.size + grid.row(base.y)]) {
                if (!grid.nearBounds(i, base, 0)) { continue; }
                Vector3 a = triangles.get(i), b = triangles.get(i + 1), c = triangles.get(i + 2);
                float d = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y);
                if (Math.abs(d) < .00001f) { continue; }
                float u = ((b.y - c.y) * (base.x - c.x) + (c.x - b.x) * (base.y - c.y)) / d;
                float v = ((c.y - a.y) * (base.x - c.x) + (a.x - c.x) * (base.y - c.y)) / d;
                if (u < 0 || v < 0 || u + v > 1) { continue; }
                if (dug || u * a.z + v * b.z + (1 - u - v) * c.z > base.z + thin) { return true; }
            }
            return false;
        }
    }

    /** Broad phase built once per placed footprint; a root visits only the triangles near its XY position. */
    private static final class TriangleGrid {
        final int size;
        final float x, y, width, height;
        final float[] bounds;
        final int[][] cells;

        TriangleGrid(List<Vector3> triangles, BoundingBox box) {
            size = triangles.size() < 384 ? 1 : 8;
            x = box.min.x; y = box.min.y;
            width = Math.max(.0001f, box.getWidth()); height = Math.max(.0001f, box.getHeight());
            bounds = new float[triangles.size() / 3 * 4];
            var bins = new com.badlogic.gdx.utils.IntArray[size * size];
            for (int i = 0; i < bins.length; i++) { bins[i] = new com.badlogic.gdx.utils.IntArray(); }
            for (int i = 0; i < triangles.size(); i += 3) {
                var a = triangles.get(i); var b = triangles.get(i + 1); var c = triangles.get(i + 2);
                int at = i / 3 * 4;
                bounds[at] = Math.min(a.x, Math.min(b.x, c.x));
                bounds[at + 1] = Math.max(a.x, Math.max(b.x, c.x));
                bounds[at + 2] = Math.min(a.y, Math.min(b.y, c.y));
                bounds[at + 3] = Math.max(a.y, Math.max(b.y, c.y));
                for (int col = column(bounds[at] - .0001f); col <= column(bounds[at + 1] + .0001f); col++) {
                    for (int row = row(bounds[at + 2] - .0001f); row <= row(bounds[at + 3] + .0001f); row++) {
                        bins[col * size + row].add(i);
                    }
                }
            }
            cells = new int[bins.length][];
            for (int i = 0; i < bins.length; i++) { cells[i] = bins[i].toArray(); }
        }

        private boolean nearBounds(int triangle, Vector3 base, float radius) {
            int at = triangle / 3 * 4;
            // Conservative margin: only reject distant triangles, leaving boundary rounding to the exact test.
            float reach = radius + .0001f;
            return base.x + reach >= bounds[at] && base.x - reach <= bounds[at + 1]
                  && base.y + reach >= bounds[at + 2] && base.y - reach <= bounds[at + 3];
        }

        int column(float value) { return Math.max(0, Math.min(size - 1, (int) ((value - x) / width * size))); }
        int row(float value) { return Math.max(0, Math.min(size - 1, (int) ((value - y) / height * size))); }
    }

    BoardObstacles(BoardScene scene, BoardScene.Tile tile) { this(scene, tile, false); }

    /** {@code plants}: what obstructs ground cover (grass, crops, reeds, turf), which grows through a civilian wall's net. */
    BoardObstacles(BoardScene scene, BoardScene.Tile tile, boolean plants) {
        this(scene, tile, plants, null, 0, 0);
    }

    /** Grass supplies its actual support surfaces and maximum blade dimensions once per planting pass. */
    BoardObstacles(BoardScene scene, BoardScene.Tile tile, List<BoardSurface.Face> ground, float height, float radius) {
        this(scene, tile, true, ground, height, radius);
    }

    private BoardObstacles(BoardScene scene, BoardScene.Tile tile, boolean plants,
          List<BoardSurface.Face> ground, float height, float radius) {
        this.plants = plants;
        this.ground = ground; plantHeight = height; plantRadius = radius;
        add(scene, tile, false);
        // Rim rocks can overhang their hex; a neighbour's structure can do the same.
        for (int direction = 0; direction < 6; direction++) {
            var neighbor = scene.tile(tile.coords().translated(direction));
            if (neighbor != null) { add(scene, neighbor, false); }
        }
    }

    private BoardObstacles() { this(true); }

    private BoardObstacles(boolean plants) { this.plants = plants; ground = null; plantHeight = plantRadius = 0; }

    /**
     * The solid bodies of the structures standing on {@code tile} as placed on the board (buildings, fuel tanks,
     * industry, a military wall's body; a civilian wall's open fencing is none): what of them hides the sky
     * (GpuSkyVisibility).
     */
    static List<Footprint> structures(BoardScene scene, BoardScene.Tile tile) {
        var result = new BoardObstacles();
        result.add(scene, tile, true);
        return result.footprints;
    }

    boolean isEmpty() { return footprints.isEmpty() && groundFootprints.isEmpty(); }

    boolean obstructs(Vector3 base, float radius, float height) {
        return groundFootprints.stream().anyMatch(area -> area.contains(base.x, base.y))
              || footprints.stream().anyMatch(footprint -> footprint.obstructs(base, radius, height));
    }

    private void add(BoardScene scene, BoardScene.Tile tile, boolean structures) {
        Cache cache = ACTIVE.get();
        // Authored volumes can prune triangles against this particular grass support; that result is not shared.
        if (cache != null && cache.tiles == scene.tiles()
              && (ground == null || tile.features().stream().noneMatch(GpuAuthoredBuilding::supports))) {
            footprints.addAll(cache.footprints.computeIfAbsent(new Cache.Key(tile.coords(), plants, structures), key -> {
                var built = new BoardObstacles(plants);
                built.addUncached(scene, tile, structures, cache);
                return List.copyOf(built.footprints);
            }));
        } else { addUncached(scene, tile, structures, null); }
    }

    private void addUncached(BoardScene scene, BoardScene.Tile tile, boolean structures, Cache cache) {
        for (var captured : tile.features()) {
            if (structures && captured.kind() != BoardScene.FeatureKind.BUILDING
                  && captured.kind() != BoardScene.FeatureKind.INDUSTRIAL
                  && captured.kind() != BoardScene.FeatureKind.FUEL_TANK) { continue; }
            var feature = BoardGroundCut.fitted(scene, tile, captured);
            var object = feature.decoration();
            if (GpuAuthoredBuilding.supports(feature)) {
                authored(scene, tile, feature);
                continue;
            }
            if (feature.asset().equals("bridge") && object == null) {
                // A pier stands from below the floor up to the deck: its whole column is solid wherever cover could grow.
                for (int d = 0; d < 6; d++) {
                    if (BoardBridgeFooting.pier(scene, tile, d)) {
                        pier(tile, d, BoardBridge.guideway(tile) || BoardBridge.guideway(scene.neighbor(tile, d)));
                    }
                }
                deck(scene, tile, feature);
                continue;
            }
            // Paint has no model footprint. Structures already provide clearance for objects on their roofs/decks.
            if (object != null && (object.kind().equals("decal") || object.placement().receiver() != null
                  && !object.placement().receiver().terrain().equals("ground"))) { continue; }
            if (megamek.common.board.RailRoute.kind(object) == megamek.common.board.RailRoute.Kind.RAIL) {
                // Nothing grows or lies on a ground rail's track: its ballast band, the full height of the column.
                rail(scene, tile, feature);
                continue;
            }
            // Bridges already have height-aware passage/approach clearance.
            if (feature.kind() != BoardScene.FeatureKind.BUILDING && feature.kind() != BoardScene.FeatureKind.INDUSTRIAL
                  && feature.kind() != BoardScene.FeatureKind.FUEL_TANK && feature.kind() != BoardScene.FeatureKind.PROP
                  && feature.kind() != BoardScene.FeatureKind.SCENERY
                  || feature.asset().equals("bridge")) { continue; }
            boolean wall = BoardWall.supports(feature.asset());
            var layout = wall ? BoardWall.layout(scene, tile, feature) : null;
            // A civilian wall stands on posts with open fencing and no base: ground cover grows everywhere beneath it.
            if (plants && wall && layout.family() == BoardWall.Family.CIVILIAN) { continue; }
            // A multi-hex building's share of this hex (BoardMultiHexBuilding) stands on its zero like a wall, each point at its height.
            boolean multiHex = BoardMultiHexBuilding.supports(feature.asset());
            boolean assembled = BoardIndustrial.supports(feature) || wall || multiHex;
            File customFile = feature.asset().startsWith("buildings/") ? TilesetScenery.customBuildingFile(feature.asset()) : null;
            boolean custom = object == null && !assembled && customFile != null && isFile(customFile)
                  && !UNREADABLE.contains(customFile);
            File root = new File(Configuration.dataDir(), "models/board");
            ConnectedKit.Kit kit = null;
            if (custom) {
                try {
                    kit = GpuBuilding.kit(feature.asset(), feature.footprintScale());
                } catch (RuntimeException failure) {
                    // The asset's own model then draws (GpuAssets#building), and keeps its clearance.
                    unreadable(customFile, failure);
                    custom = false;
                }
            }
            // A tree's winter form has the shape of its bare file's geometry.
            File file = custom ? customFile : RigidGlb.source(root, feature.asset()).file();
            // A missing or unreadable model draws the renderer's marked box (GpuAssets#missing), which keeps no clearance;
            // a placed one stays editable.
            if (!assembled && (!isFile(file) || UNREADABLE.contains(file))) { continue; }
            Geometry geometry;
            try {
                geometry = assembled || custom ? null : geometry(root, file);
            } catch (RuntimeException failure) {
                unreadable(file, failure);
                continue;
            }
            // An earthwork keeps its triangles' heights (Footprint#earthwork).
            boolean earthwork = object == null && BoardGroundCut.digs(feature.asset());
            var points = new ArrayList<Vector3>();
            var parts = new ArrayList<Part>();
            if (wall) {
                // Ground cover grows up to a military wall's body; other dressing also keeps clear of its buttresses. A
                // family whose kit cannot be read draws the marked box, which keeps no clearance.
                File kits = new File(Configuration.dataDir(), "models/buildings/walls/" + layout.family().folder);
                if (UNREADABLE.contains(kits)) { continue; }
                try {
                    var body = BoardWall.triangles(layout);
                    points.addAll(plants ? BoardWall.footprint(layout) : body);
                } catch (RuntimeException unreadableKit) {
                    unreadable(kits, unreadableKit);
                    continue;
                }
            } else if (multiHex) {
                points.addAll(BoardMultiHexBuilding.triangles(BoardMultiHexBuilding.layout(scene, tile, feature)));
            } else if (assembled) {
                // A plant's machines are its footprint (its placement: no routing); where a biome's plants grow on its
                // hex (crops, reeds) its routed pipe runs too, so that none grows through them.
                points.addAll(BoardBiome.plantKind(scene, tile) == BoardScene.Biome.NONE
                      ? BoardIndustrial.machineTriangles(BoardIndustrial.placement(scene, tile, feature))
                      : BoardIndustrial.triangles(BoardIndustrial.layout(scene, tile)));
            } else if (custom) {
                // The drawn kit's pieces for this hex's connections (GpuBuilding), with the selected roof's underside
                // that defines the rendered building's occupied interior; a roof without one (a tank's cap) whole. A
                // storey's piece repeating a lower one's plan (each comes lowest first) adds nothing a footprint without
                // local heights tests.
                int levels = Math.max(1, Math.round(feature.height()));
                var plans = new java.util.HashSet<Plan>();
                for (var piece : ConnectedKit.placements(kit, 0, levels, ConnectedKit.reach(scene, tile, levels), 0,
                      GpuBuilding.seed(tile, feature), megamek.common.board.HexAppearance.steppedBuilding(tile.appearance()))) {
                    boolean roof = piece.role().startsWith("roof");
                    if (!earthwork && !roof && !plans.add(Plan.of(piece))) { continue; }
                    if (cache == null) {
                        points.addAll(clearance(kit, piece));
                    } else {
                        var part = cache.module(kit, piece, roof);
                        parts.add(part);
                        var frame = roof ? null : ConnectedKit.nodeFrame(kit.node(0, piece.node()), piece.matrix());
                        part.append(points, frame);
                    }
                }
            } else {
                // A model's hidden numbered parts, as an empty slot's fighting hole, are no footprint.
                for (var part : geometry.parts()) {
                    if (!BoardGroundCut.shown(part.number(), feature.parts())) { continue; }
                    parts.add(part);
                    part.append(points, null);
                }
            }
            if (points.isEmpty() && BoardIndustrial.supports(feature)) { continue; }   // a plant that draws nothing
            float turn = (float) Math.toRadians(feature.rotation()), c = (float) Math.cos(turn), s = (float) Math.sin(turn);
            float scale = feature.modelScale() * BoardGeometry.hexScale();
            float x = BoardGeometry.centerX(tile.coords()) + feature.x() * BoardGeometry.hexScale();
            float y = BoardGeometry.centerY(tile.coords()) + feature.y() * BoardGeometry.hexScale();
            BoundingBox bounds = new BoundingBox().inf();
            var authored = object == null ? null : BoardFeatures.decorationTransform(tile.coords(), feature, 0);
            float stretchX = (float) feature.stretch().x(), stretchY = (float) feature.stretch().y();
            for (Vector3 p : points) {
                if (authored != null) { p.mul(authored); }
                else {
                    // A layout row's stretch acts on the model's own axes before its turn, as in the drawn instance.
                    float px = p.x * stretchX, py = p.y * stretchY;
                    p.set(x + scale * (c * px - s * py), y + scale * (s * px + c * py), p.z);
                }
                // Defer the box's centre and dimensions until all transformed vertices are known.
                if (p.x < bounds.min.x) { bounds.min.x = p.x; }
                if (p.y < bounds.min.y) { bounds.min.y = p.y; }
                if (p.z < bounds.min.z) { bounds.min.z = p.z; }
                if (p.x >= bounds.max.x) { bounds.max.x = p.x; }
                if (p.y >= bounds.max.y) { bounds.max.y = p.y; }
                if (p.z >= bounds.max.z) { bounds.max.z = p.z; }
            }
            bounds.update();
            float ground = BoardGeometry.groundZ(tile), upperGround = ground;
            // Captured dry buildings stand on the exact flat anchor. An offset or wet prop's finished support is
            // not available while dressing is being emitted: bound it conservatively from nearby terrain instead
            // of building another surface and feeding decorative rocks back into their own clearance query.
            if (feature.x() != 0 || feature.y() != 0 || tile.liquid().present()) {
                upperGround = tile.elevation() * BoardGeometry.level() + BoardRelief.decoration(tile);
                for (int direction = 0; direction < 6; direction++) {
                    var neighbor = scene.tile(tile.coords().translated(direction));
                    if (neighbor == null) { continue; }
                    ground = Math.min(ground, BoardGeometry.groundZ(neighbor));
                    upperGround = Math.max(upperGround,
                          neighbor.elevation() * BoardGeometry.level() + BoardRelief.decoration(neighbor));
                }
            }
            if (object != null) {
                var placement = object.placement();
                if (placement.mode().equals("absolute")) {
                    ground = upperGround = placement.level().floatValue() * BoardGeometry.level();
                } else {
                    ground += placement.offset().floatValue() * BoardGeometry.level();
                    upperGround += placement.offset().floatValue() * BoardGeometry.level();
                }
            }
            boolean fitHeight = custom || feature.kind() == BoardScene.FeatureKind.BUILDING
                  || feature.asset().startsWith("buildings/");
            // A generated plant is modelled at full size from where it stands (its roof: the elevation): never fitted.
            float verticalScale = object != null ? 1 : feature.kind() == BoardScene.FeatureKind.SCENERY
                  ? scale * (float) feature.stretch().z()
                  : custom || wall || multiHex || BoardIndustrial.supports(feature) ? BoardGeometry.level() / GpuBuilding.LEVEL_HEIGHT
                  : feature.height() * BoardGeometry.level() / (fitHeight ? bounds.getDepth() : 1);
            // Scenery grounds its lowest authored vertex, including models with an offset origin. A wall's kit and
            // footprint stand on their zero.
            float low = ground + feature.elevation() * BoardGeometry.level()
                  + (feature.kind() == BoardScene.FeatureKind.SCENERY || wall || multiHex ? 0 : bounds.min.z * verticalScale);
            float height = custom ? feature.height() * BoardGeometry.level()
                  : (wall || multiHex ? bounds.max.z : bounds.getDepth()) * verticalScale;
            if (wall || multiHex) {
                // The tall pier must not reserve empty space over its shorter connecting arms.
                for (Vector3 point : points) { point.z = low + point.z * verticalScale + upperGround - ground; }
            }
            if (earthwork) {
                // An earthwork stands on its hex's ground at its model's own zero.
                points.forEach(point -> point.z = low + point.z * verticalScale);
            }
            // Resolve triangle indices only after all adjustments to the placed vertices.
            var triangles = Part.triangles(parts, points);
            float high = low + height + upperGround - ground;
            if (earthwork) {
                footprints.add(new Footprint(triangles, low + bounds.min.z * verticalScale,
                      high, bounds, false, BoardRelief.metres(EARTHWORK_THIN), ground));
            } else {
                footprints.add(new Footprint(triangles, low, high, bounds, wall || multiHex));
            }
        }
    }

    private static List<Vector3> clearance(ConnectedKit.Kit kit, ConnectedKit.Placement piece) {
        var triangles = ConnectedKit.triangles(kit, 0, piece);
        if (piece.role().startsWith("roof")) {
            var underside = GpuBuildingInterior.plane(triangles, piece.level() * GpuBuilding.LEVEL_HEIGHT, false);
            if (!underside.isEmpty()) { return underside; }
        }
        return triangles;
    }

    /** A kit piece's footprint seen from above: its node and the rows of its placement that give x and y. */
    private record Plan(String node, float xx, float xy, float xz, float x, float yx, float yy, float yz, float y) {
        static Plan of(ConnectedKit.Placement piece) {
            float[] m = piece.matrix().val;
            return new Plan(piece.node(), m[Matrix4.M00], m[Matrix4.M01], m[Matrix4.M02], m[Matrix4.M03],
                  m[Matrix4.M10], m[Matrix4.M11], m[Matrix4.M12], m[Matrix4.M13]);
        }
    }

    /**
     * Use the rendered member's actual mesh and generated floors, in its own frame. A generic decoration transform
     * placed a duplicate of the entire building at every member. Grass compiles only the geometry within blade
     * reach of its terrain, once per planting pass; distant dishes and raised overhangs do not clear ground below.
     */
    private void authored(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        var layout = GpuAuthoredBuilding.layout(scene, tile, feature);
        var prepared = GpuAuthoredBuilding.prepare(scene, List.of(tile)).get(layout);
        float scale = BoardGeometry.hexScale();
        float x = BoardGeometry.centerX(tile.coords()), y = BoardGeometry.centerY(tile.coords());
        List<Vector3> points = new ArrayList<>();
        var meshes = prepared.levels().getFirst().meshes;
        // LibGDX Array reuses its iterator; these immutable meshes are read by several workers at once.
        for (int m = 0; m < meshes.size; m++) {
            var mesh = meshes.get(m);
            for (var part : mesh.parts) {
                for (short index : part.indices) {
                    int at = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                    points.add(new Vector3(x + mesh.vertices[at] * scale, y + mesh.vertices[at + 1] * scale,
                          mesh.vertices[at + 2] * scale));
                }
            }
        }
        for (int floor = 0; floor < prepared.floors().size(); floor++) {
            float z = GpuAuthoredBuilding.floorHeight(layout, floor) * scale;
            for (var p : prepared.floors().get(floor)) { points.add(new Vector3(x + p.x * scale, y + p.y * scale, z)); }
        }
        if (ground != null) {
            var area = BoardGroundFootprint.of(points, ground, plantHeight, plantRadius);
            if (!area.isEmpty()) { groundFootprints.add(area); }
        } else if (!points.isEmpty()) {
            // Other dressing and sky visibility retain the actual height-bearing triangles.
            var bounds = new BoundingBox().inf();
            for (var point : points) { bounds.ext(point); }
            footprints.add(new Footprint(List.copyOf(points), bounds.min.z, bounds.max.z, bounds, true));
        }
    }

    /** A model's finest authored level, read once per file for every hex and worker. */
    private static Geometry geometry(File root, File file) {
        return MODELS.computeIfAbsent(file.getAbsoluteFile(), key -> new BoardKit<>(() -> {
            var data = RigidGlb.loadLods(key, root.toPath()).getFirst();
            var shapes = BoardShape.shapes(data);
            BoundingBox bounds = new BoundingBox().inf();
            var parts = new ArrayList<Part>(shapes.size());
            shapes.forEach((name, shape) -> {
                var corners = new ArrayList<Vector3>(shape.polygons().size() * 3);
                for (var face : shape.polygons()) { Collections.addAll(corners, face.points()); }
                var part = Part.of(RigidGlb.part(name), corners);
                for (var point : part.vertices()) { bounds.ext(point); }
                parts.add(part);
            });
            return new Geometry(List.copyOf(parts), bounds);
        })).get();
    }

    private static Geometry model(String asset) {
        File root = new File(Configuration.dataDir(), "models/board");
        File file = RigidGlb.source(root, asset).file();
        if (!isFile(file) || UNREADABLE.contains(file)) { return null; }
        try {
            return geometry(root, file);
        } catch (RuntimeException failure) {
            unreadable(file, failure);
            return null;
        }
    }

    /** Ground contacts in board coordinates. Eaves and other overhanging parts need no earth beneath them. */
    static List<ConcreteFit.Point> base(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        Coords owner = tile.coords();
        float scale = BoardGeometry.hexScale();
        var frame = BoardFeatures.authoredTransform(BoardGeometry.centerX(owner) + feature.x() * scale,
              BoardGeometry.centerY(owner) + feature.y() * scale, 0, feature);
        var points = new ArrayList<ConcreteFit.Point>();
        var point = new Vector3();
        if (BoardMultiHexBuilding.supports(feature.asset())) {
            var layout = BoardMultiHexBuilding.layout(scene, tile, feature);
            for (var p : BoardMultiHexBuilding.foundation(layout)) {
                point.set(p[0], p[1], 0).mul(frame);
                points.add(new ConcreteFit.Point(point.x, point.y));
            }
            return points;
        }
        var model = model(feature.asset());
        if (model == null) { return null; }
        for (var part : model.parts()) {
            if (!BoardGroundCut.shown(part.number(), feature.parts())) { continue; }
            for (int index : part.indices()) {
                var p = part.vertices().get(index);
                if (p.z > model.bounds().min.z + .1f) { continue; }
                point.set(p).mul(frame);
                points.add(new ConcreteFit.Point(point.x, point.y));
            }
        }
        return points;
    }

    /**
     * Points whose convex hull is a placed object's footprint on the board plane, as drawn: a decal's stamp ({@link
     * BoardDecals#paintRectangle}); a route's track ({@link BoardRail#paths}, its half width either side); else the
     * eight corners of its model's bounds placed by {@link BoardFeatures#decorationTransform} (anchor, turn, tilt,
     * scale, stretch and mirror). Null for a missing or unreadable model, whose placeholder the renderer draws.
     */
    static List<Vector3> outline(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        var object = feature.decoration();
        Coords owner = tile.coords();
        if (object.kind().equals("decal")) { return BoardDecals.paintRectangle(owner, object); }
        if (BoardRail.route(feature)) {
            List<Vector3> result = new ArrayList<>();
            float scale = BoardGeometry.hexScale(), half = BoardRail.halfWidth(feature);
            for (var path : BoardRail.paths(scene, tile, feature)) {
                for (Vector3 p : path) {
                    for (int side = 0; side < 4; side++) {
                        result.add(new Vector3(BoardGeometry.centerX(owner) + (p.x + ((side & 1) * 2 - 1) * half) * scale,
                              BoardGeometry.centerY(owner) + (p.y + ((side & 2) - 1) * half) * scale, 0));
                    }
                }
            }
            return result;
        }
        var model = model(feature.asset());
        if (model == null) { return null; }
        BoundingBox bounds = model.bounds();
        var transform = BoardFeatures.decorationTransform(owner, feature, 0);
        List<Vector3> corners = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            corners.add(new Vector3((i & 1) == 0 ? bounds.min.x : bounds.max.x, (i & 2) == 0 ? bounds.min.y : bounds.max.y,
                  (i & 4) == 0 ? bounds.min.z : bounds.max.z).mul(transform));
        }
        return corners;
    }

    /** The footing of the pier under the tile's joint {@code d} ({@link BoardBridgeFooting#pierFootprint}), solid at every height. */
    private void pier(BoardScene.Tile tile, int d, boolean maglev) {
        var outline = BoardBridgeFooting.pierFootprint(tile, d, maglev);
        var bounds = new BoundingBox().inf();
        outline.forEach(bounds::ext);
        footprints.add(new Footprint(outline, -Float.MAX_VALUE, Float.MAX_VALUE, bounds));
    }

    /** A ground rail's ballast band along each of its centre lines, as triangles, solid at every height. */
    private void rail(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature route) {
        float scale = BoardGeometry.hexScale(), half = BoardRail.halfWidth(route);
        var centre = BoardGeometry.center(tile.coords(), 0);
        for (var path : BoardRail.paths(scene, tile, route)) {
            List<Vector3> triangles = new ArrayList<>();
            var bounds = new BoundingBox().inf();
            for (int i = 1; i < path.size(); i++) {
                Vector3 a = path.get(i - 1), b = path.get(i);
                var across = new Vector3(a.y - b.y, b.x - a.x, 0).nor().scl(half);
                Vector3[] corners = { new Vector3(a).add(across), new Vector3(b).add(across), new Vector3(b).sub(across),
                      new Vector3(a).sub(across) };
                for (Vector3 corner : corners) { corner.set(centre.x + corner.x * scale, centre.y + corner.y * scale, 0); }
                triangles.addAll(List.of(corners[0], corners[1], corners[2], corners[0], corners[2], corners[3]));
                for (Vector3 corner : corners) { bounds.ext(corner); }
            }
            if (!triangles.isEmpty()) { footprints.add(new Footprint(triangles, -Float.MAX_VALUE, Float.MAX_VALUE, bounds)); }
        }
    }

    /**
     * The deck's passage from the hex centre to each of its exit edges ({@link BoardBridge#PASSAGE_HALF_WIDTH} each
     * side), from the slab's underside to the deck: cover tall enough to reach it, under a deck at or near the ground,
     * does not grow through it. A raised deck leaves the ground beneath it as it is. A fallen span
     * ({@link BoardScene.Feature#ruined}) keeps only its landings' solid ramps.
     */
    private void deck(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature bridge) {
        float s = BoardGeometry.hexScale(), centreZ = BoardBridge.deckZ(tile);
        var centre = BoardGeometry.center(tile.coords(), 0);
        for (int d = 0; d < 6; d++) {
            if ((bridge.connections() & (1 << d)) == 0) { continue; }
            var next = scene.tile(tile.coords().translated(d));
            var bank = BoardGeometry.center(tile.coords().translated(d), 0);
            var edge = new Vector3(bank).add(centre).scl(.5f);
            var across = new Vector3(edge).sub(centre).nor();
            across.set(-across.y, across.x, 0).scl(BoardBridge.passage(tile, d) * s);
            float edgeZ = BoardBridge.deckZ(BoardBridge.edgeElevation(tile, next, d));
            if (!bridge.ruined()) {
                passage(centre, edge, across, Math.min(centreZ, edgeZ) - BoardBridge.SLAB * s, Math.max(centreZ, edgeZ));
            }
            if (BoardBridge.family(tile) != BoardBridge.Family.NATURAL && !BoardBridge.guideway(tile)
                  && BoardBridge.bank(tile, next, d) && BoardRoadGrade.ground(next) < BoardBridge.deckLevel(tile)) {
                // The solid ramp begins at the bridge inset and ends with a wider authored landing block.
                // Reserve that whole passage, leaving the level centre of the span height-aware above.
                float lane = (tile.deckCorridor().sides() & 1 << d) != 0
                      ? BoardRoad.CORRIDOR_HALF : BoardRoad.Kind.PAVED.halfWidth;
                var outer = new Vector3(across).nor().scl(Math.max(BoardBridge.passage(tile, d),
                      lane + BoardBridgeFooting.terminalWidth()) * s);
                int e = Math.floorMod(1 - d, 6);
                var corner = BoardGeometry.corner(tile.coords(), 0, e);
                var edgeVector = BoardGeometry.corner(tile.coords(), 0, e + 1).sub(corner);
                var normal = new Vector3(-edgeVector.y, edgeVector.x, 0).nor();
                var inner = new Vector3(centre).lerp(corner, .5f);
                var along = new Vector3(bank).sub(centre).nor();
                var a = new Vector3(centre).add(outer);
                var b = new Vector3(centre).sub(outer);
                a.mulAdd(along, new Vector3(inner).sub(a).dot(normal) / along.dot(normal));
                b.mulAdd(along, new Vector3(inner).sub(b).dot(normal) / along.dot(normal));
                quadrilateral(a, b, new Vector3(bank).sub(outer), new Vector3(bank).add(outer),
                      Math.min(BoardGeometry.groundZ(tile), BoardGeometry.groundZ(next)) - BoardBridge.SLAB * s, centreZ);
            }
        }
    }

    private void passage(Vector3 start, Vector3 end, Vector3 across, float low, float high) {
        var a = new Vector3(start).add(across);
        var b = new Vector3(start).sub(across);
        var c = new Vector3(end).sub(across);
        var d = new Vector3(end).add(across);
        quadrilateral(a, b, c, d, low, high);
    }

    private void quadrilateral(Vector3 a, Vector3 b, Vector3 c, Vector3 d, float low, float high) {
        var bounds = new BoundingBox().inf().ext(a).ext(b).ext(c).ext(d);
        footprints.add(new Footprint(List.of(a, b, c, new Vector3(a), new Vector3(c), d), low, high, bounds));
    }
}
