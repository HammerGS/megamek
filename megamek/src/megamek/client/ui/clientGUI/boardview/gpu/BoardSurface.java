/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import megamek.common.board.ConcreteFit;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.HexTile;
import megamek.common.board.RailRoute;
import megamek.common.board.SingleLane;
import org.megamek.render.math.Triangulation;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** The actual topography of one hex. Rendering, road continuity, banks and picking share it. */
final class BoardSurface {
    /** View geometry survives artwork changes. Check for shape changes once per generation. */
    static final class Cache {
        private Function<Coords, BoardTacticalGeometry.Surface> installed;

        void installed(Function<Coords, BoardTacticalGeometry.Surface> source) {
            installed = source;
            clear();
        }

        BoardTacticalGeometry.Surface installed(Coords at) { return installed == null ? null : installed.apply(at); }

        float height(BoardScene scene, BoardScene.Tile tile, float x, float y) {
            var support = installed(tile.coords());
            return support == null ? get(scene, tile).height(x, y)
                  : sampleHeight(support.faces(), x, y, BoardGeometry.groundZ(tile));
        }
        private static final int CAPACITY = 256;
        private static final class Entry {
            final Key key;
            final BoardSurface surface;
            long generation;
            // The lying faces of its walls over lyingFloor, once asked for (lying).
            List<Face> lying;
            float lyingFloor;

            Entry(Key key, BoardSurface surface, long generation) {
                this.key = key;
                this.surface = surface;
                this.generation = generation;
            }
        }

        private List<BoardScene.Tile> tiles;
        private int revision = -1;
        private int boardId = -1;
        private int width;
        private int height;
        private long generation;
        private boolean columns;
        private final Map<Coords, Entry> surfaces = new LinkedHashMap<>(32, .75f, true);

        BoardSurface get(BoardScene scene, BoardScene.Tile tile) {
            BoardScene ground = columns && tile.bare() ? scene : scene.groundScene();
            if (boardId != scene.boardId() || width != scene.width() || height != scene.height()
                  || revision != BoardGeometry.revision()) {
                clear();
                boardId = scene.boardId();
                width = scene.width();
                height = scene.height();
                revision = BoardGeometry.revision();
            }
            if (tiles != ground.tiles()) {
                tiles = ground.tiles();
                generation++;
            }
            Entry entry = surfaces.get(tile.coords());
            if (entry == null || entry.generation != generation) {
                Key key = geometryKey(ground, ground.tile(tile.coords()));
                if (entry == null || !entry.key.equals(key)) {
                    entry = new Entry(key, columns ? BoardSurface.columns(scene, tile, TerrainLod.FULL)
                          : new BoardSurface(scene, tile), generation);
                    surfaces.put(tile.coords(), entry);
                } else {
                    entry.generation = generation;
                }
            }
            if (surfaces.size() > CAPACITY) { surfaces.remove(surfaces.keySet().iterator().next()); }
            return entry.surface;
        }

        /** The lying faces of the hex's walls over {@code floor} ({@link BoardTacticalGeometry#lying}), kept with its surface. */
        List<Face> lying(BoardScene scene, BoardScene.Tile tile, float floor) {
            BoardSurface surface = get(scene, tile);
            Entry entry = surfaces.get(tile.coords());
            if (entry.lying == null || entry.lyingFloor != floor) {
                entry.lying = BoardTacticalGeometry.lying(surface.walls(scene, floor));
                entry.lyingFloor = floor;
            }
            return entry.lying;
        }

        /** The owning view switches this at its installed graphics-mode boundary. */
        void columns(boolean value) {
            if (columns != value) { columns = value; clear(); }
        }

        void clear() { surfaces.clear(); tiles = null; }
    }

    /** Only inputs that alter topology; the ramp mask also captures second-ring road/bridge approaches. */
    record Geometry(int elevation, int waterDepth, boolean frozen, int roadExits, BoardScene.Surface surface,
          BoardLiquid liquid, List<BoardScene.Feature> features, int ramps,
          List<ConcreteFit.Shift> coast, BoardRoad.Kind road, BoardScene.Biome biome, int cliffTopExits,
          BoardScene.Environment environment, boolean barren, BoardSurfaceBlend.Cover groundCover,
          boolean ultraSublevel, BoardBridge.Family bridge,
          RailRoute.Corridor corridor, RailRoute.Corridor deckCorridor, BoardBackdrop backdrop, int pavementSides,
          boolean singleLane, int laneInbound, Long laneExitFrom, int roadCuts) { }

    /** What of a hex further out can reach a hex's shape: through the water's shore, its level, liquid and ground. */
    record Shape(int elevation, int waterDepth, boolean frozen, BoardLiquid liquid, BoardScene.Surface surface,
          int roadExits, BoardRoad.Kind road, int cliffTopExits, boolean ultraSublevel, BoardBackdrop backdrop) { }

    /** A hex's own geometry and its six neighbours', and the shapes of the hexes out to {@link #SHORE_RINGS}. */
    record Key(List<Geometry> near, List<Shape> far) { }

    /**
     * How many hexes away a hex's shape can move another's water shore, its banks or the corners the shore moves (see
     * {@link BoardRelief#shore}): the field reaches about two hexes, each hex's pull depends on its neighbours, and the
     * land round a corner allows its move by the moves of all its own corners.
     */
    static final int SHORE_RINGS = 6;
    /** Ordinary carriageway and shoulder; shared rail corridors derive their larger gate below. */
    static final float ROAD_MOUTH = HexTile.ROAD_HALF_WIDTH + BoardRoad.SHOULDER;
    /** Both sides of a gate reserve the same road/rail envelope, including a connected bridge's shoulder. */
    static float roadMouth(BoardScene.Tile tile, BoardScene.Tile neighbor, int direction) {
        float width = Math.max(roadMouth(tile, direction), roadMouth(neighbor, (direction + 3) % 6));
        if (tile != null && neighbor != null && connectingBridge(tile, neighbor, direction) != null) {
            width = Math.max(width, ((neighbor.deckCorridor().sides() & 1 << ((direction + 3) % 6)) != 0
                  ? BoardRoad.CORRIDOR_HALF : HexTile.ROAD_HALF_WIDTH) + BoardBridge.SHOULDER);
        }
        return width == 0 ? ROAD_MOUTH : width;
    }

    private static float roadMouth(BoardScene.Tile tile, int direction) {
        if (tile == null) { return 0; }
        if ((tile.corridor().sides() & 1 << direction) != 0) { return BoardRoad.CORRIDOR_HALF + BoardRoad.SHOULDER; }
        if (tile.road() != BoardRoad.Kind.NONE && (tile.roadExits() & 1 << direction) != 0) { return ROAD_MOUTH; }
        return (tile.railExits() & 1 << direction) != 0 ? RailRoute.BALLAST_HALF_WIDTH + BoardRoad.SHOULDER : 0;
    }

    /**
     * Own shape followed by the six neighboring shapes, a missing board neighbor as a null entry; then the shapes of the
     * hexes out to {@link #SHORE_RINGS}, beyond the board's edge the nearest board hex's, as the shore takes them.
     */
    static Key geometryKey(BoardScene scene, BoardScene.Tile tile) {
        List<Geometry> near = new ArrayList<>(7);
        near.add(geometry(scene, tile));
        for (int direction = 0; direction < 6; direction++) {
            near.add(geometry(scene, scene.tile(tile.coords().translated(direction))));
        }
        List<Shape> far = new ArrayList<>();
        Coords at = tile.coords();
        for (int x = at.getX() - SHORE_RINGS; x <= at.getX() + SHORE_RINGS; x++) {
            for (int y = at.getY() - SHORE_RINGS - 1; y <= at.getY() + SHORE_RINGS + 1; y++) {
                int distance = at.distance(x, y);
                if (distance < 2 || distance > SHORE_RINGS) { continue; }
                BoardScene.Tile other = scene.tile(new Coords(Math.clamp(x, 0, scene.width() - 1),
                      Math.clamp(y, 0, scene.height() - 1)));
                far.add(shape(other, other.waterDepth()));
            }
        }
        return new Key(Collections.unmodifiableList(near), List.copyOf(far));
    }

    /** The hex's shape as a hex further out reads it, with the given water depth. */
    static Shape shape(BoardScene.Tile tile, int waterDepth) {
        return new Shape(tile.elevation(), waterDepth, tile.frozen(), tile.liquid(), tile.surface(),
              tile.wayExits(), tile.road(), tile.cliffTopExits(), tile.ultraSublevel(), tile.backdrop());
    }

    private static Geometry geometry(BoardScene scene, BoardScene.Tile tile) {
        return tile == null ? null : new Geometry(tile.elevation(), tile.waterDepth(), tile.frozen(), tile.wayExits(),
              tile.surface(), tile.liquid(), tile.features(), ramps(scene, tile),
              BoardConcrete.of(scene).corners(tile.coords()), tile.road(), tile.biome(), tile.cliffTopExits(), tile.environment(),
              tile.barren(), tile.groundCover(), tile.ultraSublevel(),
              BoardBridge.feature(tile) == null ? null : BoardBridge.family(tile),
              tile.corridor(), tile.deckCorridor(), tile.backdrop(), tile.pavementSides(), BoardRoad.singleLane(tile),
              // A two-lane road reserves its turns into an exit by the exit's way, as derived from the roads beyond it, and by
              // the approaches it lets take it.
              BoardRoad.singleLane(tile) ? SingleLane.inbound(BoardRoad.lanes(scene), tile.coords()) : 0,
              HexAppearance.exitFrom(tile.appearance(), SingleLane.OWNER), tile.roadCuts());
    }

    /** The edges this hex's carriageway ramps down to (see {@link BoardRoadGrade#ramps}). */
    static int ramps(BoardScene scene, BoardScene.Tile tile) {
        return BoardRoadGrade.ramps(scene, tile);
    }

    /** Waterline points per edge; crests, the walls beneath them and the sheets poured over them share them. */
    static final int SHORE_SEGMENTS = 12;
    // Keep the existing mouths and land corners at either end of a boiling shore.
    static final int QUENCH_MARGIN = SHORE_SEGMENTS / 3;
    /**
     * The wet margin, in hex-scale units, the water keeps beyond any land that reaches into its hex: the foot of a
     * slope, the steps and fillet through a corner, and a mouth's ends. The river hugs the slopes it runs between.
     */
    private static final float HUG = 1.5f;
    /** How far, in hex-scale units, a bank keeps the water in from its edge where no slope runs up from the water. */
    private static final float BEACH = 8;
    /**
     * A canal's channel in tile pixels: its half-width at the water, the least half-width its floor keeps, and the radius
     * of a basin with no mouth. Its lining falls {@link #CANAL_BATTER} across per depth.
     */
    private static final float CANAL_HALF = 15, CANAL_FLOOR = 4, CANAL_BASIN = 22, CANAL_BATTER = .27f;
    /** Hex-scale units a riverside's width wanders either way along a bank over lower land. */
    private static final float BANK_WANDER = 3;
    /** How far, in hex-scale units, pavement stops short of a separated side: half the ground showing between two slabs. */
    private static final float PAVEMENT_GAP = 6;
    /** How far, in hex-scale units, a pool swells out round the foot of a fall that pours into it. */
    private static final float PLUNGE_POOL = 6;
    /** The bank, in hex-scale units, the water keeps inside its outline beside land at its own level. */
    private static final float SHORE_BANK = 4.5f;
    /** Rounding, in hex-scale units, at bank corners and across a bank beside higher natural ground. */
    private static final float SHORE_ROUND = 6;
    /** The shore's search along a ray: even steps to the first dry one, then halvings of that step. */
    private static final int SHORE_STEPS = 8;
    private static final int SHORE_HALVINGS = 4;
    /**
     * How much of a beach, in hex-scale units, an open mouth gives up beside a bank where no shore moves the corner,
     * and below a fall, where the pool reaches nearly to the corners so the whole sheet lands in water.
     */
    private static final float MOUTH_OPENING = 4;
    private static final float PLUNGE_OPENING = 6.5f;
    /** How far a fall's lip juts out unevenly over the pool below, at most, in hex-scale units. */
    private static final float LIP_JUT = 3.5f;
    /** A fall's lip: the water stops this far short of its crest so the sheet can curve down over it. */
    private static final float FALL_LIP_WIDTH = .045f;
    private static final float FALL_LIP_DROP = .5f;
    /** Share of each ray from the waterline to the hex centre over which a bed descends; the rest is its plateau. */
    static final float PLATEAU = .75f;
    /**
     * Water depth over a fall's lip, in hex-scale units: the bed rises to a ledge the water pours over, so the wall
     * beneath the fall closes up to just under the sheet. No pool is shallower, so both sides of a corner agree.
     */
    private static final float LIP_DEPTH = 1;
    /**
     * How far out over the pool below the crest bows where the falls of two neighbouring pools meet around it, along
     * the edge the pools share, in hex-scale units: the crest rounds the corner instead of folding into a V. Far enough
     * that the crests beside it never pass inside their hexes; no crest reaches further out.
     */
    static final float VALLEY = 7;

    /**
     * DRESSING is thin detail on the ground, such as tree pits: drawn and picked, never raising what stands there. DUG is
     * ground a feature's model digs and draws itself, as a trench's floor ({@link BoardGroundCut}): it supports and
     * picks, and the terrain never draws it.
     */
    enum Finish { TOP, RIM, CAP, WALL, OUTCROP, SHORE, BED, BANK, ICE, DRESSING, ROUGH, DUG }
    /**
     * landEdge is the edge a bank or wall face stands on (bank artwork takes the hex across it); else -1.
     * Scatter marks cosmetic cover for rendering only; the canonical geometry retains its support/picking behavior.
     */
    record Face(Vector3 a, Vector3 b, Vector3 c, Finish finish, byte landEdge, boolean scatter) {
        // Only -1 and the six hex edges occur. Keep this and scatter in the same word on every terrain triangle.
        Face(Vector3 a, Vector3 b, Vector3 c, Finish finish, int landEdge, boolean scatter) {
            this(a, b, c, finish, (byte) landEdge, scatter);
        }

        Face(Vector3 a, Vector3 b, Vector3 c, Finish finish, int landEdge) {
            this(a, b, c, finish, landEdge, false);
        }

        Face(Vector3 a, Vector3 b, Vector3 c, Finish finish) {
            this(a, b, c, finish, -1);
        }

        /** Height of the face above a point, or negative infinity when the point lies outside it. */
        float height(float x, float y) {
            return height(x, y, .001f * BoardGeometry.hexScale());
        }

        /** {@link #height(float, float)} with the tolerance its caller read once from the settings. */
        float height(float x, float y, float tolerance) {
            float ax = a.x, ay = a.y, az = a.z;
            float bx = b.x, by = b.y, bz = b.z;
            float cx = c.x, cy = c.y, cz = c.z;
            if (x < Math.min(ax, Math.min(bx, cx)) - tolerance
                  || x > Math.max(ax, Math.max(bx, cx)) + tolerance
                  || y < Math.min(ay, Math.min(by, cy)) - tolerance
                  || y > Math.max(ay, Math.max(by, cy)) + tolerance) { return Float.NEGATIVE_INFINITY; }
            float denominator = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
            if (Math.abs(denominator) < 0.00001f) {
                return Float.NEGATIVE_INFINITY;
            }
            float u = ((by - cy) * (x - cx) + (cx - bx) * (y - cy)) / denominator;
            float v = ((cy - ay) * (x - cx) + (ax - cx) * (y - cy)) / denominator;
            float w = 1 - u - v;
            // World-space tolerance keeps rounded edge samples on thin bank triangles even far from the origin.
            // A fixed barycentric tolerance can miss the bank and drop the exposed wall to the riverbed.
            float squared = tolerance * tolerance / (denominator * denominator);
            if ((u >= 0 || u * u <= squared * square(bx - cx, by - cy))
                  && (v >= 0 || v * v <= squared * square(cx - ax, cy - ay))
                  && (w >= 0 || w * w <= squared * square(ax - bx, ay - by))) {
                u = Math.max(0, u);
                v = Math.max(0, v);
                w = Math.max(0, w);
                return (u * az + v * bz + w * cz) / (u + v + w);
            }
            return Float.NEGATIVE_INFINITY;
        }

        private static float square(float dx, float dy) { return dx * dx + dy * dy; }
    }
    record Side(Vector3 a, Vector3 b, float lowA, float lowB, int edge) { }

    /**
     * The crest a fall pours over, at the pool's surface: a smooth curve across its mouth from {@code a} to {@code b}.
     * A free end meets its bank on the edge and leaves along it. Where the next fall carries on, both crests pass one
     * point with one tangent (see {@link #join}): the hex's own corner at a prow, and {@link #VALLEY} out over the pool
     * below where two pools' falls meet around it. A fall that runs on over several edges so curves round them without
     * a corner, and the curve never passes inside its hex: it only ever bows out over the pool it falls into, whose hex
     * it stays in. {@code corner} and {@code outward} are the edge's start and outward normal; {@code jut} how far a
     * free-standing fall's lip may jut out unevenly over the pool below, in world units.
     */
    record Crest(Vector3 a, Vector3 b, Vector3 startTangent, Vector3 endTangent, Vector3 corner, Vector3 outward,
          float jut, float level) {
        /** The point at {@code s}, from 0 at {@code a} to 1 at {@code b}. */
        Vector3 point(float s) {
            if (s <= 0) { return new Vector3(a); }
            if (s >= 1) { return new Vector3(b); }
            float chord = chord(), s2 = s * s, s3 = s2 * s;
            Vector3 p = new Vector3(a).scl(2 * s3 - 3 * s2 + 1).mulAdd(startTangent, chord * (s3 - 2 * s2 + s))
                  .mulAdd(b, 3 * s2 - 2 * s3).mulAdd(endTangent, chord * (s3 - s2));
            p.z = mouthDepth(p, a, a.z, b, b.z, level);
            if (jut > 0) {
                // The lip juts out unevenly over the pool below, as ledges break away from a real one; its ends, on
                // the banks, stay put.
                float m = BoardRelief.metres(1);
                float broken = .6f * BoardRelief.gradient(p.x / (3 * m) + 7.1f, p.y / (3 * m) - 2.3f)
                      + .4f * BoardRelief.gradient(p.x / (1.2f * m) - 4.4f, p.y / (1.2f * m) + 1.9f);
                p.mulAdd(normal(s), jut * Math.clamp(.5f + .6f * broken, 0, 1) * 16 * s2 * (1 - s) * (1 - s));
            }
            float inside = new Vector3(corner.x - p.x, corner.y - p.y, 0).dot(outward);
            return inside > 0 ? p.mulAdd(outward, inside) : p;
        }

        /** The unit direction of the crest at {@code s}, from {@code a} toward {@code b}. */
        Vector3 tangent(float s) {
            if (s <= 0) { return new Vector3(startTangent); }
            if (s >= 1) { return new Vector3(endTangent); }
            float chord = chord(), s2 = s * s;
            Vector3 t = new Vector3(a).scl(6 * s2 - 6 * s).mulAdd(startTangent, chord * (3 * s2 - 4 * s + 1))
                  .mulAdd(b, 6 * s - 6 * s2).mulAdd(endTangent, chord * (3 * s2 - 2 * s));
            t.z = 0;
            return t.nor();
        }

        /** The unit normal of the crest at {@code s}, level and away from the pool: the way the water falls. */
        Vector3 normal(float s) {
            Vector3 t = tangent(s);
            return new Vector3(t.y, -t.x, 0);
        }

        private float chord() {
            return (float) Math.hypot(b.x - a.x, b.y - a.y);
        }

        /** Fraction occupied by each free bank, leaving half a metre of wet rock beside the current. */
        float spillMargin(int depth) {
            float span = chord();
            return Math.max(0, (span - pouring(depth, span) - BoardRelief.metres(1)) / (2 * span));
        }
    }

    final BoardScene.Tile tile;
    /** The river still shapes its bed and the adjoining banks when the visible hex is dry. */
    private final BoardScene.Tile form;
    private final BoardScene scene;
    private final BoardSurface[] receivingWater = new BoardSurface[6];
    final List<Face> faces = new ArrayList<>();
    /** Rough cover is part of the drawn mesh; ordinary units may clip it, infantry can seek footing on it. */
    final List<Face> rough = new ArrayList<>();
    /**
     * A frozen lake as drawn: its slab; the broken pieces round it (cut edges, the ragged margin over open water,
     * floes and shore rubble); and the open leads along ice-free shores. Support and picking use the ICE faces.
     */
    final List<Face> iceSlab = new ArrayList<>(), iceBroken = new ArrayList<>(), iceLeads = new ArrayList<>();
    private List<BoardRough.Placement> roughModels = List.of();
    /** Where troops resting here stand, as the scenery dug into the hex marks it ({@link BoardGroundCut}). */
    private List<BoardGroundCut.Stand> stands = List.of();
    /** Whether scenery dug into the hex's top ({@link Finish#DUG}). */
    private boolean dug;

    List<BoardRough.Placement> roughModels() { return roughModels; }

    List<BoardGroundCut.Stand> stands() { return stands; }

    boolean dug() { return dug; }
    final List<Vector3> water = new ArrayList<>();
    /** The surface overlap inside cliff recesses; these same faces also belong to waterFaces. */
    final List<Face> cliffWater = new ArrayList<>();
    /**
     * The water's full outline within its hex, before a falling mouth pulls its surface back to the crest. Segments on
     * open mouths continue into the next pool; every other segment is a bank.
     */
    final List<Vector3> outline = new ArrayList<>();
    final List<Face> waterFaces = new ArrayList<>();
    private List<GpuWaterCover.WaterTop> waterTops;
    /** Extra contacts where the solid cliff's triangle edges bend the constructed water outline. */
    private final Map<Integer, List<Vector3>> waterContacts = new LinkedHashMap<>();
    /** The water's cut face where the board's edge cuts it off, facing out; drawn like its surface. */
    final List<Face> cutFaces = new ArrayList<>();
    final List<Side> waterfalls = new ArrayList<>();
    /** Finished on the terrain worker, then borrowed by rendering and picking without retaining this builder. */
    private List<GpuFrozenWaterfall.Geometry> frozenFalls;

    /** Adjacent workers clip against the same finished water faces. Each keeps its own candidate grid. */
    synchronized List<GpuWaterCover.WaterTop> waterTops() {
        if (waterTops == null) { waterTops = GpuWaterCover.mergeTops(this); }
        return waterTops;
    }

    List<GpuFrozenWaterfall.Geometry> frozenFalls() {
        if (frozenFalls == null) {
            frozenFalls = tile.frozen()
                  ? waterfalls.stream().map(drop -> GpuFrozenWaterfall.geometry(this, drop, lod)).toList() : List.of();
        }
        return frozenFalls;
    }
    final int ramps;
    /** Whether carriageways cut this column's top (see {@link #reservedTop}); its edges then have discontinuous roofs. */
    private boolean roadCut;
    /** Engineered walls inside a concrete hex, between its level slab and a cut or raised road. */
    final List<Face> retainingWalls = new ArrayList<>();
    /** Precast containment walls retaining the cuts roads make in natural slopes; see {@link BoardRelief#DEFAULT_CONTAINMENT_WALLS}. */
    final List<Face> containmentWalls = new ArrayList<>();
    /**
     * The cut faces natural ground leaves beside a road built in concrete ({@link BoardRoadGrade#poured}), drawn as a
     * concrete hex's own: the top's first, then its walls'.
     */
    final List<Face> pouredWalls = new ArrayList<>();
    /** How many of the poured walls are the top's. */
    private int pouredTop;
    /** The reserved road surface this hex emits, which cut faces in its walls meet. */
    private List<Face> reservedRoad = List.of();
    /** {@link #reservedRoad}'s faces, by identity (#carries). */
    private final Set<Face> reservedFaces = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The roads around and, on natural ground, its easing into them (Enhanced); null where none reaches. */
    private BoardRoadBank bank;

    final BoardRelief relief;
    /**
     * What the cliff pass asks of a neighbour's relief, settled as the relief is made: each corner's shore shift and
     * whether each edge's cliff stands into this hex's water. That pass runs every hex on its own thread, and the
     * relief's caches are its own hex's.
     */
    private final float[][] shoreShifts = new float[6][];
    private final boolean[] wetCliffs = new boolean[6];
    private final TerrainLod lod;
    private final boolean columns;
    private final List<Face> edgeTopography = new ArrayList<>();
    private List<Face> wallFaces;
    /** The quay walls of this hex's extensions (BoardConcrete#extensions), which are among its faces. */
    private final List<Face> quayWalls = new ArrayList<>();
    /** The paved tops over this hex's quay extensions (#quay), which are among its faces too. */
    private final List<Face> quayTops = new ArrayList<>();
    /** How far, in metres, a quay extension's top lies over ground at its own level (#quay). */
    private static final float SLAB = .03f;
    private float wallFloor = Float.NaN;
    /**
     * Open mouths by edge: connected liquid continues there, so no bank rises across that edge and a wall exposed
     * on it starts at the bed rather than at the hex's own top.
     */
    private int openMouths;
    /** Whether the far level built this hex (#farTop): its walls are #farWalls. */
    private boolean farHex;
    /** Whether this water is a canal ({@link BoardRelief#canalHex}): a lined channel of one width. */
    private boolean canal;
    /** A canal deck's ramps, which cut into its concrete. */
    private List<RampCut> deckCuts = List.of();
    private boolean gradedWater;
    /** One profile per non-level mouth, shared by the water, bed and exposed ledges. */
    private StreamSlope[] waterGrades;
    private BoardScene.Surface gorgeRock;
    /** Finished sloping-water triangles, indexed once after construction; construction itself still samples directly. */
    private GpuBiomeVegetation.Support waterSupport;
    /** The faces of a sculpted bed that stay clear of the hex outline, as a range of {@link #faces}. */
    private int interiorFrom, interiorTo;
    /**
     * Per falling edge, the crest's normal at its first and last corner where another fall of the same drop carries
     * on, from this pool or from the neighbouring one; null where the end is free. See {@link #join}.
     */
    private final Vector3[] joinA = new Vector3[6];
    private final Vector3[] joinB = new Vector3[6];
    /** Per falling edge, the crest its water pours over; null elsewhere. */
    private final Crest[] crests = new Crest[6];
    /**
     * The bed's outer ring, along the waterline and out along the crests: the top of the walls that stand under falls.
     */
    private Vector3[] bedOutline;
    /** Optional render-only bed. Optical depth, support, rocks and neighbouring walls always use {@link #faces}. */
    private List<Face> renderBed;
    /** Whether a separated side of this water hex ends in open water ({@link #stripTip}). */
    private boolean openEnds;
    /** The ground showing where this hex's pavement stops short of a separated side ({@link #pavementGaps}). */
    private final java.util.Set<Face> gaps = new java.util.LinkedHashSet<>();
    /** A water hex's waterline, frozen or not, which its sculpted banks run down to; null on land. */
    private Vector3[] waterline;
    /** The waterline with each falling mouth moved out to its crest; null on land. */
    private Vector3[] crestLine;
    private final Vector3 center;
    private final Vector3[] corners = new Vector3[6];
    /** A water hex's outline corners at its level: its corners as the shore moves them; null on land. */
    private Vector3[] shoreCorners;
    /** The bank and corner clearances that keep a water hex's shore away from the surrounding land. */
    private List<Bank> banks;

    /** A bank's inward clearance. The shared stream field supplies the curve across hex boundaries. */
    private record Bank(float x, float y, float nx, float ny, float width) {
        float clearance(float px, float py) {
            float dx = px - x, dy = py - y;
            return dx * nx + dy * ny - width;
        }
    }

    /** Finished water geometry only: no scene, procedural relief cache or neighbouring surface is retained. */
    record WaterGeometry(Coords coords, TerrainLod lod, int ramps, List<Face> faces, List<Vector3> water,
          List<Face> cliffWater, List<Vector3> outline, List<Face> waterFaces, Map<Integer, List<Vector3>> contacts,
          List<Face> cutFaces, List<Side> waterfalls, List<GpuFrozenWaterfall.Geometry> frozenFalls, List<Face> edgeTopography,
          int openMouths,
          List<Face> rough, List<BoardRough.Placement> roughModels, List<Face> iceSlab, List<Face> iceBroken,
          List<Face> iceLeads,
          boolean graded, StreamSlope[] grades, Vector3[] joinsA, Vector3[] joinsB, Crest[] crests, Vector3[] bedOutline,
          Vector3[] waterline, Vector3[] crestLine, Vector3[] shoreCorners) {
        BoardSurface surface(BoardScene scene) { return new BoardSurface(scene, this); }
    }

    WaterGeometry waterGeometry() {
        return new WaterGeometry(tile.coords(), lod, ramps, List.copyOf(faces), List.copyOf(water),
              List.copyOf(cliffWater), List.copyOf(outline), List.copyOf(waterFaces), Map.copyOf(waterContacts),
              List.copyOf(cutFaces), List.copyOf(waterfalls), frozenFalls(), List.copyOf(edgeTopography), openMouths,
              List.copyOf(rough), roughModels, List.copyOf(iceSlab), List.copyOf(iceBroken), List.copyOf(iceLeads),
              gradedWater, waterGrades, joinA.clone(), joinB.clone(), crests.clone(), bedOutline, waterline, crestLine,
              shoreCorners);
    }

    /** Fresh query context around unchanged finished water; rebuilding its many bed/cliff triangles is unnecessary. */
    private BoardSurface(BoardScene scene, WaterGeometry geometry) {
        this.scene = scene;
        columns = false;
        tile = scene.tile(geometry.coords());
        form = tile;
        lod = geometry.lod();
        farHex = far(tile, lod);
        ramps = geometry.ramps();
        center = BoardGeometry.center(tile.coords(), tile.elevation());
        for (int edge = 0; edge < 6; edge++) { corners[edge] = BoardGeometry.corner(tile.coords(), tile.elevation(), edge); }
        relief = new BoardRelief(scene, tile, ramps, lod);
        settleRelief();
        faces.addAll(geometry.faces());
        rough.addAll(geometry.rough());
        roughModels = geometry.roughModels();
        iceSlab.addAll(geometry.iceSlab());
        iceBroken.addAll(geometry.iceBroken());
        iceLeads.addAll(geometry.iceLeads());
        water.addAll(geometry.water());
        cliffWater.addAll(geometry.cliffWater());
        outline.addAll(geometry.outline());
        waterFaces.addAll(geometry.waterFaces());
        waterContacts.putAll(geometry.contacts());
        cutFaces.addAll(geometry.cutFaces());
        waterfalls.addAll(geometry.waterfalls());
        frozenFalls = geometry.frozenFalls();
        edgeTopography.addAll(geometry.edgeTopography());
        openMouths = geometry.openMouths();
        gradedWater = geometry.graded();
        waterGrades = geometry.grades();
        System.arraycopy(geometry.joinsA(), 0, joinA, 0, 6);
        System.arraycopy(geometry.joinsB(), 0, joinB, 0, 6);
        System.arraycopy(geometry.crests(), 0, crests, 0, 6);
        bedOutline = geometry.bedOutline();
        waterline = geometry.waterline();
        crestLine = geometry.crestLine();
        shoreCorners = geometry.shoreCorners();
        if (gradedWater) { waterSupport = new GpuBiomeVegetation.Support(tile.frozen() ? iceSlab : waterFaces); }
    }

    BoardSurface(BoardScene scene, BoardScene.Tile tile) {
        this(scene, tile, TerrainLod.FULL);
    }

    BoardSurface(BoardScene scene, BoardScene.Tile tile, TerrainLod lod) {
        this(scene, tile, lod, null);
    }

    BoardSurface(BoardScene scene, BoardScene.Tile tile, TerrainLod lod, BoardDecals.Opacity paint) {
        this(scene, tile, true, lod, false, paint);
    }

    TerrainLod lod() { return lod; }

    /** Classic routes keep their course and end heights in an otherwise sharp, unmoved column, on straight ramps. */
    static BoardSurface columns(BoardScene scene, BoardScene.Tile tile, TerrainLod lod) {
        return new BoardSurface(scene, tile, false, lod, true, null);
    }

    boolean columns() { return columns; }

    private BoardSurface(BoardScene scene, BoardScene.Tile tile, boolean detailed, TerrainLod lod) {
        this(scene, tile, detailed, lod, false, null);
    }

    private BoardSurface(BoardScene scene, BoardScene.Tile tile, boolean detailed, TerrainLod lod, boolean columns,
          BoardDecals.Opacity paint) {
        BoardScene.Tile shown = tile;
        if (!columns || !tile.bare()) { scene = scene.groundScene(); }
        tile = scene.tile(tile.coords());
        if (lod == TerrainLod.FAR && keepsDistant(scene, tile)) { lod = TerrainLod.DISTANT; }
        this.lod = lod;
        this.columns = columns;
        this.scene = scene;
        form = tile;
        this.tile = tile.bare() ? shown : tile;
        center = BoardGeometry.center(tile.coords(), columns ? tile.elevation() : tile.groundLevel());
        for (int edge = 0; edge < 6; edge++) {
            corners[edge] = BoardGeometry.corner(tile.coords(), columns ? tile.elevation() : tile.groundLevel(), edge);
        }
        ramps = ramps(scene, tile);
        // The relief first: a water hex lays out its waterline round the steps the relief puts beside it.
        relief = new BoardRelief(scene, tile, ramps, lod, paint);
        settleRelief();
        if (columns) {
            if (tile.liquid().present()) {
                if (!tile.frozen()) {
                    for (var corner : corners) { corner.z = BoardGeometry.waterZ(tile); }
                    fan(corners, BoardGeometry.waterZ(tile), Finish.TOP);
                    waterFaces.addAll(faces);
                    faces.clear();
                }
                float solid = tile.frozen() ? BoardGeometry.surfaceZ(tile) : BoardGeometry.groundZ(tile);
                for (var corner : corners) { corner.z = solid; }
                fan(corners, solid, tile.frozen() ? Finish.ICE : Finish.BED);
            } else if (!reservedTop()) { fan(corners, center.z, Finish.TOP); }
            edgeTopography.addAll(faces);
            return;
        }
        farHex = far(tile, lod);
        if (farHex) {
            farTop();
            return;
        }
        if (tile.backdrop().present()) {
            // Aerospace cells retain one flat selectable plane; there is no ground to sculpt or bank.
            fan(corners, center.z, Finish.TOP);
        } else if (tile.ultraSublevel()) {
            // A closed, flat cap below the mouth; neighbouring columns supply the pit's cliffs.
            fan(corners, center.z, Finish.TOP);
        } else if (tile.liquid().present()) {
            river(scene);
        } else {
            // As the shore moves its corners, which a flat top stands in for when its neighbours seek their walls.
            Vector3[] outline = new Vector3[6];
            for (int k = 0; k < 6; k++) { outline[k] = moved(k); }
            fan(outline, center.z, Finish.TOP);
        }
        for (int i = 0; i < faces.size(); i++) {
            // Only faces reaching the hex outline can meet a neighbour's: a bed's inner rings never do.
            if (i < interiorFrom || i >= interiorTo) { edgeTopography.add(faces.get(i)); }
        }
        if (detailed && !tile.ultraSublevel() && !tile.backdrop().present()) {
            int falls = 0;
            for (int edge = 0; edge < 6; edge++) { falls |= crests[edge] == null ? 0 : 1 << edge; }
            // Banks meet the actual ground rim, including emerged shallow bars, while the water keeps its level.
            relief.top(this, bedOutline, openMouths, crestLine, falls);
            if (canal) {
                List<Face> cuts = cutRamps();
                relief.lining(faces);
                relief.castWalls(cuts);
            }
            // Past a separated side's nose the bank has no width: it would only stand as a sheet in the water.
            if (openEnds) {
                faces.removeIf(face -> face.finish() != Finish.BED && relief.stripLand(face.a().x, face.a().y) == 0
                      && relief.stripLand(face.b().x, face.b().y) == 0 && relief.stripLand(face.c().x, face.c().y) == 0);
            }
            meetWetCliffs();
            pavementGaps();
            reserveRoads();
            dig();
            quay(scene);
            relief.field(faces);
            closeTJunctions(List.of(faces), joints(), acrossRoad());
            int roughStart = faces.size();
            relief.boulders(faces);
            roughModels = BoardRough.place(this);
            rough.addAll(faces.subList(roughStart, faces.size()));
        }
        if (gradedWater && !tile.bare()) {
            waterSupport = new GpuBiomeVegetation.Support(tile.frozen() ? iceSlab : waterFaces);
        }
    }

    /**
     * The far level's hex (TerrainLod#FAR), from its tile alone: its ground a fan at its level; water a fan at its
     * surface above a bed fan, or ice.
     */
    private void farTop() {
        float surface = BoardGeometry.waterZ(form);
        if (form.liquid().present()) {
            // Where the water runs on, as #river has it: a mouth. Its waterline the hex's outline at the surface,
            // straight (the water's fields read it, #waterBoundary).
            for (int e = 0; e < 6; e++) {
                BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
                if (next == null || form.joins(next, BoardGeometry.edgeDirection(e))) { openMouths |= 1 << e; }
            }
            Vector3[] hex = farOutline(surface), outline = farOutline(surface);
            // Today's channel: a corner between two banks stands in toward the middle; one beside a mouth moves along
            // the mouth's edge, as the next hex moves it, so the two waters still meet there. Only a raised bank does:
            // beside land at the water's level the water reaches the edge, over its bed rising to the shore.
            Vector3 middle = new Vector3(center.x, center.y, surface);
            boolean[] bank = new boolean[6];
            for (int e = 0; e < 6; e++) {
                BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
                boolean beach = next != null && !next.liquid().present() && !next.backdrop().present()
                      && farZ(next) < surface + .5f * BoardGeometry.level();
                bank[e] = (openMouths & 1 << e) == 0 && !beach;
            }
            for (int k = 0; k < 6; k++) {
                boolean before = bank[(k + 5) % 6], after = bank[k];
                if (before && after) {
                    outline[k].lerp(middle, FAR_SHORE);
                } else if (before) {
                    outline[k].lerp(hex[(k + 1) % 6], FAR_MOUTH);
                } else if (after) {
                    outline[k].lerp(hex[(k + 5) % 6], FAR_MOUTH);
                }
            }
            // A mouth into water a gentle step away slopes, as at every finer level (#gradeWaterline): its corners
            // at the mean of the waters meeting there, which the next hex's fan shares; only a higher step falls.
            for (int k = 0; k < 6; k++) {
                int before = (k + 5) % 6;
                boolean openBefore = (openMouths & 1 << before) != 0, openAfter = (openMouths & 1 << k) != 0;
                if (openBefore && openAfter) {
                    List<BoardScene.Tile> joined = cornerWater(scene, k);
                    float sum = 0;
                    for (BoardScene.Tile other : joined) { sum += BoardGeometry.waterZ(other); }
                    outline[k].z = sum / joined.size();
                } else if (openBefore || openAfter) {
                    BoardScene.Tile other = neighbor(scene, openBefore ? before : k);
                    if (waterSlope(form, other)) { outline[k].z = (surface + BoardGeometry.waterZ(other)) / 2; }
                }
                gradedWater |= Math.abs(outline[k].z - surface) > .0001f;
            }
            waterline = new Vector3[6 * SHORE_SEGMENTS];
            for (int i = 0; i < waterline.length; i++) {
                int k = i / SHORE_SEGMENTS;
                float t = i % SHORE_SEGMENTS / (float) SHORE_SEGMENTS;
                waterline[i] = new Vector3(outline[k]).lerp(outline[(k + 1) % 6], t);
            }
            crestLine = waterline.clone();
            if (tile.liquid().present() && !tile.frozen()) {
                fan(outline, surface, Finish.TOP);
                waterFaces.addAll(faces);
                faces.clear();
                // A sloping fan's heights are its drawn ones (#waterHeight), as at every finer level.
                if (gradedWater) { waterSupport = new GpuBiomeVegetation.Support(waterFaces); }
                farFalls(outline, surface);
                farCut(outline);
                // Today's shore band between the water and the hex's edge, at the waterline, over the bed.
                for (int e = 0; e < 6; e++) {
                    if (bank[e]) { quad(hex[e], hex[(e + 1) % 6], outline[(e + 1) % 6], outline[e], Finish.SHORE); }
                }
            }
        }
        // The ground: its centre at its own level, each corner at the mean of the hexes meeting there; natural land
        // with today's bank band along its steps.
        Finish ground = !form.liquid().present() ? Finish.TOP : form.frozen() ? Finish.ICE : Finish.BED;
        float[] drops = form.liquid().present() || !natural() ? null : farDrops();
        if (drops == null) { fan(farCorners(scene), farZ(form), ground); } else { farBanks(farCorners(scene), drops); }
        // A water hex's bed and shore shade as today's wet ground: their vertices carry the water's optics.
        if (tile.liquid().present() && !tile.frozen()) {
            for (Face face : faces) {
                if (face.finish() != Finish.BED && face.finish() != Finish.SHORE) { continue; }
                Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                    relief.setShade(p, new BoardRelief.Shade(normal, BoardRelief.Kind.GROUND, 1, tile.groundLevel(),
                          99, 99, .3f));
                }
            }
        }
        edgeTopography.addAll(faces);
    }

    /**
     * The far hex's corners (#farTop): each at the mean ground (#farZ) of the hexes on the board meeting there; where
     * water and land meet, at the waterline (the highest there): the land slopes down to it as a bank, and the bed
     * rises to it, a shallow fringe, as today's shores do.
     */
    private Vector3[] farCorners(BoardScene scene) {
        Vector3[] result = new Vector3[6];
        for (int k = 0; k < 6; k++) {
            float sum = 0, shore = Float.NEGATIVE_INFINITY;
            int count = 0;
            boolean land = false;
            // Corner k is shared with the hexes across edges k - 1 and k.
            for (int e : new int[] { -1, (k + 5) % 6, k }) {
                BoardScene.Tile hex = e < 0 ? form
                      : scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
                if (hex == null || hex.backdrop().present()) { continue; }
                sum += farZ(hex);
                count++;
                if (hex.liquid().present() && !hex.frozen()) { shore = Math.max(shore, BoardGeometry.waterZ(hex)); }
                else { land = true; }
            }
            float z = land && shore > Float.NEGATIVE_INFINITY ? shore : sum / count;
            result[k] = new Vector3(corners[k].x, corners[k].y, z);
        }
        return result;
    }

    /** Whether the far level built this hex (#farTop). */
    boolean farHex() { return farHex; }

    /**
     * A far water hex's falls (#farTop): on each mouth whose next water lies lower, by more than the gentle step that
     * slopes (#waterSlope), a straight crest along the water's outline there (#crests) and a fall from it to the next
     * water's surface (#waterfalls), which today's waterfall drawing takes: its sheet, back and spray.
     */
    private void farFalls(Vector3[] outline, float surface) {
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
            if ((openMouths & 1 << e) == 0 || next == null || !next.liquid().present() || next.frozen()) { continue; }
            if (waterSlope(tile, next)) { continue; }
            float low = BoardGeometry.waterZ(next);
            if (low > surface - .05f * BoardGeometry.level()) { continue; }
            Vector3 a = new Vector3(outline[e]), b = new Vector3(outline[(e + 1) % 6]);
            Vector3 along = new Vector3(b).sub(a);
            along.z = 0;
            along.nor();
            // Level and away from the pool: the way the water falls.
            Vector3 out = new Vector3(along.y, -along.x, 0);
            crests[e] = new Crest(a, b, along, new Vector3(along), new Vector3(a), out, 0, surface);
            waterfalls.add(new Side(new Vector3(a), new Vector3(b), low, low, e));
        }
    }

    /**
     * A far water hex's cut face where the board's edge cuts through it (#farTop): from its far bed corners up to its
     * water's corners ({@code outline}, which a sloping mouth beside the edge moves), as #cut draws today's.
     */
    private void farCut(Vector3[] outline) {
        Vector3[] bed = farCorners(scene);
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
            if (next != null && !next.backdrop().present()) { continue; }
            Vector3 a = bed[e], b = bed[(e + 1) % 6];
            float zA = outline[e].z, zB = outline[(e + 1) % 6].z;
            if (a.z >= zA && b.z >= zB) { continue; }
            Vector3 topA = new Vector3(a.x, a.y, zA), topB = new Vector3(b.x, b.y, zB);
            cutFaces.add(new Face(new Vector3(a), new Vector3(b), topB, Finish.TOP, e));
            cutFaces.add(new Face(new Vector3(a), new Vector3(topB), topA, Finish.TOP, e));
        }
    }

    /** Aerospace cells and ultra sublevel caps retain their flat planes at every distance. */
    private static boolean far(BoardScene.Tile tile, TerrainLod lod) {
        return lod == TerrainLod.FAR && !tile.backdrop().present() && !tile.ultraSublevel();
    }

    /**
     * Whether a hex keeps DISTANT's geometry at the far level: a bridge's span and the hexes round it, the ground its
     * arch (BoardNaturalBridge) or its deck and abutments (BoardBridgeFooting) are built to meet.
     */
    static boolean keepsDistant(BoardScene scene, BoardScene.Tile tile) {
        if (BoardBridge.feature(tile) != null) { return true; }
        for (int d = 0; d < 6; d++) {
            if (BoardBridge.feature(scene.tile(tile.coords().translated(d))) != null) { return true; }
        }
        return false;
    }

    /** The share of the way to its centre a far bank band reaches in from its edge (#farBanks): 3 m. */
    private static final float FAR_BANK = .2f;
    /**
     * A far bank band's lighting normal's height by the levels it steps, 1, 2, 3 or more (#farBanks): today's bank
     * faces' (CAP) on Ocoee.
     */
    private static final float[] FAR_BANK_NORMAL = { .93f, .69f, .31f };

    /**
     * Per edge, how far a far natural land hex's ground falls to the next land hex's (#farBanks), or to the next
     * water's surface, negative where it rises; 0 where they stand within half a level, beside an ultra sublevel, and
     * off the board. Null where no edge steps.
     */
    private float[] farDrops() {
        float[] drops = null;
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
            if (next == null || next.backdrop().present() || next.ultraSublevel()) { continue; }
            boolean water = next.liquid().present() && !next.frozen();
            float drop = farZ(tile) - (water ? BoardGeometry.waterZ(next) : farZ(next));
            if (Math.abs(drop) < .5f * BoardGeometry.level() || water && drop < 0) { continue; }
            if (drops == null) { drops = new float[6]; }
            drops[e] = drop;
        }
        return drops;
    }

    /**
     * A far land hex's fan (#farTop) with today's bank band along each edge that steps (#farDrops): a strip from the
     * edge #FAR_BANK of the way in, in the fan's plane, its faces CAP and shaded as today's bank faces are
     * (BoardRelief#bankShade): the higher hex's strip the bank's crest half, the lower's its foot half. A radial line
     * beside a strip carries its inner point on both sides, so no T-junction opens.
     */
    private void farBanks(Vector3[] top, float[] drops) {
        Vector3 middle = new Vector3(center.x, center.y, farZ(tile));
        Vector3[] inner = new Vector3[6];
        for (int k = 0; k < 6; k++) { inner[k] = new Vector3(top[k]).lerp(middle, FAR_BANK); }
        int from = faces.size();
        for (int k = 0; k < 6; k++) {
            int next = (k + 1) % 6;
            boolean a = drops[k] != 0 || drops[(k + 5) % 6] != 0, b = drops[k] != 0 || drops[next] != 0;
            if (a && b) {
                triangle(middle, inner[k], inner[next], Finish.TOP);
                quad(inner[k], top[k], top[next], inner[next], drops[k] != 0 ? Finish.CAP : Finish.TOP, k);
            } else if (a) {
                triangle(middle, inner[k], top[next], Finish.TOP);
                triangle(inner[k], top[k], top[next], Finish.TOP);
            } else if (b) {
                triangle(middle, top[k], inner[next], Finish.TOP);
                triangle(inner[next], top[k], top[next], Finish.TOP);
            } else {
                triangle(middle, top[k], top[next], Finish.TOP);
            }
        }
        float apothem = edgeDistance(center, 0), level = BoardGeometry.level();
        for (Face face : faces.subList(from, faces.size())) {
            if (face.finish() != Finish.CAP) { continue; }
            int e = face.landEdge();
            float drop = Math.abs(drops[e]);
            // Lit as today's bank faces, facing the lower hex.
            Vector3 out = new Vector3(corners[e]).add(corners[(e + 1) % 6]).scl(.5f).sub(center);
            out.z = 0;
            out.nor().scl(Math.signum(drops[e]));
            float up = FAR_BANK_NORMAL[Math.clamp(Math.round(drop / level), 1, 3) - 1];
            Vector3 normal = out.scl((float) Math.sqrt(1 - up * up)).add(0, 0, up);
            for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                // 0 at the edge, 1 on the strip's inner line: the crest on the higher side, the foot on the lower.
                float in = Math.min(1, edgeDistance(p, e) / (apothem * FAR_BANK));
                float depth = drop * (drops[e] > 0 ? 1 - in : 1 + in) * .5f;
                relief.bankShade(p, normal, drop, depth);
            }
        }
    }

    /** A far hex's ground (#farTop): its ground's level, a water hex's bed, a frozen one's ice. */
    private static float farZ(BoardScene.Tile tile) {
        if (!tile.liquid().present()) { return BoardGeometry.center(tile.coords(), tile.groundLevel()).z; }
        return tile.frozen() ? BoardGeometry.surfaceZ(tile) : BoardGeometry.groundZ(tile);
    }

    /** The share of the way to its centre a far water hex's corner between two banks stands in (#farTop). */
    private static final float FAR_SHORE = .4f;
    /** The share of a far water hex's mouth edge each of its ends stands in along it (#farTop). */
    private static final float FAR_MOUTH = .2f;

    /** The hex's corners at height z. */
    private Vector3[] farOutline(float z) {
        Vector3[] outline = new Vector3[6];
        for (int k = 0; k < 6; k++) { outline[k] = new Vector3(corners[k].x, corners[k].y, z); }
        return outline;
    }

    /**
     * The far level's walls (TerrainLod#FAR): two far hexes share their corners, so none stands between them. A
     * board's edge stands down to the floor, a pit's side down to its cap. Where the next hex may be DISTANT (the next
     * chunk's, or one that keeps DISTANT, #keepsDistant), a skirt hangs from the edge to #skirtLow, and the DISTANT hex
     * hangs its own (#distantSkirts): whichever ground stands higher there, its skirt closes the gap. Both stay below
     * the ground where two far hexes meet.
     */
    Map<Side, List<Face>> farWalls(BoardScene scene, float floor) {
        if (tile.bare()) { scene = this.scene; }
        Map<Side, List<Face>> result = new LinkedHashMap<>();
        Vector3[] top = farCorners(scene);
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
            if (next != null && next.backdrop().present()) { next = null; }
            Vector3 a = new Vector3(top[e]), b = new Vector3(top[(e + 1) % 6]);
            if (next == null) {
                Side side = new Side(a, b, floor, floor, e);
                result.put(side, relief.straightWall(side));
                continue;
            }
            if (next.ultraSublevel()) {
                // An ultra sublevel keeps its flat cap at every level: its pit's side stands down to it here.
                Side pit = new Side(a, b, farZ(next), farZ(next), e);
                result.put(pit, relief.straightWall(pit));
                continue;
            }
            if (TerrainLod.sameChunk(tile.coords(), next.coords()) && !keepsDistant(scene, next)) { continue; }
            float low = skirtLow(scene, e, Math.min(a.z, b.z));
            Side skirt = new Side(a, b, low, low, e);
            List<Face> faces = new ArrayList<>(relief.straightWall(skirt));
            // The next hex lower than the edge, or land beside this water: the skirt's flare (#flare) under its bank.
            boolean shore = form.liquid().present() && !next.liquid().present();
            if (shore || farZ(next) < Math.max(a.z, b.z)) { flare(next, e, a, b, low, faces); }
            result.put(skirt, faces);
        }
        return result;
    }

    /**
     * A far skirt's flare on edge e (a to b) toward a next hex lower than it, or toward land beside this water,
     * whose bank at DISTANT reaches into the land hex (#farWalls): from a hair below the edge out to the next hex's
     * radial lines #FAR_BANK of the way to its centre, at the next hex's level but at least that hair under its fan's
     * plane there, and a skirt dropping from its outer side to {@code low}. It lies inside the next hex's fan
     * triangle on this edge, under its fan where two far chunks meet; where a DISTANT hex's ground starts behind
     * today's bank, it covers that bank seen from above, shaded as the band's foot half (#farBanks). Its faces go into
     * {@code faces}.
     */
    private void flare(BoardScene.Tile next, int e, Vector3 a, Vector3 b, float low, List<Face> faces) {
        float level = BoardGeometry.level(), hair = .01f * level, own = farZ(next);
        Vector3 middle = BoardGeometry.center(next.coords(), 0);
        Vector3 ia = new Vector3(a.x, a.y, a.z - hair), ib = new Vector3(b.x, b.y, b.z - hair);
        Vector3 fa = new Vector3(a).lerp(new Vector3(middle.x, middle.y, own), FAR_BANK);
        Vector3 fb = new Vector3(b).lerp(new Vector3(middle.x, middle.y, own), FAR_BANK);
        fa.z = Math.min(own, fa.z) - hair;
        fb.z = Math.min(own, fb.z) - hair;
        Face first = new Face(new Vector3(ib), new Vector3(ia), new Vector3(fa), Finish.CAP, e);
        Face second = new Face(new Vector3(ib), new Vector3(fa), new Vector3(fb), Finish.CAP, e);
        // Lit as the band's foot half, facing the lower hex: from half the step at the edge to its foot outside.
        float drop = Math.max(0, Math.max(farZ(form), Math.max(a.z, b.z)) - own);
        float up = FAR_BANK_NORMAL[Math.clamp(Math.round(drop / level), 1, 3) - 1];
        Vector3 out = new Vector3(middle).sub(center);
        out.z = 0;
        Vector3 normal = out.nor().scl((float) Math.sqrt(1 - up * up)).add(0, 0, up);
        for (Face face : List.of(first, second)) {
            for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                boolean edge = p.epsilonEquals(ia, .0001f) || p.epsilonEquals(ib, .0001f);
                relief.bankShade(p, normal, drop, edge ? drop * .5f : drop);
            }
            faces.add(face);
        }
        faces.addAll(relief.straightWall(new Side(fa, fb, low, low, e)));
    }

    /**
     * A skirt's foot on edge e (#farWalls, #distantSkirts): a level below {@code top} and the lowest ground of the
     * hexes meeting the edge's two corners, so the next hex's ground, falling to a third hex at a corner, stays closed
     * over a step of any height.
     */
    private float skirtLow(BoardScene scene, int e, float top) {
        float low = top;
        for (int d : new int[] { -1, e, (e + 5) % 6, (e + 1) % 6 }) {
            BoardScene.Tile hex = d < 0 ? tile : scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(d)));
            if (hex != null && !hex.backdrop().present()) { low = Math.min(low, farZ(hex)); }
        }
        return low - BoardGeometry.level();
    }

    /** The ground a DISTANT skirt hangs from (#distantSkirts), scatter cover too; not rocks, dressing, dug ground. */
    private static final Set<Finish> SKIRTED = EnumSet.of(Finish.TOP, Finish.RIM, Finish.CAP, Finish.BANK, Finish.BED,
          Finish.SHORE, Finish.ICE);

    /**
     * A DISTANT hex's skirts where a far hex may meet it (#farWalls): on its edges to the next chunk and, where it
     * keeps DISTANT (#keepsDistant), to the hexes beside it that do not. Each hangs from its ground's outline (the
     * edges of one ground face) within a metre of the edge, so also where a corner's round draws the ground back from
     * it, a hair inside, to #skirtLow, facing out: below the ground where the next hex meets it as today. Drawn, not
     * picked: nothing above the ground reaches it.
     */
    Map<Side, List<Face>> distantSkirts(BoardScene scene) {
        if (tile.bare()) { scene = this.scene; }
        Map<Side, List<Face>> result = new LinkedHashMap<>();
        if (lod != TerrainLod.DISTANT || columns || tile.backdrop().present()) { return result; }
        boolean kept = keepsDistant(scene, tile);
        float reach = BoardRelief.metres(1);
        Map<Outline, Integer> uses = new HashMap<>();
        for (Face face : faces) {
            if (!SKIRTED.contains(face.finish())) { continue; }
            Vector3[] v = { face.a(), face.b(), face.c() };
            for (int k = 0; k < 3; k++) { uses.merge(Outline.of(v[k], v[(k + 1) % 3]), 1, Integer::sum); }
        }
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(e)));
            if (next == null || next.backdrop().present() || next.ultraSublevel()) { continue; }
            boolean border = !TerrainLod.sameChunk(tile.coords(), next.coords());
            if (!border && (!kept || keepsDistant(scene, next))) { continue; }
            Vector3 a = corners[e], b = corners[(e + 1) % 6];
            // A hair inside, straight in from the edge: as long as the ground's outline on it.
            Vector3 in = new Vector3(center).sub(a).add(center).sub(b).scl(.5f);
            in.z = 0;
            in.nor().scl(BoardRelief.metres(.1f));
            for (var outline : uses.entrySet()) {
                Vector3 u = outline.getKey().a(), w = outline.getKey().b();
                if (outline.getValue() != 1) { continue; }
                if (edgeDistance(u, a, b) > reach || edgeDistance(w, a, b) > reach) { continue; }
                if (along(a, b, u) > along(a, b, w)) {
                    Vector3 swap = u;
                    u = w;
                    w = swap;
                }
                Vector3 hu = new Vector3(u).add(in), hw = new Vector3(w).add(in);
                float low = skirtLow(scene, e, Math.min(u.z, w.z));
                Side side = new Side(hu, hw, low, low, e);
                result.put(side, relief.straightWall(side));
            }
        }
        return result;
    }

    /** A ground face's edge, its ends in one order whichever face it was read from (#distantSkirts). */
    private record Outline(Vector3 a, Vector3 b) {
        static Outline of(Vector3 u, Vector3 w) {
            boolean first = u.x < w.x || u.x == w.x && (u.y < w.y || u.y == w.y && u.z <= w.z);
            return first ? new Outline(u, w) : new Outline(w, u);
        }
    }

    /**
     * A cliff's submerged foot may lean toward the inset bed. Water meets that face at the surface height, not
     * vertically above the bed's edge. Move only the outer ring: the bed and the stream's rounded interior stay put.
     */
    private void meetWetCliffs() {
        if (waterFaces.isEmpty() || tile.frozen()) { return; }
        float base = tile.elevation() * BoardGeometry.level();
        boolean adjusted = false;
        for (int edge = 0; edge < 6; edge++) {
            if (!relief.wetCliff(edge)) { continue; }
            adjusted = true;
            final int cliffEdge = edge;
            List<Face> wall = faces.stream().filter(f -> f.finish() == Finish.WALL && f.landEdge() == cliffEdge).toList();
            Map<Float, List<ContactSegment>> sections = new LinkedHashMap<>();
            Vector3 toward = BoardGeometry.center(neighbor(scene, edge).coords(), 0)
                  .sub(BoardGeometry.center(tile.coords(), 0)).nor();
            // Keep the shared mouth endpoints and the bank joins exactly where the neighbouring hex puts them.
            for (int i = 1; i < SHORE_SEGMENTS; i++) {
                Vector3 point = waterline[edge * SHORE_SEGMENTS + i];
                float height = point.z;
                if (point.z >= base) {
                    point.set(relief.wetCliffContact(edge, i / (float) SHORE_SEGMENTS, point.z));
                } else {
                    point.set(contactPoint(point, toward, sections.computeIfAbsent(height, z -> contactSection(wall, z))));
                }
                point.z = height;
            }
            refineCliffContact(edge, wall, base, sections);
        }
        if (adjusted && !gradedWater) {
            // A flat pool's old ears can cross its widened contour at a cliff/bank corner.
            List<Vector3> contour = new ArrayList<>();
            for (int edge = 0; edge < 6; edge++) {
                List<Vector3> points = waterBoundary(edge);
                // A falling lip keeps its pulled-back water vertices.
                for (int i = 0; i < points.size() - 1; i++) {
                    contour.add(waterContacts.containsKey(edge) ? points.get(i) : water.get(edge * SHORE_SEGMENTS + i));
                }
            }
            waterFaces.clear();
            polygon(contour.toArray(Vector3[]::new), Finish.TOP, waterFaces);
        }
        if (adjusted && gradedWater) {
            // Carry the contact sheet a short distance inside the rock. The cliff hides this overlap; its
            // undercuts then contain water too, instead of exposing an air gap behind the surface's outline.
            for (int edge = 0; edge < 6; edge++) {
                if (!relief.wetCliff(edge)) { continue; }
                // A fitted quay has no undercut. An overlap would put the dry side of its
                // waterline inside the pool and reverse the bank gradient on a descent.
                BoardScene.Tile next = neighbor(scene, edge);
                if (!next.liquid().present() && next.surface() == BoardScene.Surface.CONCRETE) { continue; }
                Vector3 into = BoardGeometry.center(next.coords(), 0)
                      .sub(BoardGeometry.center(tile.coords(), 0)).nor().scl(BoardRelief.metres(2));
                List<Vector3> boundary = waterBoundary(edge);
                for (int i = 0; i + 1 < boundary.size(); i++) {
                    Vector3 a = boundary.get(i), b = boundary.get(i + 1);
                    if (Math.max(a.z, b.z) <= base) { continue; }
                    if ((b.x - a.x) * into.y - (b.y - a.y) * into.x >= 0) { continue; }
                    Vector3 outerA = new Vector3(a).add(into), outerB = new Vector3(b).add(into);
                    cliffWater.add(new Face(b, a, outerA, Finish.TOP));
                    cliffWater.add(new Face(b, outerA, outerB, Finish.TOP));
                }
            }
            waterFaces.addAll(cliffWater);
        }
    }

    /** The drawn outline of one edge, including both ends; mouths retain their shared construction samples. */
    /** Whether this hex's waterline from a to b along an edge is a bank: no mouth, nor the open stretch of a separated side. */
    boolean bankAlong(int edge, Vector3 a, Vector3 b) {
        return !mouth(edge) && (relief.stripLand(a.x, a.y) > 0 || relief.stripLand(b.x, b.y) > 0);
    }

    List<Vector3> waterBoundary(int edge) {
        return waterBoundary(edge, false);
    }

    /** The surface field travels over the actual bowed lip. Bank and bed construction use the shared seam. */
    List<Vector3> waterBoundary(int edge, boolean includeCrest) {
        List<Vector3> contact = waterContacts.get(edge);
        if (contact != null) { return contact; }
        var line = includeCrest && crests[edge] != null ? crestLine : waterline;
        List<Vector3> points = new ArrayList<>(SHORE_SEGMENTS + 1);
        for (int i = 0; i <= SHORE_SEGMENTS; i++) { points.add(line[(edge * SHORE_SEGMENTS + i) % line.length]); }
        return points;
    }

    /** Preserve the bends across a wall quad's diagonal, especially where its bed rises into a dry bank. */
    private void refineCliffContact(int edge, List<Face> wall, float base, Map<Float, List<ContactSegment>> sections) {
        List<Vector3> points = waterBoundary(edge), refined = new ArrayList<>();
        for (int i = 0; i < points.size() - 1; i++) {
            Vector3 a = points.get(i), b = points.get(i + 1);
            List<Vector3> path = Math.abs(a.z - b.z) < .0001f && a.z < base
                  ? contactPath(a, b, sections.computeIfAbsent(a.z, z -> contactSection(wall, z))) : List.of(a, b);
            refined.addAll(path.subList(0, path.size() - 1));
            if (gradedWater && path.size() > 2) {
                // Replace just the outer triangle; the remaining rings retain the stream's bulge.
                for (int f = 0, count = waterFaces.size(); f < count; f++) {
                    Face face = waterFaces.get(f);
                    if (face.a() != a || face.b() != b) { continue; }
                    waterFaces.remove(f);
                    for (int k = 0; k < path.size() - 1; k++) {
                        waterFaces.add(new Face(path.get(k), path.get(k + 1), face.c(), Finish.TOP));
                    }
                    break;
                }
            }
        }
        refined.add(points.getLast());
        waterContacts.put(edge, refined);
    }

    private record ContactSegment(Vector3 a, Vector3 b) { }

    /** Nearest wall contact along a horizontal line; all scratch data belongs to this surface's build. */
    private static Vector3 contactPoint(Vector3 point, Vector3 toward, List<ContactSegment> section) {
        Vector3 contact = new Vector3(point);
        float nearest = Float.POSITIVE_INFINITY;
        for (ContactSegment segment : section) {
            Vector3 a = segment.a(), b = segment.b();
            float cross = toward.x * (b.y - a.y) - toward.y * (b.x - a.x);
            if (Math.abs(cross) < .000001f) { continue; }
            float t = ((a.x - point.x) * toward.y - (a.y - point.y) * toward.x) / cross;
            if (t < 0 || t > 1) { continue; }
            Vector3 hit = new Vector3(a).lerp(b, t);
            if (hit.dst2(point) < nearest) {
                nearest = hit.dst2(point);
                contact.set(hit);
            }
        }
        return contact;
    }

    /** Horizontal sections through the actual submerged wall triangles, without assuming planar quads. */
    private static List<ContactSegment> contactSection(List<Face> wall, float z) {
        List<ContactSegment> result = new ArrayList<>();
        for (Face face : wall) {
            Vector3[] corners = { face.a(), face.b(), face.c() };
            Vector3 first = null;
            for (int i = 0; i < 3; i++) {
                Vector3 a = corners[i], b = corners[(i + 1) % 3];
                if ((a.z <= z) == (b.z <= z)) { continue; }
                Vector3 p = new Vector3(a).lerp(b, (z - a.z) / (b.z - a.z));
                p.z = z;
                if (first == null) { first = p; }
                else if (first.dst2(p) > .000001f) { result.add(new ContactSegment(first, p)); }
            }
        }
        return result;
    }

    /** Walk either way along a connected section, starting and ending inside a segment when necessary. */
    private static List<Vector3> contactPath(Vector3 a, Vector3 b, List<ContactSegment> section) {
        for (int first = 0; first < section.size(); first++) {
            ContactSegment start = section.get(first);
            if (!onContact(a, start.a, start.b)) { continue; }
            for (Vector3 end : List.of(start.a, start.b)) {
                List<Vector3> path = new ArrayList<>(List.of(a));
                Vector3 from = a, to = end;
                int previous = first;
                for (int step = 0; step <= section.size(); step++) {
                    if (onContact(b, from, to)) {
                        if (path.size() > 1 && path.getLast().epsilonEquals(b, .002f)) { path.set(path.size() - 1, b); }
                        else { path.add(b); }
                        return path;
                    }
                    if (!path.getLast().epsilonEquals(to, .002f)) { path.add(to); }
                    int next = -1;
                    for (int k = 0; k < section.size(); k++) {
                        if (k == previous) { continue; }
                        ContactSegment candidate = section.get(k);
                        if (to.epsilonEquals(candidate.a, .002f) || to.epsilonEquals(candidate.b, .002f)) {
                            next = k;
                            break;
                        }
                    }
                    if (next < 0) { break; }
                    from = to;
                    ContactSegment candidate = section.get(next);
                    to = from.epsilonEquals(candidate.a, .002f) ? candidate.b : candidate.a;
                    previous = next;
                }
            }
        }
        return List.of(a, b);
    }

    private static boolean onContact(Vector3 p, Vector3 a, Vector3 b) {
        float dx = b.x - a.x, dy = b.y - a.y;
        float t = BoardRelief.segmentFraction(p.x - a.x, p.y - a.y, dx, dy);
        return square(p.x - a.x - t * dx) + square(p.y - a.y - t * dy) < .000004f;
    }

    /**
     * The level at which a road meets its edge in this direction: a connected bridge deck's approach height, else the
     * carriageway's grade ({@link BoardRoadGrade#edgeLevel}).
     */
    static float roadEdgeElevation(BoardScene.Tile tile, BoardScene.Tile neighbor, int direction) {
        if (neighbor == null || tile.ultraSublevel() || neighbor.ultraSublevel()) { return BoardRoadGrade.ground(tile); }
        var bridge = connectingBridge(tile, neighbor, direction);
        if (bridge == null) { return BoardRoadGrade.edgeLevel(tile, neighbor, direction); }
        // A raised bridge owns its solid approach, leaving the bank and its shoreline intact underneath.
        if (BoardBridge.deckLevel(neighbor, bridge) > BoardRoadGrade.ground(tile)) { return BoardRoadGrade.ground(tile); }
        return BoardBridge.edgeElevation(neighbor, tile, (direction + 3) % 6);
    }

    /** Presentation only: a road end can meet unpaved ground across at most two levels. */
    static boolean hasRoadApproach(BoardScene.Tile tile, BoardScene.Tile neighbor, int direction) {
        if (neighbor == null || tile.ultraSublevel() || neighbor.ultraSublevel()
              || !BoardRoad.groundShown(tile) || !BoardRoad.groundShown(neighbor)) {
            return false;
        }
        boolean exit = (tile.approachExits() & (1 << direction)) != 0;
        int reverse = (direction + 3) % 6;
        boolean continuation = (neighbor.approachExits() & (1 << reverse)) != 0;
        // A bridge approach changes only the road hex, leaving the ground beneath the deck intact.
        if (connectingBridge(tile, neighbor, direction) != null
              || connectingBridge(neighbor, tile, reverse) != null) {
            return false;
        }
        return HexTile.roadApproach(exit, continuation, Math.abs(tile.floor() - neighbor.floor()));
    }

    static BoardScene.Feature connectingBridge(BoardScene.Tile road, BoardScene.Tile bridge, int direction) {
        if (!BoardRoad.groundShown(road) || (road.wayExits() & (1 << direction)) == 0) {
            return null;
        }
        int reverse = (direction + 3) % 6;
        boolean continuation = !bridge.liquid().present() && (bridge.wayExits() & (1 << reverse)) != 0;
        // A level deck wins over a sloped ground road; a sloped deck is the last connected-road fallback.
        return bridge.features().stream().filter(feature -> feature.asset().equals("bridge")
              && HexTile.bridgeApproach(road.floor(), bridge.elevation(), bridge.elevation() + feature.elevation(),
                    continuation)
              && (feature.connections() & (1 << reverse)) != 0).findFirst().orElse(null);
    }

    private void river(BoardScene scene) {
        float[] shore = new float[6];
        float[] lip = new float[6];
        // Levels the land beside each bank rises above this hex; none at a mouth or the board's edge.
        float[] rise = new float[6];
        // Mouths a fall pours in over: the pool below opens wide and deep round its foot.
        boolean[] plunge = new boolean[6];
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile neighbor = neighbor(scene, edge);
            boolean bank = neighbor != null && !form.joins(neighbor, BoardGeometry.edgeDirection(edge));
            // A bank; where a slope beside it reaches into the hex, only a wet margin where the water meets it. A slope
            // up from the water runs on under it to the bed.
            shore[edge] = !bank ? 0 : least(edge);
            rise[edge] = shore[edge] > 0 ? neighbor.elevation() - form.elevation() : 0;
            if (shore[edge] == 0) {
                openMouths |= 1 << edge;
                // A fall owns the last stretch of its mouth: the water stops short so the sheet can curve down. Water
                // that runs on into the board's edge is cut off there with the board.
                if (neighbor != null && form.elevation() > neighbor.elevation() && !waterSlope(form, neighbor)) {
                    lip[edge] = fallLip(BoardGeometry.surfaceZ(form), BoardGeometry.surfaceZ(neighbor));
                }
                plunge[edge] = receivesFall(neighbor);
            }
        }
        canal = !columns && relief.canalHex();
        deckCuts = canal ? rampCuts(scene) : List.of();
        waterline = shoreline(scene, shore, rise, plunge, BoardGeometry.waterZ(form));
        gradeWaterline(scene, shore);
        for (int edge = 0; edge < 6; edge++) {
            if (lip[edge] > 0) {
                joinA[edge] = join(scene, shore, lip, edge, (edge + 5) % 6);
                joinB[edge] = join(scene, shore, lip, edge, (edge + 1) % 6);
            }
        }
        // The pool reaches out to the crests its falls pour over, which curve round the corners the falls share.
        crestLine = waterline.clone();
        for (int edge = 0; edge < 6; edge++) {
            if (lip[edge] > 0) {
                crests[edge] = crest(waterline, lip, edge);
                for (int i = 0; i <= SHORE_SEGMENTS; i++) {
                    crestLine[(edge * SHORE_SEGMENTS + i) % crestLine.length] =
                          crests[edge].point(i / (float) SHORE_SEGMENTS);
                }
            }
        }
        Vector3[] surface = pulledBack(crestLine, lip);
        basin(scene, waterline, crestLine, surface, shore, rise, plunge);
        for (int edge = 0; edge < 6; edge++) {
            if (shore[edge] == 0) {
                continue; // An open river mouth has no bank or wall across it.
            }
            for (int segment = 0; segment < SHORE_SEGMENTS; segment++) {
                int index = edge * SHORE_SEGMENTS + segment;
                int next = (index + 1) % waterline.length;
                Vector3 a = new Vector3(shoreCorners[edge]).lerp(shoreCorners[(edge + 1) % 6],
                      segment / (float) SHORE_SEGMENTS);
                Vector3 b = new Vector3(shoreCorners[edge]).lerp(shoreCorners[(edge + 1) % 6],
                      (segment + 1f) / SHORE_SEGMENTS);
                Vector3 lipA = shoreLip(bedOutline[index], a, index);
                Vector3 lipB = shoreLip(bedOutline[next], b, next);
                quad(a, b, lipB, lipA, Finish.TOP, edge);
                quad(lipA, lipB, bedOutline[next], bedOutline[index], Finish.SHORE, edge);
            }
        }
        // The entire channel, from the banks to the floor, survives drainage. No sheet, cuts or falls do.
        if (tile.bare()) { return; }
        outline.addAll(List.of(waterline));
        if (tile.frozen()) {
            freeze(scene, shore, surface, plunge);
        } else {
            // The water recedes from each crest; the sheet's lip curves back down over it.
            water.addAll(List.of(surface));
            if (!tile.liquid().molten()) {
                if (gradedWater) { slopingSurface(surface, waterFaces, Finish.TOP); }
                else { polygon(surface, Finish.TOP, waterFaces); }
            }
        }
        // Frozen falls retain the same crest, cliff and ownership as liquid falls; their renderer supplies solid ice.
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile other = neighbor(scene, edge);
            if (crests[edge] != null) {
                float bottom = BoardGeometry.surfaceZ(other);
                waterfalls.add(new Side(new Vector3(crests[edge].a()), new Vector3(crests[edge].b()), bottom,
                      bottom, edge));
            } else if (other == null && !tile.frozen()) {
                cut(edge);
            }
        }
    }

    /** Tile pixels a lake slab reaches below open water; its freeboard is the pixel between the water and its level. */
    private static final float ICE_DRAFT = 1.5f;
    /** Tile pixels a frozen edge breaks out over open water at most. */
    private static final float ICE_MARGIN = 6;
    /** Tile pixels a slab breaks off short of an ice-free shore at most, opening a lead along it. */
    private static final float ICE_LEAD = 4;

    float iceBottom() {
        return BoardGeometry.waterZ(tile) - ICE_DRAFT * BoardGeometry.hexScale();
    }

    private boolean frozenBank(BoardScene scene, float[] shore, int edge) {
        if (shore[edge] <= 0 || relief.wetCliff(edge)) { return false; }
        var land = neighbor(scene, edge);
        return land != null && land.frozen() && !land.liquid().present() && land.elevation() == tile.elevation();
    }

    /**
     * A frozen lake's slab. Its top is the level units stand on, one pixel of freeboard above open water. It runs on
     * through mouths into frozen neighbours at its level and up banks into frozen land. Toward open water it breaks
     * out raggedly over the neighbour's water; along an ice-free shore it breaks off short of the waterline, leaving
     * a lead with rubble. It shows its thickness wherever it ends. All of that is drawn only: support and picking
     * keep the waterline.
     */
    private void freeze(BoardScene scene, float[] shore, Vector3[] surface, boolean[] plunge) {
        float scale = BoardGeometry.hexScale(), top = BoardGeometry.surfaceZ(tile), water = BoardGeometry.waterZ(tile);
        float bottom = iceBottom();
        int cuts = TerrainEdits.boundary(scene, tile.coords()) ? boardEdges(scene, tile) : 0;
        int n = waterline.length;
        float area = 0;
        for (int i = 0; i < n; i++) {
            Vector3 next = waterline[(i + 1) % n];
            area += waterline[i].x * next.y - next.x * waterline[i].y;
        }
        // Outward is to the right of the contour's direction when it runs counter-clockwise.
        float outward = Math.signum(area);
        if (gradedWater) {
            // A stream freezes in place. Only an actual cliff pulls the drawn rim back from the support.
            Vector3[] rim = slopingSurface(surface, iceSlab, Finish.ICE);
            if (Arrays.equals(surface, waterline)) { faces.addAll(iceSlab); }
            else { slopingSurface(waterline, faces, Finish.ICE); }
            for (int edge = 0; edge < 6; edge++) {
                if ((cuts & 1 << edge) != 0) { iceCut(edge, rim, outward); continue; }
                if (shore[edge] == 0 || frozenBank(scene, shore, edge)) { continue; }
                for (int j = 0; j < SHORE_SEGMENTS; j++) {
                    int i = edge * SHORE_SEGMENTS + j;
                    iceSkirt(iceBroken, rim[i], rim[(i + 1) % n], rim[i].z - (top - bottom), outward);
                }
            }
            return;
        }
        Vector3[] slab = new Vector3[n];
        for (int i = 0; i < n; i++) { slab[i] = new Vector3(waterline[i].x, waterline[i].y, top); }
        boolean[] ragged = new boolean[6], continuous = new boolean[6], iced = new boolean[6], broken = new boolean[6];
        List<Vector3[]> impact = new ArrayList<>();
        boolean[] impacted = new boolean[6];
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile other = neighbor(scene, edge);
            boolean level = shore[edge] == 0 && other != null && other.elevation() == tile.elevation();
            continuous[edge] = level && other.frozen();
            ragged[edge] = level && !other.frozen();
            // Frozen land's ice runs down the bank to the slab; a cut edge there would split the sheet.
            iced[edge] = frozenBank(scene, shore, edge);
            // In vacuum ice reaches the bank. There is no strip of open water or drifting slush along it.
            broken[edge] = !tile.vacuumIce()
                  && other != null && crests[edge] == null && !plunge[edge]
                  && !continuous[edge] && !ragged[edge] && !iced[edge];
            if (plunge[edge] && !other.frozen() && !other.liquid().molten()) {
                // Reuse the actual crest and completed sheet, including joined corners and stream bulges.
                // The open source needs only its existing river layout, not detailed cliff/ground meshes.
                BoardSurface upper = new BoardSurface(scene, other, false, lod);
                for (Side fall : upper.waterfalls) {
                    if (!other.coords().translated(BoardGeometry.edgeDirection(fall.edge())).equals(tile.coords())) { continue; }
                    Vector3[][] grid = GpuWaterfall.grid(upper, fall);
                    Vector3[] landing = new Vector3[grid.length];
                    for (int column = 0; column < grid.length; column++) { landing[column] = grid[column][grid[column].length - 1]; }
                    impact.add(landing);
                    impacted[edge] = true;
                }
            }
        }
        // Support: the waterline, straight edges by their corners alone.
        List<Vector3> support = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (turns(slab[(i + n - 1) % n], slab[i], slab[(i + 1) % n])) { support.add(slab[i]); }
        }
        polygon(support.toArray(Vector3[]::new), Finish.ICE, faces);
        // The drawn slab ends where the frozen curtain starts. Its logical support remains the original waterline.
        for (int i = 0; i < n; i++) { slab[i] = new Vector3(surface[i].x, surface[i].y, top); }
        // Drawn: the waterline's samples, which the ragged margins share, and twice as many along broken shores.
        List<Vector3> base = new ArrayList<>();
        List<Integer> edges = new ArrayList<>();
        List<Boolean> onShore = new ArrayList<>();
        int[] samples = new int[n];
        for (int i = 0; i < n; i++) {
            int edge = i / SHORE_SEGMENTS;
            samples[i] = base.size();
            base.add(slab[i]);
            edges.add(edge);
            onShore.add(broken[edge] && (i % SHORE_SEGMENTS != 0 || broken[(edge + 5) % 6]));
            if (broken[edge] || impacted[edge]) {
                base.add(new Vector3(slab[i]).lerp(slab[(i + 1) % n], .5f));
                edges.add(edge);
                onShore.add(broken[edge]);
            }
        }
        int m = base.size();
        float[] recess = shoreBreak(onShore, scale);
        Vector3[] drawn = new Vector3[m];
        boolean[] opened = new boolean[m];
        for (int k = 0; k < m; k++) {
            Vector3 before = base.get((k + m - 1) % m), after = base.get((k + 1) % m);
            Vector3 inward = new Vector3(before.y - after.y, after.x - before.x, 0).nor().scl(outward);
            drawn[k] = recess[k] == 0 ? base.get(k) : new Vector3(base.get(k)).mulAdd(inward, recess[k]);
            Vector3 cleared = clearIceImpact(drawn[k], impact);
            opened[k] = cleared != drawn[k];
            drawn[k] = cleared;
        }
        List<Vector3> outline = new ArrayList<>();
        for (int k = 0; k < m; k++) {
            if (ragged[edges.get(k)] || recess[k] > 0 || opened[k]
                  || turns(drawn[(k + m - 1) % m], drawn[k], drawn[(k + 1) % m])) {
                outline.add(drawn[k]);
            }
        }
        if (impact.isEmpty()) { polygon(outline.toArray(Vector3[]::new), Finish.ICE, iceSlab); }
        else {
            // A narrow impact can cross a pre-existing ragged shore corner. Normalize that contour with the
            // shared area tessellator; simple ear clipping can otherwise bridge across the whole opening.
            Path2D.Float boundary = new Path2D.Float();
            for (int i = 0; i < outline.size(); i++) {
                Vector3 p = outline.get(i);
                if (i == 0) { boundary.moveTo(p.x, p.y); } else { boundary.lineTo(p.x, p.y); }
            }
            boundary.closePath();
            for (var triangle : BoardTacticalGeometry.flat(boundary, -1)) {
                triangle.a().z = triangle.b().z = triangle.c().z = top;
                iceFace(iceSlab, triangle.a(), triangle.b(), triangle.c(), Vector3.Z);
            }
        }
        Random random = new Random(tile.coords().getX() * 0x9E3779B97F4A7C15L ^ tile.coords().getY() * 0xC2B2AE3D27D4EB4FL);
        for (int k = 0; k < m; k++) {
            int edge = edges.get(k), next = (k + 1) % m;
            boolean pocket = opened[k] || opened[next];
            if (!pocket && (continuous[edge] || iced[edge] || ragged[edge] || crests[edge] != null || plunge[edge])) { continue; }
            if ((cuts & 1 << edge) == 0) { iceSkirt(iceBroken, drawn[k], drawn[next], bottom, outward); }
            if (pocket || recess[k] > 0 || recess[next] > 0) {
                Vector3 a = new Vector3(drawn[k].x, drawn[k].y, water), b = new Vector3(drawn[next].x, drawn[next].y, water);
                Vector3 c = new Vector3(base.get(next).x, base.get(next).y, water);
                Vector3 d = new Vector3(base.get(k).x, base.get(k).y, water);
                List<Face> opening = pocket ? waterFaces : iceLeads;
                iceFace(opening, a, b, c, Vector3.Z);
                iceFace(opening, a, c, d, Vector3.Z);
            }
            // Thin splinters sit low in the water. Vary their distance from shore, so the
            // rubble does not trace a dotted line along the middle of the lead.
            if (!pocket && recess[k] > 2 * scale && random.nextFloat() < .27f) {
                float across = .19f + .62f * random.nextFloat();
                var centre = new Vector3(drawn[k]).lerp(base.get(k), across);
                float radius = Math.min(across, 1 - across) * recess[k] * (.43f + .55f * random.nextFloat());
                piece(centre, radius, water + .12f * radius, water - .7f * radius, true, random);
            }
        }
        for (int i = 0; i < n; i++) { slab[i] = drawn[samples[i]]; }
        for (int edge = 0; edge < 6; edge++) {
            if ((cuts & 1 << edge) != 0) { iceCut(edge, slab, outward); }
            if (!ragged[edge]) { continue; }
            int first = edge * SHORE_SEGMENTS;
            Vector3 start = slab[first], end = slab[(first + SHORE_SEGMENTS) % n];
            Vector3 out = new Vector3(end.y - start.y, start.x - end.x, 0).nor().scl(outward);
            Vector3 opening = cornerBreak(scene, edge, edge, ragged, continuous);
            Vector3 closing = cornerBreak(scene, edge, edge + 1, ragged, continuous);
            // A fracture line: straight runs between irregular breaks.
            Random front = new Random(Float.floatToIntBits(start.x + end.x) * 0x9E3779B97F4A7C15L
                  ^ Float.floatToIntBits(start.y + end.y));
            int breaks = 7;
            float[] at = new float[breaks + 1], reach = new float[breaks + 1];
            for (int k = 0; k <= breaks; k++) {
                at[k] = k == 0 || k == breaks ? k / (float) breaks : (k + (front.nextFloat() - .5f) * .7f) / breaks;
                reach[k] = ICE_MARGIN * scale * (.2f + .8f * front.nextFloat());
            }
            // Two margin samples per waterline sample carry the breaks. Near each corner the line eases into the
            // point it shares with the front beyond that corner, or into the corner itself where the front ends.
            Vector3[] margin = new Vector3[2 * SHORE_SEGMENTS + 1];
            for (int j = 0, k = 0; j < margin.length; j++) {
                float t = j / (float) (margin.length - 1);
                Vector3 point = j % 2 == 0 ? slab[(first + j / 2) % n]
                      : new Vector3(slab[(first + j / 2) % n]).lerp(slab[(first + j / 2 + 1) % n], .5f);
                while (k < breaks - 1 && at[k + 1] < t) { k++; }
                float along = Math.clamp((t - at[k]) / Math.max(at[k + 1] - at[k], 1e-4f), 0, 1);
                float from = 1 - smooth(t / .3f), to = 1 - smooth((1 - t) / .3f);
                margin[j] = new Vector3(point).mulAdd(out, BoardRelief.lerp(reach[k], reach[k + 1], along) * (1 - from - to))
                      .mulAdd(opening, from).mulAdd(closing, to);
                margin[j] = clearIceImpact(margin[j], impact);
            }
            for (int i = 0; i < SHORE_SEGMENTS; i++) {
                Vector3 a = slab[(first + i) % n], b = slab[(first + i + 1) % n];
                iceFace(iceBroken, a, margin[2 * i], margin[2 * i + 1], Vector3.Z);
                iceFace(iceBroken, a, margin[2 * i + 1], b, Vector3.Z);
                iceFace(iceBroken, b, margin[2 * i + 1], margin[2 * i + 2], Vector3.Z);
            }
            for (int j = 0; j + 1 < margin.length; j++) { iceSkirt(iceBroken, margin[j], margin[j + 1], bottom, outward); }
            // Leave the broken-open mouth clear rather than putting decorative floes back under its fall.
            if (!opened[samples[first]] && !opened[samples[(first + SHORE_SEGMENTS) % n]]) { floes(margin, out, front); }
        }
    }

    /** Keep the ordered ice boundary just beyond the actual landing, with less than one tile pixel of clearance. */
    private Vector3 clearIceImpact(Vector3 point, List<Vector3[]> impact) {
        float dx = center.x - point.x, dy = center.y - point.y;
        float length = (float) Math.hypot(dx, dy), fraction = 0, scale = BoardGeometry.hexScale();
        if (length <= .0001f) { return point; }
        float buffer = scale * (.5f + .3f * BoardRelief.noise(point.x / (5 * scale), point.y / (5 * scale)));
        for (Vector3[] landing : impact) {
            for (int index = 0; index + 1 < landing.length; index++) {
                Vector3 a = landing[index], b = landing[index + 1];
                float sx = b.x - a.x, sy = b.y - a.y, cross = dx * sy - dy * sx;
                if (Math.abs(cross) <= .000001f) { continue; }
                float ax = a.x - point.x, ay = a.y - point.y;
                float along = (ax * dy - ay * dx) / cross;
                float inward = (ax * sy - ay * sx) / cross;
                // Close the narrow opening around the finite sheet ends too; otherwise the next untouched
                // contour sample cuts a diagonal wedge back across the endpoint.
                float cap = scale / (float) Math.hypot(sx, sy);
                if (along >= (index == 0 ? -cap : 0) && along <= (index + 2 == landing.length ? 1 + cap : 1)
                      && inward > 0 && inward < 1) {
                    fraction = Math.max(fraction, Math.min(1, inward + buffer / length));
                }
            }
        }
        return fraction == 0 ? point : new Vector3(point).lerp(new Vector3(center.x, center.y, point.z), fraction);
    }

    private static boolean turns(Vector3 a, Vector3 b, Vector3 c) { return turns(a.x, a.y, b.x, b.y, c.x, c.y); }

    /** Whether a run turns at b, beyond the hair by which rounding bends samples of one straight edge. */
    static boolean turns(float ax, float ay, float bx, float by, float cx, float cy) {
        float turn = (bx - ax) * (cy - by) - (by - ay) * (cx - bx);
        return Math.abs(turn) > 1e-4f * (float) Math.hypot(bx - ax, by - ay) * (float) Math.hypot(cx - bx, cy - by);
    }

    /**
     * How far the slab breaks off short of each drawn point on an ice-free shore: straight runs between irregular
     * breaks, easing onto the waterline over three points wherever the shore meets another kind of edge.
     */
    private float[] shoreBreak(List<Boolean> onShore, float scale) {
        int m = onShore.size();
        Random random = new Random(tile.coords().getX() * 0xC2B2AE3D27D4EB4FL ^ tile.coords().getY() * 0x165667B19E3779F9L);
        float[] knots = new float[m], recess = new float[m];
        for (int k = 0; k < m; k++) { knots[k] = ICE_LEAD * scale * (.1f + .9f * random.nextFloat()); }
        // Points along the ring to the nearest point off the shore, both ways round.
        int[] away = new int[m];
        Arrays.fill(away, m);
        for (int pass = 0; pass < 2; pass++) {
            for (int step = 0; step < 2 * m; step++) {
                int k = pass == 0 ? step % m : (2 * m - 1 - step) % m;
                int previous = pass == 0 ? (k + m - 1) % m : (k + 1) % m;
                away[k] = onShore.get(k) ? Math.min(away[k], away[previous] + 1) : 0;
            }
        }
        for (int k = 0; k < m; k++) {
            if (!onShore.get(k)) { continue; }
            int from = k - k % 3, span = Math.min(3, m - from);
            recess[k] = BoardRelief.lerp(knots[from], knots[(from + span) % m], (k - from) / (float) span)
                  * Math.min(1, away[k] / 3f);
        }
        return recess;
    }

    /**
     * A few broken floes drifting just off a ragged front, riding lower than the slab. They keep to the middle of the
     * edge, clear of the corners where the fronts of other slabs break out.
     */
    private void floes(Vector3[] margin, Vector3 out, Random random) {
        float scale = BoardGeometry.hexScale(), water = BoardGeometry.waterZ(tile);
        List<Vector3> centres = new ArrayList<>();
        List<Float> radii = new ArrayList<>();
        int count = 1 + random.nextInt(4);
        for (int f = 0; f < count; f++) {
            float along = (.2f + .6f * random.nextFloat()) * (margin.length - 1);
            float size = random.nextFloat();
            float radius = (1.2f + 4.5f * size * size) * scale;
            float gap = (1 + 7 * random.nextFloat()) * scale;
            int j = (int) along;
            Vector3 centre = new Vector3(margin[j]).lerp(margin[j + 1], along - j).mulAdd(out, gap + radius);
            boolean clear = true;
            for (int k = 0; clear && k < centres.size(); k++) {
                clear = Math.hypot(centres.get(k).x - centre.x, centres.get(k).y - centre.y) > radii.get(k) + radius + scale;
            }
            if (!clear) { continue; }
            centres.add(centre);
            radii.add(radius);
            piece(centre, radius, water + .5f * scale, water - scale, false, random);
        }
    }

    /** One broken piece of ice, an irregular polygon round centre with its own cut edge. */
    private void piece(Vector3 centre, float radius, float top, float bottom, boolean splinter, Random random) {
        int sides = (splinter ? 3 : 5) + random.nextInt(3);
        double turn = random.nextDouble() * 2 * Math.PI;
        Vector3[] ring = new Vector3[sides];
        for (int s = 0; s < sides; s++) {
            double angle = turn + (s + (random.nextDouble() - .5) * .5) * 2 * Math.PI / sides;
            float r = radius * (.7f + .3f * random.nextFloat());
            if (splinter && s % 2 == 1) { r *= .61f; }
            ring[s] = new Vector3(centre.x + (float) Math.cos(angle) * r, centre.y + (float) Math.sin(angle) * r, top);
        }
        Vector3 middle = new Vector3(centre.x, centre.y, top);
        for (int s = 0; s < sides; s++) {
            iceFace(iceBroken, middle, ring[s], ring[(s + 1) % sides], Vector3.Z);
            // The ring runs counter-clockwise, so each side faces out to the right of its direction.
            iceSkirt(iceBroken, ring[s], ring[(s + 1) % sides], bottom, 1);
        }
    }

    /**
     * Where a ragged front reaches a corner, the break every slab at that corner shares: out round this hex's own
     * corner where the front turns it, or on into the open water where the front continues along a frozen neighbour.
     * A front that ends at the corner stays on it.
     */
    private Vector3 cornerBreak(BoardScene scene, int edge, int corner, boolean[] ragged, boolean[] continuous) {
        int beside = corner == edge ? (edge + 5) % 6 : (edge + 1) % 6;
        Vector3 point = corners[corner % 6];
        Vector3 direction;
        if (ragged[beside]) {
            direction = new Vector3(point).sub(center);
        } else if (continuous[beside]) {
            direction = BoardGeometry.center(neighbor(scene, edge).coords(), 0).sub(point);
        } else {
            return new Vector3();
        }
        direction.z = 0;
        // Corners come from the shared lattice, so both slabs derive the same break from identical coordinates.
        long bits = Float.floatToIntBits(point.x) * 0x9E3779B97F4A7C15L ^ Float.floatToIntBits(point.y) * 0xC2B2AE3D27D4EB4FL;
        float shared = ((bits ^ bits >>> 31) & 0xFFFFFF) / (float) 0x1000000;
        return direction.nor().scl(ICE_MARGIN * BoardGeometry.hexScale() * (.3f + .7f * shared));
    }

    private static float smooth(float x) {
        float t = Math.clamp(x, 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** The ice's exposed edge below a to b, facing out of it. */
    private static void iceSkirt(List<Face> into, Vector3 a, Vector3 b, float bottom, float outward) {
        iceSkirt(into, a, b, new Vector3(a.x, a.y, bottom), new Vector3(b.x, b.y, bottom + (b.z - a.z)), outward);
    }

    /** At the board boundary the section through the lake reaches its actual bed, even under a sloping sheet. */
    private void iceCut(int edge, Vector3[] rim, float outward) {
        for (int j = 0; j < SHORE_SEGMENTS; j++) {
            int a = edge * SHORE_SEGMENTS + j, b = (a + 1) % rim.length;
            iceSkirt(iceBroken, rim[a], rim[b], bedOutline[a], bedOutline[b], outward);
        }
    }

    private static void iceSkirt(List<Face> into, Vector3 a, Vector3 b, Vector3 lowA, Vector3 lowB, float outward) {
        Vector3 facing = new Vector3(b.y - a.y, a.x - b.x, 0).scl(outward);
        iceFace(into, a, b, lowB, facing);
        iceFace(into, a, lowB, lowA, facing);
    }

    private static void iceFace(List<Face> into, Vector3 a, Vector3 b, Vector3 c, Vector3 facing) {
        Vector3 normal = new Vector3(b).sub(a).crs(new Vector3(c).sub(a));
        if (normal.len2() <= 0.000001f) { return; }
        into.add(normal.dot(facing) >= 0 ? new Face(a, b, c, Finish.ICE) : new Face(a, c, b, Finish.ICE));
    }

    /** Vacuum freezes the river in place. Authored ice shelves keep their level and impact pockets. */
    static boolean followsGrade(BoardScene.Tile tile) {
        return !tile.frozen() || tile.vacuumIce();
    }

    /** Connected liquid steps, including lava, use surface levels, never the depths of their beds. */
    static boolean waterSlope(BoardScene.Tile a, BoardScene.Tile b) {
        return a != null && b != null && followsGrade(a) && followsGrade(b)
              && a.liquid().present() && a.joins(b)
              && Math.abs(a.elevation() - b.elevation()) <= 2;
    }

    private boolean receivesFall(BoardScene.Tile neighbor) {
        return neighbor != null && neighbor.elevation() > form.elevation() && !waterSlope(form, neighbor);
    }

    /** Distance in hex widths to the cliff behind a lava fall, local to the receiving pool.
     * Its straight wall gives an exact linear distance across the pool's triangles. */
    float lavaWallDistance(Vector3 point) {
        float distance = BoardGeometry.width();
        for (int edge = 0; edge < 6; edge++) {
            if (mouth(edge) && receivesFall(neighbor(scene, edge))) {
                distance = Math.min(distance, edgeDistance(point, edge));
            }
        }
        return distance / BoardGeometry.width();
    }

    /** Both halves of an open mouth share its height and ease back to their own centre's water level. */
    private void gradeWaterline(BoardScene scene, float[] shore) {
        if (!followsGrade(form)) { return; }
        float base = BoardGeometry.waterZ(form);
        float[] ends = new float[6];
        for (int k = 0; k < 6; k++) {
            BoardScene.Tile next = neighbor(scene, k);
            if (shore[k] == 0 && waterSlope(form, next) && next.elevation() != form.elevation()) {
                if (waterGrades == null) { waterGrades = new StreamSlope[6]; }
                waterGrades[k] = StreamSlope.between(scene, form, next);
            }
            int previous = (k + 5) % 6;
            if (shore[previous] == 0 && shore[k] == 0) {
                List<BoardScene.Tile> joined = cornerWater(scene, k);
                float sum = 0;
                for (BoardScene.Tile other : joined) { sum += BoardGeometry.waterZ(other); }
                ends[k] = sum / joined.size();
            } else {
                BoardScene.Tile other = shore[previous] == 0 ? neighbor(scene, previous)
                      : shore[k] == 0 ? neighbor(scene, k) : null;
                ends[k] = waterSlope(form, other) ? (base + BoardGeometry.waterZ(other)) / 2 : base;
            }
            ends[k] = Math.min(ends[k], relief.spillwayLimit(k));
        }
        for (int e = 0; e < 6; e++) {
            BoardScene.Tile other = neighbor(scene, e);
            float middle = shore[e] == 0 && waterSlope(form, other) ? (base + BoardGeometry.waterZ(other)) / 2 : base;
            Vector3 a = waterline[e * SHORE_SEGMENTS], b = waterline[(e + 1) * SHORE_SEGMENTS % waterline.length];
            // The water can't rise above a low apron between its shared endpoints.
            boolean spillway = wetCliffs[e] && (Float.isFinite(relief.spillwayLimit(e))
                  || Float.isFinite(relief.spillwayLimit(e + 1)));
            for (int i = 0; i < SHORE_SEGMENTS; i++) {
                Vector3 point = waterline[e * SHORE_SEGMENTS + i];
                if (shore[e] == 0) {
                    point.z = mouthDepth(point, a, ends[e], b, ends[(e + 1) % 6], middle);
                } else {
                    if (i > 0 && !wetCliffs[e]) { shapeShore(e, i, point); }
                    // Keep the canonical mouth endpoints where neighbouring banks meet. Ease away from them over the
                    // same share of the bank as the surface eases inward from its rim, so the water lies about level
                    // across a descending channel; a mouth's third of an edge tilted it sideways by up to 60 degrees.
                    float t = i / (float) SHORE_SEGMENTS, reach = PLATEAU;
                    point.z = waterGrade(point.x, point.y) + (ends[e] - waterGrade(a.x, a.y)) * ease(t / reach)
                          + (ends[(e + 1) % 6] - waterGrade(b.x, b.y)) * ease((1 - t) / reach);
                    if (spillway) { point.z = Math.min(point.z, BoardGeometry.waterZ(other)); }
                }
                gradedWater |= Math.abs(point.z - base) > .0001f;
            }
        }
    }

    /** Erode between resistant spurs. Move along the shore rays, keeping their order, both
     * ends of the shared mouth and the central two fifths of the hex open for the stream. */
    private void shapeShore(int edge, int sample, Vector3 point) {
        var first = cascade((edge + 5) % 6);
        var last = cascade((edge + 1) % 6);
        boolean start = last == null || first != null && 2 * sample <= SHORE_SEGMENTS;
        var slope = start ? first : last;
        if (slope == null || !relief.sharedStreamBank(start ? edge : (edge + 1) % 6)) { return; }
        float width = Math.abs(slope.across(point.x, point.y));
        if (width <= .21f) { return; }
        float m = BoardRelief.metres(1);
        float t = (start ? sample : SHORE_SEGMENTS - sample) / (float) SHORE_SEGMENTS;
        float joint = BoardRelief.gradient(point.x / (2.7f * m), point.y / (2.7f * m));
        float out = Math.max(0, .83f + 2.82f * joint) * BoardRelief.smooth((.5f - t) / .22f);
        float inset = out * m / radius(point);
        if (slope.change() < 0 && (first == null || last == null)) {
            // A wide feeder can spill a shallow sheet over the whole shoulder.
            // Converge toward the throat, easing out at the feeder's shared rim.
            // At a fork each cascade keeps its own half of the bank.
            float reach = BoardRelief.smooth((.96f - t) / .45f);
            float channel = .222f + .082f * t + .038f * joint;
            inset = Math.max(inset, (1 - channel / width) * reach);
        }
        point.lerp(center, Math.min(1 - .21f / width, inset));
    }

    /** Open water connected by gentle steps at this corner, in a canonical order for water heights. */
    private List<BoardScene.Tile> cornerWater(BoardScene scene, int index) {
        return corner(scene, index, BoardSurface::waterSlope);
    }

    /**
     * This hex and those round the corner where edge {@code index} starts that {@code joins} links to it, directly or
     * through each other, in the same order from every hex of the corner.
     */
    private List<BoardScene.Tile> corner(BoardScene scene, int index,
          BiPredicate<BoardScene.Tile, BoardScene.Tile> joins) {
        List<BoardScene.Tile> joined = new ArrayList<>(List.of(form));
        for (int pass = 0; pass < 2; pass++) {
            for (int e : new int[] { (index + 5) % 6, index }) {
                BoardScene.Tile other = neighbor(scene, e);
                if (other == null || joined.contains(other)) { continue; }
                if (joined.stream().anyMatch(t -> joins.test(t, other))) { joined.add(other); }
            }
        }
        joined.sort(java.util.Comparator.comparingInt((BoardScene.Tile t) -> t.coords().getX())
              .thenComparingInt(t -> t.coords().getY()));
        return joined;
    }

    /** The same downhill profile through the bed, water and both adjoining hillsides. */
    record StreamSlope(float x, float y, float dx, float dy, float change, float rim, BoardScene.Surface rock) {
        private static final float INNER_RUN = .145f, OUTER_RUN = .19f;

        static StreamSlope between(BoardScene scene, BoardScene.Tile from, BoardScene.Tile to) {
            float x = BoardGeometry.centerX(from.coords()), y = BoardGeometry.centerY(from.coords());
            float dx = BoardGeometry.centerX(to.coords()) - x, dy = BoardGeometry.centerY(to.coords()) - y;
            float length2 = dx * dx + dy * dy;
            return new StreamSlope(x + .5f * dx, y + .5f * dy, dx / length2, dy / length2,
                  BoardGeometry.waterZ(to) - BoardGeometry.waterZ(from),
                  (from.elevation() + to.elevation()) * .5f * BoardGeometry.level(), BoardRelief.rapidRock(scene, from, to));
        }

        Vector2 flow() {
            return new Vector2(dx, dy).nor().scl(Math.signum(-change));
        }

        /** Lateral position looking downstream, independent of which pool owns the sample. */
        private float across(float px, float py) {
            return ((py - y) * dx - (px - x) * dy) * Math.signum(-change);
        }

        /** Distance from the mouth in units of half the descent. Only vary across the stream,
         * so a jutting ledge can turn a jet without folding the profile back uphill. */
        private float ledge(float across, boolean upstream, boolean outer) {
            float seed = (x - y * .41f) / BoardGeometry.width() + (upstream ? 4.6f : 0) + (outer ? 1.7f : 0);
            float bend = BoardRelief.gradient(across * 4 + seed, seed)
                  + .44f * BoardRelief.gradient(across * 12 + seed, seed + 7);
            float fault = BoardRelief.gradient(across * 16 + seed, seed - 5);
            // Keep the last break in the outer half so the jet still gains speed on the way to the pool.
            if (outer) { return Math.clamp(.65f + .16f * bend + .048f * fault, .54f, .81f); }
            return Math.clamp(.18f + .152f * bend + .062f * fault, .095f, .295f);
        }

        private float landing(float lateral, boolean upstream, boolean outer) {
            return (upstream ? -1 : 1) * ledge(lateral, upstream, outer) + .5f * (outer ? OUTER_RUN : INNER_RUN);
        }

        /** Signed distance downstream from the common rim, for the rocks and the foam beneath each drop. */
        float ledgeDistance(Vector3 point, boolean outer, boolean toe) {
            float lateral = across(point.x, point.y);
            float station = toe ? landing(lateral, change < 0, outer) : Math.signum(change) * ledge(lateral, change < 0, outer);
            return station * PLATEAU * .5f / Vector2.len(dx, dy);
        }

        /** Taper the outcrops into the bank, where the hill continues its unbroken slope. */
        private float steps(float across) {
            return .78f * BoardRelief.smooth((.235f - Math.abs(across)) / .135f);
        }

        float offset(float px, float py) {
            float along = (px - x) * dx + (py - y) * dy;
            float profile = BoardRelief.smooth(.5f + along / PLATEAU) - .5f;
            float distance = 2 * Math.abs(along) / PLATEAU;
            if (rock == null || distance >= 1) { return change * profile; }
            // Keep a continuous run between the two shelves on each side. Water rolls over the
            // rounded lip, falls steeply and flattens out again before reaching the next shelf.
            boolean upstream = along * change > 0;
            float lateral = across(px, py);
            float inner = ledge(lateral, upstream, false), outer = ledge(lateral, upstream, true);
            float drop = .6f * BoardRelief.smooth(.5f + (distance - inner) / INNER_RUN)
                  + .4f * BoardRelief.smooth(.5f + (distance - outer) / OUTER_RUN);
            return change * BoardRelief.lerp(profile, .5f * Math.copySign(drop, along), steps(lateral));
        }

        Vector3 normal(float px, float py) {
            float u = Math.clamp(.5f + ((px - x) * dx + (py - y) * dy) / PLATEAU, 0, 1);
            float gradient = change * 6 * u * (1 - u) / PLATEAU;
            if (rock != null) { gradient *= 1 - steps(across(px, py)); }
            return new Vector3(-dx * gradient, -dy * gradient, 1).nor();
        }
    }

    StreamSlope cascade(int edge) {
        var slope = waterGrades == null ? null : waterGrades[edge];
        return slope != null && slope.rock() != null ? slope : null;
    }

    boolean steppedWater() {
        if (waterGrades == null) { return false; }
        for (int edge = 0; edge < 6; edge++) {
            if (cascade(edge) != null) { return true; }
        }
        return false;
    }

    /**
     * Grade along the current, independent of the width of the channel. Both pools meet halfway down the
     * same smooth profile, with matching downhill tangents. Adjacent outlets share the strongest descent.
     */
    private float waterGrade(float x, float y) {
        float base = BoardGeometry.waterZ(form);
        if (waterGrades == null) { return base; }
        float up = 0, down = 0;
        for (StreamSlope grade : waterGrades) {
            if (grade == null) { continue; }
            float change = grade.offset(x, y) + grade.change * .5f;
            up = Math.max(up, change);
            down = Math.min(down, change);
        }
        return base + up + down;
    }

    /** The shared mouth/crest profile is exact at the rim; its correction eases away inside the channel. */
    private float waterGrade(float x, float y, Vector3 rim, float inward) {
        float base = BoardGeometry.waterZ(form);
        float level = waterGrade(x, y) + (rim.z - waterGrade(rim.x, rim.y)) * ease(inward);
        // A neighbouring chute can pull the uncorrected profile well below a level lip.
        // Its correction must never build a ridge above the feeding pool or a trough below the mouth.
        return Math.clamp(level, Math.min(base, rim.z), Math.max(base, rim.z));
    }

    /** Rings between a descending transparent stream's rim and its level centre. */
    private static final int SLOPE_RINGS = 4;

    /** Water and ice share the same descent and level centre. Raise only the finished ice by its freeboard. */
    private Vector3[] slopingSurface(Vector3[] outer, List<Face> into, Finish finish) {
        float lift = finish == Finish.ICE ? BoardGeometry.hexScale() : 0;
        Vector3[] rim = outer;
        if (lift != 0) {
            rim = new Vector3[outer.length];
            for (int i = 0; i < outer.length; i++) { rim[i] = new Vector3(outer[i]).add(0, 0, lift); }
        }
        Vector3[] ring = rim;
        int rings = lift == 0 && !steppedWater() ? SLOPE_RINGS : switch (lod) {
            case FULL -> 16;
            case MEDIUM -> 10;
            default -> SLOPE_RINGS;
        };
        for (int k = 1; k <= rings; k++) {
            float x = k / (float) rings, scale = 1 - PLATEAU * x;
            Vector3[] inner = new Vector3[outer.length];
            for (int i = 0; i < outer.length; i++) {
                float px = center.x + (outer[i].x - center.x) * scale;
                float py = center.y + (outer[i].y - center.y) * scale;
                float z = waterGrade(px, py, outer[i], x) + lift;
                if (lift != 0 && k < rings) { z += frozenCrest(px, py, z, x); }
                inner[i] = new Vector3(px, py, z);
            }
            for (int i = 0; i < outer.length; i++) {
                int j = (i + 1) % outer.length;
                into.add(new Face(ring[i], ring[j], inner[j], finish));
                into.add(new Face(ring[i], inner[j], inner[i], finish));
            }
            ring = inner;
        }
        Vector3 anchor = new Vector3(center.x, center.y, BoardGeometry.waterZ(tile) + lift);
        for (int i = 0; i < ring.length; i++) {
            into.add(new Face(anchor, ring[i], ring[(i + 1) % ring.length], finish));
        }
        return rim;
    }

    /** Short standing waves follow the fall line. Pin the shared rim and the plateau at their exact heights. */
    private float frozenCrest(float x, float y, float z, float inward) {
        float m = BoardRelief.metres(1);
        float drop = Math.abs(z - BoardGeometry.surfaceZ(tile)) / m;
        float moving = BoardRelief.smooth(drop) * 4 * inward * (1 - inward);
        float swell = meander(x, y, 13.7f);
        float chop = BoardRelief.gradient(x / (1.7f * m), y / (1.7f * m));
        float wave = (float) Math.sin(2.9f * z / m + 4.6f * swell + 1.4f * chop);
        return moving * m * (.35f * Math.max(0, wave) * wave + .13f * chop);
    }

    /** Metres across and down the current from the shared mouth. Both renderers freeze the same run of foam. */
    record FrozenStream(Vector3 normal, float across, float along, float flow) {}

    /** Match the tangent on both sides of a mouth even when the two meshes use different detail levels. */
    Map<Vector3, Vector3> streamNormals(List<Face> faces, float lift) {
        var normals = vertexNormals(faces);
        if (!gradedWater) { return normals; }
        for (int edge = 0; edge < 6; edge++) {
            var next = neighbor(scene, edge);
            if (!mouth(edge) || !waterSlope(tile, next)) { continue; }
            StreamSlope slope = waterGrades == null ? null : waterGrades[edge];
            for (int i = 0; i <= SHORE_SEGMENTS; i++) {
                Vector3 p = waterline[(edge * SHORE_SEGMENTS + i) % waterline.length];
                var normal = normals.get(lift == 0 ? p : new Vector3(p).add(0, 0, lift));
                // Three grades can meet at a single corner. Ease the displacement to zero there.
                if (normal != null) {
                    normal.set(i == 0 || i == SHORE_SEGMENTS || slope == null ? Vector3.Z : slope.normal(p.x, p.y));
                }
            }
        }
        return normals;
    }

    Map<Vector3, FrozenStream> frozenStream() {
        if (!gradedWater || iceSlab.isEmpty()) { return Map.of(); }
        var normals = streamNormals(iceSlab, BoardGeometry.hexScale());
        var stream = new HashMap<Vector3, FrozenStream>();
        for (int edge = 0; edge < 6; edge++) {
            var next = neighbor(scene, edge);
            if (!mouth(edge) || !waterSlope(tile, next)) { continue; }
            boolean upstream = tile.elevation() > next.elevation();
            var high = upstream ? tile : next;
            var low = upstream ? next : tile;
            if (high.elevation() == low.elevation()) { continue; }
            StreamSlope slope = StreamSlope.between(scene, high, low);
            Vector3 a = waterline[edge * SHORE_SEGMENTS], b = waterline[(edge + 1) % 6 * SHORE_SEGMENTS];
            float x = (a.x + b.x) * .5f, y = (a.y + b.y) * .5f;
            float metres = 1 / (BoardRelief.metres(1) * (float) Math.hypot(slope.dx, slope.dy));
            float width = streamWidth(high);
            for (var entry : normals.entrySet()) {
                Vector3 p = entry.getKey();
                float along = (p.x - x) * slope.dx + (p.y - y) * slope.dy;
                float across = (p.y - y) * slope.dx - (p.x - x) * slope.dy;
                // Downhill rush builds below the lip and fans out past the toe into the receiving pool.
                float reach = BoardRelief.smooth((along + .39f) / .33f) * BoardRelief.smooth((.48f - along) / .26f);
                float core = streamCore(edge, width + Math.max(0, along) * BoardGeometry.width() * .36f, p);
                float flow = reach * (.32f + .68f * core) * (high.elevation() - low.elevation() == 1 ? .76f : 1);
                var prior = stream.get(p);
                if (prior == null || prior.flow() < flow) {
                    stream.put(p, new FrozenStream(entry.getValue(), across * metres, along * metres, flow));
                }
            }
        }
        return stream;
    }

    /** For one waterline pass over the finished mesh. Sloping water needs a triangle lookup per distinct corner. */
    ToDoubleFunction<Vector3> waterDepthSampler() {
        if (!gradedWater) {
            float level = BoardGeometry.waterZ(tile);
            return p -> level - p.z;
        }
        // Clipping copies many corners. Key by position, including Z for stacked banks and overhangs.
        var depths = HashMap.<Vector3, Float>newHashMap(faces.size() / 2);
        Function<Vector3, Float> sample = p -> waterHeight(p.x, p.y) - p.z;
        return point -> depths.computeIfAbsent(point, sample);
    }

    float waterHeight(float x, float y) {
        return waterHeight(x, y, Float.POSITIVE_INFINITY);
    }

    private float waterHeight(float x, float y, float bankZ) {
        float height = BoardGeometry.waterZ(tile);
        if (!gradedWater) { return height; }
        float drawn = waterSupport == null ? sampleHeight(tile.frozen() ? iceSlab : waterFaces, x, y, Float.NaN, true)
              : tile.frozen() ? waterSupport.top(x, y) : waterSupport.height(x, y);
        if (Float.isFinite(drawn)) { return tile.frozen() ? drawn - BoardGeometry.hexScale() : drawn; }
        // Bank vertices lie outside the water mesh. Extend the nearest shore's height for their wetness and bed
        // tint; reverting to the hex's level painted dry banks beside a descending stream as deep water.
        float nearest = Float.POSITIVE_INFINITY;
        for (int edge = 0; edge < 6; edge++) {
            List<Vector3> contact = waterContacts.get(edge);
            int count = contact == null ? SHORE_SEGMENTS : contact.size() - 1;
            for (int i = 0; i < count; i++) {
                Vector3 a = contact == null ? waterline[edge * SHORE_SEGMENTS + i] : contact.get(i);
                Vector3 b = contact == null ? waterline[(edge * SHORE_SEGMENTS + i + 1) % waterline.length] : contact.get(i + 1);
                float dx = b.x - a.x, dy = b.y - a.y;
                float t = BoardRelief.segmentFraction(x - a.x, y - a.y, dx, dy);
                float distance = square(x - a.x - t * dx) + square(y - a.y - t * dy);
                if (distance < nearest) {
                    nearest = distance;
                    height = BoardRelief.lerp(a.z, b.z, t);
                }
            }
        }
        if (waterGrades == null || !Float.isFinite(bankZ)) { return height; }
        // Pull the splash tint off dry spurs below a descending stream. Once beyond the
        // mouth and its damp margin, use the same waterline as the adjacent level pool.
        float nearestMouth = Float.POSITIVE_INFINITY;
        for (var slope : waterGrades) {
            if (slope != null) {
                nearestMouth = Math.min(nearestMouth, square(x - slope.x) + square(y - slope.y));
            }
        }
        float reach = BoardRelief.metres(1.8f);
        float dry = BoardRelief.smooth((float) Math.sqrt(nearest) / reach);
        float radius = .5f * BoardGeometry.width(), extent = square(radius + reach);
        float influence = BoardRelief.smooth((extent - nearestMouth) / (extent - square(radius)));
        float pool = BoardGeometry.waterZ(form);
        float grade = BoardRelief.smooth(Math.abs(waterGrade(x, y) - pool) / BoardGeometry.hexScale());
        return BoardRelief.lerp(pool, Math.min(height, bankZ - dry * grade * reach), influence);
    }

    /** Emerged ground follows the damp margin, but never acquires a water column from a higher pool upstream. */
    float bankWaterHeight(Vector3 p) {
        return gradedWater ? Math.min(p.z, waterHeight(p.x, p.y, p.z)) : BoardGeometry.waterZ(tile);
    }

    /** Exposed fines follow the former stream, including its shallow bars. The new dry ground has no water depth. */
    float drySediment(Vector3 p) {
        if (!tile.bare() || !form.water() || form.surface() != BoardScene.Surface.LUNAR) { return 0; }
        float scour = (waterGrade(p.x, p.y) - p.z) / BoardGeometry.hexScale();
        // Deeper basins already have a distinct mineral floor. Keep a continuous trace up the shallow tributaries.
        float shallow = BoardRelief.smooth(1 + p.z / BoardGeometry.level());
        return shallow * BoardRelief.smooth(scour) * (.41f + .14f * meander(p.x, p.y, 9.7f));
    }

    /**
     * Whitewater gathers after a stream starts descending and settles as it levels out. The upper hex owns the
     * entire slope's effect, sampled at the drawn water height, so neither hex spreads foam over its level approach.
     */
    float slopeAgitation(Vector3 point) {
        return slopeEffects(point, null);
    }

    /** Width of the surface flow in world units, limited by the upstream pool's depth. */
    private static float flowing(int depth, float whole) {
        float m = BoardRelief.metres(1);
        return depth >= 2 ? whole : Math.min(whole, depth == 1 ? Math.max(.5f * whole, 6 * m) : 3.5f * m);
    }

    /** A depth-one pool spreads across more of the lip before falling. */
    static float pouring(int depth, float whole) {
        return depth == 1 ? Math.min(whole, Math.max(.7f * whole, 8 * BoardRelief.metres(1))) : flowing(depth, whole);
    }

    static float streamWidth(BoardScene.Tile upper) {
        float whole = BoardGeometry.width() * .5f;
        // A paved channel carries its full width down a grade. Pinching it to a natural stream leaves
        // shallow ridges across the bed between the deep centre and the two retaining walls.
        return upper.surface() == BoardScene.Surface.CONCRETE || upper.ground().fieldUnderWater()
              || upper.liquid().molten() ? whole : flowing(upper.waterDepth(), whole);
    }

    static float streamAgitation(float width, int drop) {
        float supply = (float) Math.sqrt(width / (BoardGeometry.width() * .5f));
        return (drop == 2 ? .95f : .55f) * supply;
    }

    /** Keep the core's downhill speed, with a thin, quieter margin on each side of shallow streams. */
    private float streamCore(int edge, float width, Vector3 point) {
        if (width >= BoardGeometry.width() * .5f) { return 1; }
        // A pinched mouth can sit off the hex axis. Project onto its actual span, the same from either pool.
        var a = waterline[edge * SHORE_SEGMENTS];
        var b = waterline[(edge + 1) % 6 * SHORE_SEGMENTS];
        float dx = b.x - a.x, dy = b.y - a.y;
        float px = point.x - (a.x + b.x) * .5f, py = point.y - (a.y + b.y) * .5f;
        float span = (float) Math.sqrt(dx * dx + dy * dy);
        float across = Math.abs(px * dx + py * dy) / Math.max(.0001f, span);
        return 1 - BoardRelief.smooth((across - width * .5f) / BoardRelief.metres(1));
    }

    /** The upper surface owns each descent's whitewater and added downhill velocity, in hex widths per second. */
    float slopeEffects(Vector3 point, Vector2 acceleration) {
        if (!gradedWater) { return 0; }
        float top = BoardGeometry.waterZ(tile), agitation = 0;
        if (point.z >= top) { return 0; }
        boolean inside = BoardGeometry.contains(tile.coords(), point.x, point.y);
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile other = neighbor(scene, edge);
            if (!waterSlope(tile, other) || other.elevation() >= tile.elevation()) { continue; }
            float dx = BoardGeometry.centerX(other.coords()) - center.x;
            float dy = BoardGeometry.centerY(other.coords()) - center.y;
            float length2 = dx * dx + dy * dy;
            float along = ((point.x - center.x) * dx + (point.y - center.y) * dy) / length2;
            int drop = tile.elevation() - other.elevation();
            float descended = (top - point.z) / (drop * BoardGeometry.level());
            float width = streamWidth(tile);
            float core = streamCore(edge, width, point);
            if (core == 0) { continue; }
            if (acceleration != null && along > 0) {
                float length = (float) Math.sqrt(length2);
                float across = ((point.x - center.x) * dy - (point.y - center.y) * dx) / length2;
                // Gain speed from the actual lost surface height, never the riverbed depth. Carry that momentum
                // through the foot, then ease it away inside the receiving hex. The rounded corridor also keeps
                // unrelated nearby streams out of this descent and slows the current toward the banks.
                float distance = (float) Math.hypot(Math.max(0, along - 1), across);
                float wake = 1 - BoardRelief.smooth((distance - .15f) / .25f);
                float fallen = Math.clamp(descended, 0, 1) * drop;
                float gain = ((float) Math.sqrt(.01f + .08f * fallen) - .1f) * wake * core;
                acceleration.add(dx / length * gain, dy / length * gain);
            }
            if (!inside && !BoardGeometry.contains(other.coords(), point.x, point.y)) { continue; }
            // Breaking begins below the lip. Entrained air carries past the steepest point into the runout,
            // even where the last part of the descent has already reached the lower pool's level.
            float churn = BoardRelief.smooth((descended - .06f) / .58f)
                  * BoardRelief.smooth((along - .25f) / .22f) * BoardRelief.smooth((1 - along) / .35f);
            var slope = cascade(edge);
            if (slope != null) {
                float at = (along - .5f) * 2 / PLATEAU;
                boolean outer = Math.abs(at) > .4f;
                float landing = slope.landing(slope.across(point.x, point.y), at < 0, outer);
                float roller = 1 - BoardRelief.smooth(Math.abs(at - landing) / .15f);
                churn = Math.max(.72f * churn, roller * BoardRelief.smooth((along - .25f) / .07f));
            }
            agitation = Math.max(agitation, streamAgitation(width, drop) * churn * core);
        }
        return agitation;
    }

    /** The water's cut face along an edge that the board's edge cuts through: from its bed up to its surface. */
    private void cut(int edge) {
        float tolerance = .001f * BoardGeometry.hexScale();
        for (int i = 0; i < SHORE_SEGMENTS; i++) {
            int at = edge * SHORE_SEGMENTS + i, next = (at + 1) % bedOutline.length;
            Vector3 a = bedOutline[at], b = bedOutline[next];
            // A descending pool's border shares the drawn rim, including a neighbouring fall's pulled-back end.
            Vector3 topA = new Vector3(water.get(at)), topB = new Vector3(water.get(next));
            if (b.z < topB.z - tolerance) {
                cutFaces.add(new Face(new Vector3(a), new Vector3(b), topB, Finish.TOP, edge));
            }
            if (a.z < topA.z - tolerance) {
                cutFaces.add(new Face(new Vector3(a), topB, topA, Finish.TOP, edge));
            }
        }
    }

    /** The crest of the fall over {@code edge}, from where its mouth's water starts to where it stops. */
    private Crest crest(Vector3[] waterline, float[] lip, int edge) {
        int previous = (edge + 5) % 6, next = (edge + 1) % 6;
        Vector3 along = new Vector3(corners[next]).sub(corners[edge]).nor();
        Vector3 a = new Vector3(waterline[edge * SHORE_SEGMENTS]), b = new Vector3(waterline[next * SHORE_SEGMENTS]);
        Vector3 startTangent = new Vector3(along), endTangent = new Vector3(along);
        if (joinA[edge] != null) { turn(a, startTangent, corners[edge], joinA[edge], lip[previous] > 0); }
        if (joinB[edge] != null) { turn(b, endTangent, corners[next], joinB[edge], lip[next] > 0); }
        a.z = waterline[edge * SHORE_SEGMENTS].z;
        b.z = waterline[next * SHORE_SEGMENTS].z;
        // Only a fall standing free between two banks breaks unevenly; falls that run on round a corner stay smooth.
        float jut = joinA[edge] == null && joinB[edge] == null ? LIP_JUT * BoardGeometry.hexScale() : 0;
        return new Crest(a, b, startTangent, endTangent, new Vector3(corners[edge]), edgeOutward(edge), jut,
              BoardGeometry.waterZ(form));
    }

    /**
     * Where a crest turns a corner into the next fall, given its normal there: at the corner itself on a prow and out
     * over the pool below in a valley, running square to the normal.
     */
    private static void turn(Vector3 point, Vector3 tangent, Vector3 corner, Vector3 normal, boolean prow) {
        point.set(corner).mulAdd(normal, prow ? 0 : VALLEY * BoardGeometry.hexScale());
        tangent.set(-normal.y, normal.x, 0);
    }

    /**
     * The bed as one sculpted basin. It descends from the waterline, or from an open mouth's profile, along rays toward
     * the hex centre, where a plateau keeps the unit anchor at the game depth. Mouth profiles and corners are pure
     * functions of the hexes sharing them, so neighbouring beds meet without a step. Under each bank the bed drops as
     * the land beside it and the water's depth suggest: steeply under higher ground and in deep water, gently off land
     * at the water's own level, where shallows reach out. Ordinary pools use one bank and a flat floor; shallow bars
     * and descending streams retain the rounded profile between rim and plateau.
     * {@code outer} is the waterline with each falling mouth moved out to its crest, which the ledge beneath the fall
     * reaches; rise, per edge, the levels the land beside a bank rises above this hex; plunge, the mouths a fall pours
     * in over, where the water scours a deeper pool.
     */
    private void basin(BoardScene scene, Vector3[] waterline, Vector3[] outer, Vector3[] liquid, float[] shore, float[] rise,
          boolean[] plunge) {
        if (canal) {
            canalBed(outer);
            return;
        }
        int count = waterline.length;
        float surface = BoardGeometry.waterZ(form), full = depth(form), ledge = LIP_DEPTH * BoardGeometry.hexScale();
        boolean[] spills = new boolean[6];
        for (int edge = 0; edge < 6; edge++) {
            spills[edge] = crests[edge] != null;
        }
        // Depth at each edge's first point: none where a bank meets it, the ledge beside a fall, else the depth shared
        // by the corner's hexes.
        float[] ends = new float[6];
        for (int edge = 0; edge < 6; edge++) {
            int previous = (edge + 5) % 6;
            // Past a separated side's free end all three hexes meet in open water, at the depth the corner's mouths have.
            boolean tip = (shore[edge] > 0) != (shore[previous] > 0) && stripTip(scene, edge, shore[previous] == 0);
            ends[edge] = (shore[edge] > 0 || shore[previous] > 0) && !relief.wetCliffCorner(edge) && !tip ? 0
                  : spills[edge] || spills[previous] ? ledge : cornerDepth(scene, edge);
        }
        float[] steep = new float[6], scour = new float[6];
        for (int edge = 0; edge < 6; edge++) {
            scour[edge] = plunge[edge] ? 1 : 0;
            // Under a slope that runs on down to the bed the bed takes its full depth near the slope's foot.
            steep[edge] = relief.slope(edge) ? 2 : bankSteep(shore[edge] == 0 ? Float.NaN : rise[edge], form.waterDepth());
            // A cascade cuts a channel even beside level ground. Keep the shared waterline
            // and full depth, but scour the bed just inside the banks of the chute.
            if (cascade(edge) != null || shore[edge] > 0
                  && (cascade((edge + 5) % 6) != null || cascade((edge + 1) % 6) != null)) {
                steep[edge] = Math.max(steep[edge], .51f);
            }
        }
        float[] rim = new float[count];
        for (int i = 0; i < count; i++) {
            int edge = i / SHORE_SEGMENTS;
            if (i % SHORE_SEGMENTS == 0) {
                rim[i] = ends[edge];
            } else if (shore[edge] == 0 || relief.wetCliff(edge)) {
                // Beds of one level meet at their mean depth; a fall pours over its ledge into the pool below, whose
                // bed keeps its own depth.
                BoardScene.Tile other = neighbor(scene, edge);
                float middle = spills[edge] ? ledge
                      : shore[edge] == 0 && other != null && (other.elevation() == form.elevation() || waterSlope(form, other))
                            ? (full + depth(other)) / 2 : full;
                int next = (edge + 1) % 6;
                Vector3 a = waterline[edge * SHORE_SEGMENTS], b = waterline[next * SHORE_SEGMENTS];
                if (gradedWater && waterSlope(form, other) && form.elevation() != other.elevation()) {
                    // The same section from either bank. A deep receiving pool cannot widen the incoming stream.
                    var upper = form.elevation() > other.elevation() ? form : other;
                    float width = streamWidth(upper);
                    if (width < BoardGeometry.width() * .5f) {
                        float core = streamCore(edge, width, waterline[i]);
                        float film = BoardRelief.metres(upper.waterDepth() == 0 ? .08f : .4f);
                        float thread = upper.waterDepth() == 0 ? Math.min(middle, BoardRelief.metres(2.6f)) : middle;
                        middle = BoardRelief.lerp(Math.min(middle, film), thread, core);
                    }
                }
                // Taper the channel before joining its ends. An open junction keeps its shared depth
                // instead of rising to a thin film in one segment and pushing sandbars above the water.
                rim[i] = mouthDepth(waterline[i], a, ends[edge], b, ends[next], middle);
                if (spills[edge] && !form.frozen() && !form.liquid().molten()) {
                    // The crest is also the top of the cliff. Raise the bed itself on either
                    // side of the channel, keeping shared corners and the low central sill.
                    float s = i % SHORE_SEGMENTS / (float) SHORE_SEGMENTS;
                    float bank = Math.min(joinA[edge] == null ? s : 1, joinB[edge] == null ? 1 - s : 1);
                    float margin = crests[edge].spillMargin(form.waterDepth());
                    if (bank < margin) {
                        float rock = .85f + .65f * meander(outer[i].x, outer[i].y, 3.1f);
                        rim[i] = BoardRelief.lerp(rim[i], -rock * BoardGeometry.hexScale(),
                              BoardRelief.smooth((margin - bank) * SHORE_SEGMENTS));
                    }
                }
            } else {
                // A bank keeps no depth, but on the open stretch of a separated side the bed rises from its free end's.
                rim[i] = Math.max(ends[edge], ends[(edge + 1) % 6]) * relief.stripDepth(waterline[i].x, waterline[i].y);
            }
        }
        Vector3[] ring = new Vector3[count];
        boolean shallow = form.waterDepth() == 0 && followsGrade(form) && !form.liquid().molten();
        float[] bank = new float[count];
        for (int i = 0; i < count; i++) {
            int edge = i / SHORE_SEGMENTS;
            float t = i % SHORE_SEGMENTS / (float) SHORE_SEGMENTS;
            bank[i] = shore[edge] == 0 || relief.wetCliff(edge) ? 0 : Math.min(shore[(edge + 5) % 6] > 0 ? 1 : BoardRelief.smooth(2 * t),
                  shore[(edge + 1) % 6] > 0 ? 1 : BoardRelief.smooth(2 * (1 - t)));
            float bed = shallow ? shallowBed(rim[i], outer[i].x, outer[i].y, bank[i]) : rim[i];
            ring[i] = new Vector3(outer[i].x, outer[i].y, outer[i].z - bed);
        }
        if (form.frozen()) {
            // Ice on a level bank runs to the slab, a pixel above the liquid. Leave shared mouths and
            // broken shores at the waterline, including the ends where they join the frozen contour.
            float top = BoardGeometry.surfaceZ(form);
            for (int edge = 0; edge < 6; edge++) {
                if (!frozenBank(scene, shore, edge)) { continue; }
                int start = frozenBank(scene, shore, (edge + 5) % 6) ? 0 : 1;
                for (int j = start; j < SHORE_SEGMENTS; j++) { ring[edge * SHORE_SEGMENTS + j].z = top; }
            }
        }
        bedOutline = ring;
        Vector3 anchor = new Vector3(center.x, center.y, surface - full);
        if (form.liquid().molten() && !form.frozen()) {
            lavaBasin(ring, liquid, full);
            return;
        }
        boolean levelBed = !shallow && !gradedWater;
        for (int i = 0; levelBed && i < count; i++) {
            levelBed = shore[i / SHORE_SEGMENTS] == 0 && Math.abs(ring[i].z - anchor.z) < .0001f;
        }
        // Ordinary pools need a level floor and a bank joining it to the shared contour. Keep detail in that
        // contour, rather than repeating all its samples in concentric rings across an almost flat seabed.
        if (!shallow && !gradedWater && !form.liquid().molten() && sparseBed(ring, anchor, levelBed)) { return; }
        if (levelBed) {
            for (int i = 0; i < count; i++) {
                triangle(anchor, ring[i], ring[(i + 1) % count], Finish.BED, i / SHORE_SEGMENTS);
            }
            return;
        }
        // The optical-depth field samples this bed across chunk boundaries, independently of their render LoDs.
        int rings = steppedWater() ? 10 : 2;
        // Preserve exposed bars and the varying water-height attribute beneath descending streams.
        boolean simplify = !shallow && !gradedWater && !form.frozen() && !form.liquid().molten() && lod != TerrainLod.FULL;
        Vector3[][] bedRings = new Vector3[rings + 1][];
        int[] bandEnds = new int[rings + 1];
        bedRings[0] = ring;
        bandEnds[0] = faces.size();
        for (int k = 1; k <= rings; k++) {
            float x = k / (float) rings, scale = 1 - PLATEAU * x;
            // Falling from the rim with some slope, steepest halfway, and easing into the plateau.
            float descent = .25f * x + .75f * x * x * (3 - 2 * x);
            Vector3[] inner = new Vector3[count];
            for (int i = 0; i < count; i++) {
                // Each ray drops as the banks beside it do.
                float s = alongBanks(steep, i);
                float d = descend(descent, s);
                float px = center.x + (outer[i].x - center.x) * scale, py = center.y + (outer[i].y - center.y) * scale;
                // Bars and pools between the rim and the plateau, which stays at the game depth.
                float bed = (rim[i] + (full - rim[i]) * d)
                      * (1 + (.25f * meander(px, py, 5.1f) + .45f * alongBanks(scour, i)) * 4 * x * (1 - x));
                if (shallow) {
                    // Bars can merge into a bank instead of dipping at the old waterline. Open mouths and the
                    // centre plateau keep their shared bed depth; neither acquires a step or a raised unit anchor.
                    bed = shallowBed(bed, px, py, BoardRelief.lerp(4 * x * (1 - x), 1 - x, bank[i]));
                }
                float level = gradedWater ? waterGrade(px, py, outer[i], x) : surface;
                inner[i] = new Vector3(px, py, level - bed);
            }
            for (int i = 0; i < count; i++) {
                int j = (i + 1) % count;
                quad(ring[i], ring[j], inner[j], inner[i], Finish.BED, i / SHORE_SEGMENTS);
            }
            ring = inner;
            bedRings[k] = ring;
            bandEnds[k] = faces.size();
            if (k == 1) { interiorFrom = faces.size(); }
        }
        for (int i = 0; i < count; i++) {
            triangle(anchor, ring[i], ring[(i + 1) % count], Finish.BED, i / SHORE_SEGMENTS);
        }
        interiorTo = faces.size();
        if (simplify) { simplifyBed(bedRings, bandEnds, anchor); }
    }

    /**
     * A canal's lined bed: from its waterline the lining falls to a level floor at the hex's depth, along the same bearings
     * from the centre as the waterline. Across a mouth the floor runs out to the edge between the linings' feet, which
     * the next canal's meet. Both are cast concrete, the hex's ground ({@link Finish#BANK}), not a bed's sediment.
     */
    private void canalBed(Vector3[] outer) {
        int count = outer.length;
        float surface = BoardGeometry.waterZ(form), floor = surface - depth(form);
        float run = CANAL_HALF * BoardGeometry.hexScale() - canalFloor();
        Vector3[] ring = new Vector3[count], foot = new Vector3[count];
        for (int i = 0; i < count; i++) {
            int edge = i / SHORE_SEGMENTS, segment = i % SHORE_SEGMENTS;
            boolean mouth = (openMouths & 1 << edge) != 0, mouthBefore = (openMouths & 1 << (edge + 5) % 6) != 0;
            Vector3 w = outer[i];
            if (mouth && segment > 0) {
                ring[i] = foot[i] = new Vector3(w.x, w.y, floor);
                continue;
            }
            ring[i] = new Vector3(w);
            if (segment == 0 && mouth != mouthBefore) {
                // A mouth's end: its lining runs down along the edge to the floor's end there.
                int at = mouth ? edge : (edge + 5) % 6;
                foot[i] = canalMouth(at, edge, canalFloor() / BoardGeometry.hexScale());
            } else {
                // Along the bearing from the centre, to where the channel is the lining's run narrower.
                float low = 0, high = 1;
                for (int k = 0; k < 24; k++) {
                    float t = (low + high) / 2;
                    if (canalField(center.x + (w.x - center.x) * t, center.y + (w.y - center.y) * t) > run) { low = t; } else { high = t; }
                }
                foot[i] = new Vector3(center.x + (w.x - center.x) * low, center.y + (w.y - center.y) * low, 0);
            }
            foot[i].z = floor;
        }
        bedOutline = ring;
        for (int i = 0; i < count; i++) {
            int j = (i + 1) % count;
            quad(ring[i], ring[j], foot[j], foot[i], Finish.BANK, i / SHORE_SEGMENTS);
        }
        Vector3 anchor = new Vector3(center.x, center.y, floor);
        for (int i = 0; i < count; i++) {
            triangle(anchor, foot[i], foot[(i + 1) % count], Finish.BANK, i / SHORE_SEGMENTS);
        }
    }

    /** A flat floor and, where needed, one sloping bank; curved shore and depth contacts remain exact. */
    private boolean sparseBed(Vector3[] boundary, Vector3 anchor, boolean level) {
        List<Face> sparse = basinFaces(boundary, anchor, level, boundarySamples(boundary, boundary), 6, 1);
        if (sparse == null) { return false; }
        if (!level) { interiorFrom = faces.size() + sparse.size() - 6; }
        faces.addAll(sparse);
        if (!level) { interiorTo = faces.size(); }
        return true;
    }

    /** Opaque lava and its shallow bed share every interior vertex and diagonal, so the bed cannot pierce the melt. */
    private void lavaBasin(Vector3[] boundary, Vector3[] liquid, float depth) {
        List<Integer> perimeter = boundarySamples(boundary, liquid);
        Vector3 anchor = new Vector3(center.x, center.y, BoardGeometry.waterZ(form));
        int innerSamples = 12;
        float inward = 2 / 3f;
        List<Face> surface = basinFaces(liquid, anchor, !gradedWater, perimeter, innerSamples, inward);
        boolean plateau = gradedWater && surface != null;
        if (plateau) {
            // One shoulder carries the grade into the centre, instead of long fans ending at a flat plateau.
            for (int i = 0; i < innerSamples; i++) {
                Vector3 point = surface.get(surface.size() - innerSamples + i).b();
                point.z = waterGrade(point.x, point.y, liquid[i * liquid.length / innerSamples], inward);
            }
        }
        if (surface == null) {
            // A narrow concave mouth may reach inside the plateau. Its centre fan needs no inner ring.
            surface = new ArrayList<>();
            for (int i = 0; i < perimeter.size(); i++) {
                surface.add(new Face(anchor, liquid[perimeter.get(i)],
                      liquid[perimeter.get((i + 1) % perimeter.size())], Finish.TOP));
            }
        }
        Map<Vector3, Vector3> bed = new HashMap<>();
        for (int index : perimeter) {
            Vector3 p = liquid[index];
            bed.put(p, new Vector3(p.x, p.y, boundary[index].z));
        }
        // Only a falling lip pulls the drawn surface inward. Its exposed collar keeps the original crest contact.
        for (int i = 0; i < perimeter.size(); i++) {
            int at = perimeter.get(i), next = perimeter.get((i + 1) % perimeter.size());
            // At a lip's end the two contours meet along the same line; those collapsed pieces have no bed area.
            for (Face collar : List.of(
                  new Face(boundary[at], boundary[next], bed.get(liquid[next]), Finish.BED, at / SHORE_SEGMENTS),
                  new Face(boundary[at], bed.get(liquid[next]), bed.get(liquid[at]), Finish.BED, at / SHORE_SEGMENTS))) {
                if (upward(collar) > 0) { faces.add(collar); }
            }
        }
        if (plateau) { interiorFrom = faces.size() + surface.size() - innerSamples; }
        for (Face face : surface) {
            if (!tile.bare()) { waterFaces.add(new Face(face.a(), face.b(), face.c(), Finish.TOP)); }
            triangle(bed.computeIfAbsent(face.a(), p -> new Vector3(p.x, p.y, p.z - depth)),
                  bed.computeIfAbsent(face.b(), p -> new Vector3(p.x, p.y, p.z - depth)),
                  bed.computeIfAbsent(face.c(), p -> new Vector3(p.x, p.y, p.z - depth)), Finish.BED, face.landEdge());
        }
        if (plateau) { interiorTo = faces.size(); }
    }

    /** Retain bends in either shared contour; omit only samples lying on the same straight 3D segment. */
    private List<Integer> boundarySamples(Vector3[] boundary, Vector3[] paired) {
        List<Integer> perimeter = new ArrayList<>();
        for (int edge = 0; edge < 6; edge++) {
            int first = edge * SHORE_SEGMENTS;
            // The cliff refinement and the moving top of a board cut both need each rim vertex.
            // A straight edge at rest can split open when the lava lifts its intermediate samples.
            boolean straight = straightEdge(boundary, first) && (paired == boundary
                  || (!relief.wetCliff(edge) && neighbor(scene, edge) != null && straightEdge(paired, first)));
            for (int i = 0; i < SHORE_SEGMENTS; i += straight ? SHORE_SEGMENTS : 1) { perimeter.add(first + i); }
        }
        return perimeter;
    }

    private static boolean straightEdge(Vector3[] boundary, int first) {
        Vector3 a = boundary[first], b = boundary[(first + SHORE_SEGMENTS) % boundary.length];
        Vector3 direction = new Vector3(b).sub(a);
        float length2 = direction.len2();
        if (length2 == 0) { return false; }
        for (int i = 1; i < SHORE_SEGMENTS; i++) {
            Vector3 p = boundary[first + i];
            float t = new Vector3(p).sub(a).dot(direction) / length2;
            float tolerance = Math.max(.0001f * BoardGeometry.hexScale(),
                  2 * Math.max(Math.ulp(p.x), Math.max(Math.ulp(p.y), Math.ulp(p.z))));
            if (t < 0 || t > 1 || p.dst2(new Vector3(a).mulAdd(direction, t)) > tolerance * tolerance) { return false; }
        }
        return true;
    }

    /** A perimeter joined to one inner contour, or just a centre fan when the surface is already level. */
    private static List<Face> basinFaces(Vector3[] boundary, Vector3 anchor, boolean level, List<Integer> perimeter,
          int innerSamples, float inward) {
        List<Face> sparse = new ArrayList<>();
        if (level) {
            for (int i = 0; i < perimeter.size(); i++) {
                int at = perimeter.get(i), next = perimeter.get((i + 1) % perimeter.size());
                sparse.add(new Face(anchor, boundary[at], boundary[next], Finish.BED, at / SHORE_SEGMENTS));
            }
        } else {
            Vector3[] floor = new Vector3[innerSamples];
            float scale = 1 - PLATEAU * inward;
            int stride = boundary.length / innerSamples;
            for (int i = 0; i < innerSamples; i++) {
                Vector3 rim = boundary[i * stride];
                floor[i] = new Vector3(anchor.x + (rim.x - anchor.x) * scale,
                      anchor.y + (rim.y - anchor.y) * scale, anchor.z);
            }
            int outer = 0, inner = 0;
            while (outer < perimeter.size() || inner < floor.length) {
                int at = perimeter.get(outer % perimeter.size());
                int next = outer + 1 < perimeter.size() ? perimeter.get(outer + 1) : boundary.length;
                // Join each half of a curved bank to its nearer inner corner. A one-sided fan would
                // pull the shallow tip diagonally across the channel, even under a level water surface.
                float through = (inner + .5f) * stride;
                if (outer < perimeter.size() && (inner == floor.length || next <= through)) {
                    sparse.add(new Face(boundary[at], boundary[next % boundary.length], floor[inner % innerSamples],
                          Finish.BED, at / SHORE_SEGMENTS));
                    outer++;
                } else {
                    sparse.add(new Face(boundary[at], floor[(inner + 1) % innerSamples], floor[inner % innerSamples],
                          Finish.BED, inner * 6 / innerSamples));
                    inner++;
                }
            }
            for (int i = 0; i < innerSamples; i++) {
                sparse.add(new Face(anchor, floor[i], floor[(i + 1) % innerSamples], Finish.BED,
                      i * 6 / innerSamples));
            }
        }
        // A deeply concave mouth can reach inside the proposed floor. Keep its radial construction in that case.
        return sparse.stream().anyMatch(face -> upward(face) <= 0) ? null : sparse;
    }

    /** Keep only rings needed to describe the bed's profile, with every boundary sample and radial seam intact. */
    private void simplifyBed(Vector3[][] rings, int[] bandEnds, Vector3 anchor) {
        // Less than a fifth of a pixel at the default refinement thresholds; independent of board dimensions.
        float tolerance = BoardGeometry.width() / switch (lod) {
            case MEDIUM -> 512;
            case COARSE -> 128;
            default -> 32;
        };
        List<Face> simplified = new ArrayList<>();
        for (int outer = 0; outer < rings.length;) {
            int inner = rings.length;
            while (inner > outer + 1 && !bedBandFits(rings, outer, inner, anchor, tolerance)) { inner--; }
            if (inner == outer + 1 && inner < rings.length) {
                simplified.addAll(faces.subList(bandEnds[outer], bandEnds[inner]));
            } else {
                for (int i = 0; i < rings[outer].length; i++) {
                    int j = (i + 1) % rings[outer].length;
                    Vector3 a = rings[outer][i], b = rings[outer][j];
                    Vector3 c = inner == rings.length ? anchor : rings[inner][j];
                    simplified.add(new Face(a, b, c, Finish.BED, i / SHORE_SEGMENTS));
                    if (inner < rings.length) {
                        simplified.add(new Face(a, c, rings[inner][i], Finish.BED, i / SHORE_SEGMENTS));
                    }
                }
            }
            outer = inner;
        }
        if (simplified.size() < interiorTo - bandEnds[0]) { renderBed = simplified; }
    }

    /**
     * Each old radial strip lies inside the proposed quad (or centre fan). Bound both proposed triangle planes
     * over every old vertex, even outside the triangle: linear interpolation then also bounds the error where
     * their diagonals cross. This conservative check avoids accepting a saddle just because its corners match.
     */
    private static boolean bedBandFits(Vector3[][] rings, int outer, int inner, Vector3 anchor, float tolerance) {
        Vector3 first = new Vector3(), second = new Vector3();
        for (int i = 0; i < rings[outer].length; i++) {
            int j = (i + 1) % rings[outer].length;
            Vector3 a = rings[outer][i], b = rings[outer][j];
            Vector3 c = inner == rings.length ? anchor : rings[inner][j];
            first.set(b).sub(a).crs(second.set(c).sub(a));
            if (first.z <= 0) { return false; }
            first.scl(1 / first.z);
            if (inner < rings.length) {
                Vector3 d = rings[inner][i];
                second.set(c).sub(a).crs(d.x - a.x, d.y - a.y, d.z - a.z);
                if (second.z <= 0) { return false; }
                second.scl(1 / second.z);
            } else { second.set(first); }
            for (int k = outer; k <= Math.min(inner, rings.length - 1); k++) {
                for (int side = 0; side < 2; side++) {
                    Vector3 p = rings[k][side == 0 ? i : j];
                    float dx = p.x - a.x, dy = p.y - a.y, dz = p.z - a.z;
                    if (Math.abs(first.x * dx + first.y * dy + dz) > tolerance
                          || Math.abs(second.x * dx + second.y * dy + dz) > tolerance) { return false; }
                }
            }
        }
        return true;
    }

    /**
     * A deep, level pool covers its whole bed. At a full-width fall the sheet's horizontal approach
     * fills the gap between the pool mesh and the crest. Clipping that bed to the pool mesh alone
     * leaves a dry stripe under the water. Narrow mouths can have exposed shoulders.
     */
    boolean bedUnderLevelWater() {
        return tile.waterDepth() > 0 && !tile.frozen() && !tile.liquid().molten() && !gradedWater
              && waterContacts.isEmpty() && (waterfalls.isEmpty() || !farHex && tile.waterDepth() >= 2);
    }

    /** The caller owns the supplied bed list; canonical faces remain available for normal and depth sampling. */
    List<Face> renderBed(List<Face> canonical) {
        if (renderBed != null) { return new ArrayList<>(renderBed); }
        if (tile.liquid().molten() && !tile.frozen()) {
            // Lava is opaque. Remove only triangles wholly covered by one drawn lava triangle, including shared
            // shore vertices at equal height; keep crest geometry outside it. Picking retains the sparse bed.
            List<Face> visible = new ArrayList<>(canonical);
            visible.removeIf(face -> {
                for (Face top : waterFaces) {
                    if (top.height(face.a().x, face.a().y, 0) >= face.a().z
                          && top.height(face.b().x, face.b().y, 0) >= face.b().z
                          && top.height(face.c().x, face.c().y, 0) >= face.c().z) { return true; }
                }
                return false;
            });
            return visible;
        }
        return canonical;
    }

    /**
     * How steeply a bed falls under its bank (-.7 gentle to 1 steep), from how many levels the land beside rises above the
     * water ({@code rise}; NaN where no bank meets it, as between two water hexes) and the water's depth in levels:
     * steeply under higher ground and in deep water, gently off land at the water's own level, where shallows reach out.
     */
    static float bankSteep(float rise, float waterDepth) {
        float land = Float.isNaN(rise) ? 0 : rise > 0 ? .4f + .3f * rise : rise == 0 ? -.6f : 0;
        return Math.clamp(land + .25f * (waterDepth - 1), -.7f, 1);
    }

    /** How far down a bed is at {@code x} of its fall from rim (0) to floor (1), as steeply as {@link #bankSteep}. */
    static float descend(float x, float steep) {
        return steep >= 0 ? 1 - (float) Math.pow(1 - x, 1 + 2 * steep) : (float) Math.pow(x, 1 - 1.5f * steep);
    }

    static float shallowBed(float bed, float x, float y, float weight) {
        float bar = BoardRelief.smooth((meander(x, y, 9.7f) + .15f) / .5f);
        return Math.max(bed - 2.5f * BoardGeometry.hexScale() * bar * weight, -.6f * BoardGeometry.hexScale());
    }

    /** A value given per edge at waterline point {@code index}, blended over each corner so no crease shows there. */
    private static float alongBanks(float[] perEdge, int index) {
        int edge = index / SHORE_SEGMENTS;
        float f = index % SHORE_SEGMENTS / (float) SHORE_SEGMENTS, own = perEdge[edge];
        return f < .5f ? BoardRelief.lerp((perEdge[(edge + 5) % 6] + own) / 2, own, 2 * f)
              : BoardRelief.lerp(own, (own + perEdge[(edge + 1) % 6]) / 2, 2 * f - 1);
    }

    /** Smooth world noise, roughly in [-1, 1], for banks and beds: swells of about 12 m with 4 m detail. */
    static float meander(float x, float y, float seed) {
        float m = BoardRelief.metres(1);
        return .7f * BoardRelief.gradient(x / (12 * m) + seed, y / (12 * m) - seed)
              + .3f * BoardRelief.gradient(x / (4 * m) - seed, y / (4 * m) + seed);
    }

    private BoardScene.Tile neighbor(BoardScene scene, int edge) {
        return scene.neighbor(tile, BoardGeometry.edgeDirection(edge));
    }

    /** Water depth of a liquid tile, from its surface to its bed. */
    private static float depth(BoardScene.Tile tile) {
        return BoardGeometry.waterZ(tile) - BoardGeometry.groundZ(tile);
    }

    /**
     * Mean depth of the connected water around the corner where edge {@code index} starts. Ice does not change a bed:
     * frozen and open water at one level join alike, so every bed round the corner meets at the same depth. Molten
     * beds join only at their own level.
     */
    private float cornerDepth(BoardScene scene, int index) {
        boolean molten = form.liquid().molten();
        List<BoardScene.Tile> joined = corner(scene, index, (a, b) -> a.joins(b)
              && (a.elevation() == b.elevation() || !molten && waterSlope(a, b)));
        float sum = 0;
        int low = form.elevation(), high = low;
        for (BoardScene.Tile other : joined) {
            sum += depth(other);
            low = Math.min(low, other.elevation());
            high = Math.max(high, other.elevation());
        }
        if (high - low >= 3) { return Math.min(sum / joined.size(), LIP_DEPTH * BoardGeometry.hexScale()); }
        return sum / joined.size();
    }

    /**
     * An open mouth's bed at p: its middle depth, easing over a third of the mouth to the depth at either end. The
     * profile is symmetric in its ends, so both hexes of the mouth evaluate the same points to the same heights.
     */
    private static float mouthDepth(Vector3 p, Vector3 a, float atA, Vector3 b, float atB, float middle) {
        float reach = Math.max((float) Math.hypot(b.x - a.x, b.y - a.y) / 3, .001f);
        return middle + (atA - middle) * ease((float) Math.hypot(p.x - a.x, p.y - a.y) / reach)
              + (atB - middle) * ease((float) Math.hypot(p.x - b.x, p.y - b.y) / reach);
    }

    /** 1 at 0, easing smoothly down to 0 at 1 and beyond. */
    private static float ease(float x) {
        float t = Math.clamp(x, 0, 1);
        return 1 - t * t * (3 - 2 * t);
    }

    /**
     * The crest's normal where falling edge {@code edge} meets edge {@code side}, when a fall of the same drop carries
     * on there; null where the end is free. On a prow, where this pool falls on over {@code side} into connected water
     * at the same level, it bisects the two edges. In a valley, where the neighbouring pool across {@code side}, at
     * this pool's level, falls into the same lower pool, it runs on along the edge the two pools share: both pools see
     * that edge alike, so their crests meet exactly on it and neither passes inside the other's hex.
     */
    private Vector3 join(BoardScene scene, float[] shore, float[] lip, int edge, int side) {
        BoardScene.Tile below = neighbor(scene, edge), beside = neighbor(scene, side);
        // Falls off the board's edge over two edges of this pool run on round the corner between them, as a prow.
        if (below == null || beside == null) {
            return below == null && beside == null && lip[side] > 0 ? edgeOutward(edge).add(edgeOutward(side)).nor()
                  : null;
        }
        if (lip[side] > 0) {
            return beside.elevation() == below.elevation() && beside.joins(below)
                  ? edgeOutward(edge).add(edgeOutward(side)).nor() : null;
        }
        if (shore[side] != 0 || beside.elevation() != form.elevation() || beside.frozen() != form.frozen()
              || !beside.joins(below)) { return null; }
        boolean before = side == (edge + 5) % 6;
        Vector3 corner = before ? corners[edge] : corners[side];
        return new Vector3(corner).sub(before ? corners[side] : corners[(side + 1) % 6]).nor();
    }

    /** Outward normal of one edge: away from this hex. */
    private Vector3 edgeOutward(int edge) {
        return edgeInward(edge).scl(-1);
    }

    /** The crest a fall of this pool pours over. */
    Crest crest(Side fall) {
        return crests[fall.edge()];
    }

    /** The actual top of the cliff under a column, including the straight spans between rock samples. */
    Vector3 sill(Side fall, float s) {
        float column = s * SHORE_SEGMENTS;
        int i = Math.min((int) column, SHORE_SEGMENTS - 1);
        int at = fall.edge() * SHORE_SEGMENTS + i;
        return new Vector3(bedOutline[at]).lerp(bedOutline[(at + 1) % bedOutline.length], column - i);
    }

    boolean fallRock(Face face) {
        return face.finish() == Finish.OUTCROP && face.landEdge() >= 0 && crests[face.landEdge()] != null;
    }

    /** A waterfall can land beside a sloping stream; sample that same receiving surface for its sheet and spray. */
    float receivingHeight(Side fall, float x, float y) {
        BoardScene.Tile other = neighbor(scene, fall.edge());
        if (other == null) { return fall.lowA(); }
        if (other.frozen()) {
            return tile.frozen() || tile.liquid().molten() ? BoardGeometry.surfaceZ(other) : BoardGeometry.waterZ(other);
        }
        if (receivingWater[fall.edge()] == null) {
            receivingWater[fall.edge()] = new BoardSurface(scene, other, false, lod);
        }
        return receivingWater[fall.edge()].waterHeight(x, y);
    }

    /** Whether the end of a fall carries on into another fall's sheet, so that end is not a free side. */
    boolean fallJoins(Side fall, boolean atA) {
        return (atA ? joinA : joinB)[fall.edge()] != null;
    }

    /** Radius of the curve where a fall leaves the upper surface, bounded by half the drop and one hex width. */
    static float fallLip(float surface, float bottom) {
        return Math.min(Math.max(0, surface - bottom) * FALL_LIP_DROP, FALL_LIP_WIDTH * BoardGeometry.width());
    }

    /** Inward normal of one edge: the direction a falling mouth pulls its water back from the shared edge. */
    private Vector3 edgeInward(int edge) {
        return new Vector3(corners[(edge + 1) % 6]).sub(corners[edge]).crs(Vector3.Z).nor().scl(-1);
    }

    /**
     * Pull the water surface back from each crest along its normal, leaving the lip's room for the sheet to fill. A
     * corner where two falls meet recedes along the normal both crests share there, which is where both pulled-back
     * edges and both sheets meet, whether the other fall is this pool's or the neighbouring one's.
     */
    private Vector3[] pulledBack(Vector3[] crestLine, float[] lip) {
        Vector3[] result = crestLine.clone();
        for (int index = 0; index < crestLine.length; index++) {
            int edge = index / SHORE_SEGMENTS, previous = (edge + 5) % 6;
            // An anchor also ends the previous edge, whose crest ends there too.
            boolean anchor = index % SHORE_SEGMENTS == 0;
            Crest crest = crests[edge];
            int lipEdge = edge;
            float s = index % SHORE_SEGMENTS / (float) SHORE_SEGMENTS;
            if (crest == null && anchor && crests[previous] != null) {
                crest = crests[previous];
                lipEdge = previous;
                s = 1;
            }
            if (crest != null) {
                result[index] = new Vector3(crestLine[index])
                      .mulAdd(crest.normal(s), -lipWidth(lipEdge, s,
                            anchor ? Math.max(lip[edge], lip[previous]) : lip[edge]));
            }
        }
        return result;
    }

    /** At a free bank the lip narrows to its anchor, so pulling it back cannot cross the adjoining shoreline. */
    float lipWidth(int edge, float s, float width) {
        if (joinA[edge] == null && joinB[edge] == null) {
            width = Math.min(width, .15f * crests[edge].chord());
        }
        return width * (joinA[edge] == null ? BoardRelief.smooth(s / .2f) : 1)
              * (joinB[edge] == null ? BoardRelief.smooth((1 - s) / .2f) : 1);
    }

    boolean quenches(int edge) { return !columns && !farHex && relief.quenches(edge); }

    private Vector3 shoreLip(Vector3 waterline, Vector3 boundary, int index) {
        // The bank's width is horizontal, just as BoardRelief.stub measures it. A descending stream can put its
        // waterline far below the corner; counting that height shortened the rim used to close its side walls.
        float distance = (float) Math.hypot(boundary.x - waterline.x, boundary.y - waterline.y);
        float fraction = Math.min(1, BoardRelief.SHORE_LIP * BoardGeometry.hexScale() / Math.max(distance, .0001f));
        Vector3 lip = new Vector3(waterline).lerp(boundary, fraction);
        boolean graded = !form.liquid().molten();
        if (index % SHORE_SEGMENTS == 0) {
            int edge = index / SHORE_SEGMENTS, before = (edge + 5) % 6;
            graded = relief.sharedStreamBank(edge) || graded
                  && (!mouth(edge) || relief.gradedBankMouth(edge, edge))
                  && (!mouth(before) || relief.gradedBankMouth(before, edge));
        }
        // The wall snapshot precedes sculpting: its mouth ends must follow the same grade as the rendered bank.
        lip.z = graded ? center.z - (center.z - waterline.z) * (1 - fraction) : center.z;
        return lip;
    }

    /**
     * The waterline: where this hex's shore (see {@link #wet}) turns from water to land, inside its outline as the
     * shore moves its corners. Open mouths run straight between their ends, which both hexes of a mouth place alike
     * (see {@link #mouthEnd}); along the banks the line lies where the shore turns on the way out from the hex centre
     * toward the outline, so it stays star-shaped round the centre and the bed's rings never fold.
     */
    private Vector3[] shoreline(BoardScene scene, float[] inset, float[] rise, boolean[] plunge, float z) {
        float scale = BoardGeometry.hexScale();
        shoreCorners = new Vector3[6];
        for (int k = 0; k < 6; k++) { shoreCorners[k] = moved(k); }
        // Keep a bank beside land at the water's level, a beach beside walls and lower land, and the slope's reach
        // plus a wet margin beside a slope up from the water, which runs on under it to the bed. Keep clear of the
        // corners the land rounds into the hex too.
        banks = new ArrayList<>(12);
        for (int k = 0; k < 6; k++) {
            Vector3 a = shoreCorners[k], b = shoreCorners[(k + 1) % 6];
            // A separated side keeps no bank of its own: its land is the strip in the shore field, which stops short of a free end.
            BoardScene.Tile across = neighbor(scene, k);
            if (inset[k] > 0 && (across == null || !across.liquid().connects(form.liquid()))) {
                float width = relief.slope(k) || rise[k] != 0 ? inset[k] : SHORE_BANK * scale;
                Vector3 inward = new Vector3(b).sub(a).crs(Vector3.Z).nor().scl(-1);
                banks.add(new Bank(a.x, a.y, inward.x, inward.y, width));
            }
            float in = relief.cornerInset(k);
            if (in > 0) {
                Vector3 corner = shoreCorners[k];
                Vector3 inward = new Vector3(center.x - corner.x, center.y - corner.y, 0).nor();
                banks.add(new Bank(corner.x, corner.y, inward.x, inward.y, in + HUG * scale));
            }
        }
        Vector3[] anchors = new Vector3[6];
        for (int k = 0; k < 6; k++) {
            int before = (k + 5) % 6, next = (k + 1) % 6;
            boolean in = inset[before] == 0, out = inset[k] == 0;
            if (canal && in != out) {
                // A canal's mouth spans its channel's width about the edge's middle.
                anchors[k] = canalMouth(in ? before : k, k, CANAL_HALF);
            } else if (canal && !in && !out) {
                anchors[k] = along(shoreCorners[k], plunge);
            } else if (relief.wetCliffCorner(k) || !in && !out && (relief.wetCliff(before) || relief.wetCliff(k))) {
                // A beach ending against a cliff tapers to the shared rock seam, not to a freestanding sand shelf.
                anchors[k] = relief.seam(k, k, 0);
            } else if (BoardConcrete.concreteBank(scene, form, before) || BoardConcrete.concreteBank(scene, form, k)) {
                // A poured edge meets the water directly. No beach setback, rounded corner or natural shore field.
                anchors[k] = new Vector3(shoreCorners[k]);
            } else if (in && out || in != out && stripTip(scene, k, in)) {
                openEnds |= !in || !out;
                anchors[k] = new Vector3(shoreCorners[k]);
            } else if (in || out) {
                int other = in ? before : next, mouth = in ? before : k;
                float end = mouthEnd(k, other, plunge[mouth]);
                anchors[k] = new Vector3(shoreCorners[k]).lerp(shoreCorners[other], end);
                // Across the mouth, onto the seam the relief lays there, which bends where steps through the corner
                // move it; along it, where the mouth ends.
                Vector3 across = new Vector3(shoreCorners[other]).sub(shoreCorners[k]).crs(Vector3.Z).nor();
                anchors[k].mulAdd(across, new Vector3(relief.seam(mouth, k, end)).sub(anchors[k]).dot(across));
            } else {
                // Between two banks, where the shore turns on the way out to the corner; the banks' own limits stop it
                // short of the corner where the water would run on past them.
                anchors[k] = along(shoreCorners[k], plunge);
            }
            anchors[k].z = z;
        }
        Vector3[] result = new Vector3[6 * SHORE_SEGMENTS];
        // Bridge footings are fitted to the original shoreline on both sides of their crossing.
        boolean erodible = !canal && form.water() && WaterField.palette(form.liquid()) == WaterField.CLEAR
              && !keepsDistant(scene, tile);
        for (int edge = 0; edge < 6; edge++) {
            int next = (edge + 1) % 6;
            boolean earthen = erodible && inset[edge] > 0 && rise[edge] == 0 && !relief.slope(edge)
                  && BoardSurfaceBlend.natural(neighbor(scene, edge));
            Vector3[] bank = inset[edge] == 0 || !canal && (relief.wetCliff(edge) || BoardConcrete.concreteBank(scene, form, edge))
                  ? null : bank(anchors[edge], anchors[next], plunge, edge, earthen);
            // Across a canal's mouth its floor runs out to the edge between its linings, which meet the next canal's.
            boolean lined = canal && bank == null && (anchors[edge].dst2(shoreCorners[edge]) > 1e-6f
                  || anchors[next].dst2(shoreCorners[next]) > 1e-6f);
            Vector3 cliffA = relief.wetCliff(edge) ? relief.seam(edge, edge, 0) : null;
            Vector3 cliffB = cliffA == null ? null : relief.seam(edge, next, 0);
            boolean quench = bank != null && quenches(edge);
            for (int segment = 0; segment < SHORE_SEGMENTS; segment++) {
                Vector3 point = bank != null ? bank[segment] : !lined || segment == 0 ? mouthPoint(anchors[edge], anchors[next], segment)
                      : canalMouthPoint(edge, segment);
                if (cliffA != null) {
                    // Follow the rock's curve, retaining the common mouth ends where a cliff changes into a bank.
                    point.add(relief.seam(edge, edge, segment / (float) SHORE_SEGMENTS)
                          .sub(mouthPoint(cliffA, cliffB, segment)));
                }
                if (quench && segment > 0) {
                    var seam = relief.quenchRim(edge, segment);
                    float scaleMetres = BoardRelief.metres(2);
                    float grain = BoardRelief.noise(seam.x / scaleMetres, seam.y / scaleMetres);
                    seam.mulAdd(edgeInward(edge), BoardRelief.metres(.085f + .27f * grain));
                    float margin = Math.min(segment, SHORE_SEGMENTS - segment) / (float) QUENCH_MARGIN;
                    point.lerp(seam, BoardRelief.smooth(margin));
                }
                point.z = z;
                result[edge * SHORE_SEGMENTS + segment] = point;
            }
        }
        return result;
    }

    /**
     * A bank's waterline from {@code from} to the next bank's or mouth's end {@code to}, as {@link #SHORE_SEGMENTS}
     * points spaced evenly along it, the first at {@code from}: traced out along bearings turning evenly round the
     * centre, so it follows the shore however far past the corners its ends lie, then spaced by length, so it keeps its
     * points where the shore runs out nearly along those bearings, as beside a mouth that bends into the hex.
     */
    private Vector3[] bank(Vector3 from, Vector3 to, boolean[] plunge, int edge, boolean earthen) {
        int fine = SHORE_SEGMENTS;
        float start = bearing(from), turn = bearing(to) - start;
        if (turn <= 0) { turn += 2 * (float) Math.PI; }
        Vector3[] trace = new Vector3[fine + 1];
        float[] length = new float[fine + 1];
        trace[0] = from;
        trace[fine] = to;
        Vector3 rawFrom = along(outlinePoint(start), plunge), rawTo = along(outlinePoint(start + turn), plunge);
        float fromOffset = radius(from) - radius(rawFrom), toOffset = radius(to) - radius(rawTo);
        Vector3 fromNormal = bankNormal(from, (edge + 5) % 6), toNormal = bankNormal(to, (edge + 1) % 6);
        boolean fromCliff = relief.wetCliff((edge + 5) % 6), toCliff = relief.wetCliff((edge + 1) % 6);
        float scour = 0;
        if (earthen && !fromCliff && !toCliff) {
            // One shallow bow per reach. The chord bounds its curvature even on a short inside turn.
            // Ice and water must follow the same contour when the river freezes.
            float span = 2 * BoardRelief.metres(8);
            float drift = BoardRelief.gradient((from.x + to.x) / span, (from.y + to.y) / span);
            // The one bank between two mouths is the inside of a turn. Extend its bar into the slower water.
            boolean inside = Integer.bitCount(openMouths) == 2 && mouth((edge + 5) % 6) && mouth((edge + 1) % 6);
            float limit = Math.min(BoardRelief.metres(1.6f), .085f * from.dst(to));
            scour = limit * (drift - (inside ? 1.1f : 0));
        }
        for (int i = 1; i <= fine; i++) {
            if (i < fine) {
                float t = BoardRelief.smooth(i / (float) fine);
                Vector3 limit = outlinePoint(start + turn * t);
                trace[i] = along(limit, plunge);
                float rawRadius = radius(trace[i]);
                // Meet a mouth with the same tangent from both hexes. Correcting only its radius misses cases where
                // the raw trace follows the hex edge past the fixed opening, then doubles back into a pointed bank.
                float fromCorrection = fromNormal == null ? fromOffset
                      : bankJoin(from, fromNormal, limit, rawRadius, fromOffset);
                float toCorrection = toNormal == null ? toOffset
                      : bankJoin(to, toNormal, limit, rawRadius, toOffset);
                float outerRadius = radius(limit);
                if (fromCliff || toCliff) {
                    // A fixed wall endpoint must not push the natural shore onto the straight hex edge or beneath
                    // the neighbouring grass. Taper within the actual relief boundary, which also builds the top.
                    outerRadius = Math.min(outerRadius, relief.bankRadius(center, limit));
                    float room = Math.max(0, outerRadius - rawRadius);
                    if (fromCliff) { fromCorrection = Math.min(fromCorrection, room); }
                    if (toCliff) { toCorrection = Math.min(toCorrection, room); }
                }
                float correction = fromCorrection * ease(2 * t) + toCorrection * ease(2 * (1 - t));
                float core = Math.min(rawRadius, (form.waterDepth() > 0 ? 12 : 4) * BoardGeometry.hexScale());
                float radius = Math.min(outerRadius, Math.max(core, rawRadius + correction));
                if (scour != 0 && outerRadius > core) {
                    // Keep the banks clear of both the core and the land. Preserve the shared mouth tangents.
                    float taper = 4 * t * (1 - t);
                    radius += Math.clamp(scour, .65f * (core - radius), .65f * (outerRadius - radius)) * taper * taper;
                }
                trace[i].sub(center).scl(radius / rawRadius).add(center);
            }
            length[i] = length[i - 1] + (float) Math.hypot(trace[i].x - trace[i - 1].x, trace[i].y - trace[i - 1].y);
        }
        Vector3[] result = new Vector3[SHORE_SEGMENTS];
        result[0] = new Vector3(from);
        for (int segment = 1, i = 0; segment < SHORE_SEGMENTS; segment++) {
            float wanted = length[fine] * segment / SHORE_SEGMENTS;
            while (i < fine - 1 && length[i + 1] < wanted) { i++; }
            float span = length[i + 1] - length[i], f = span > 0 ? (wanted - length[i]) / span : 0;
            result[segment] = new Vector3(trace[i]).lerp(trace[i + 1], f);
        }
        return result;
    }

    /** A margin-limited opening shares a bank tangent perpendicular to its seam. Natural shores keep their curve. */
    private Vector3 bankNormal(Vector3 point, int edge) {
        // A separated side's free end leaves the side on its own nose: no bank runs in from the mouth there.
        if (!mouth(edge) || shore(point.x, point.y) <= .25f * BoardGeometry.hexScale()
              || openEnds && relief.stripLand(point.x, point.y) == 0) { return null; }
        return new Vector3(shoreCorners[(edge + 1) % 6]).sub(shoreCorners[edge]);
    }

    /** A local tangent blend at a mouth, preserving the bed's non-crossing radial rings. */
    private float bankJoin(Vector3 end, Vector3 normal, Vector3 limit, float rawRadius, float offset) {
        float denominator = (limit.x - center.x) * normal.x + (limit.y - center.y) * normal.y;
        float numerator = (end.x - center.x) * normal.x + (end.y - center.y) * normal.y;
        if (Math.abs(denominator) < 1e-6f || numerator * denominator <= 0) { return offset; }
        float correction = radius(limit) * numerator / denominator - rawRadius;
        float bend = correction - offset;
        float width = SHORE_BANK * BoardGeometry.hexScale();
        // Keep ordinary mouth curves intact, but limit an infinite tangent that would pull the bank into the channel.
        // The excess bends smoothly toward one more bank width, without clipping the shared endpoint tangent.
        float excess = Math.abs(bend) - 2 * width;
        if (excess <= 0) { return correction; }
        return offset + Math.copySign(2 * width + width * (excess / (width + excess)), bend);
    }

    private float radius(Vector3 point) {
        return (float) Math.hypot(point.x - center.x, point.y - center.y);
    }

    /** The bearing of p from the hex centre, in radians. */
    private float bearing(Vector3 p) {
        return (float) Math.atan2(p.y - center.y, p.x - center.x);
    }

    /** Where the way out from the hex centre at {@code bearing} meets the outline as the shore moves its corners. */
    private Vector3 outlinePoint(float bearing) {
        float dx = (float) Math.cos(bearing), dy = (float) Math.sin(bearing), nearest = Float.POSITIVE_INFINITY;
        for (int k = 0; k < 6; k++) {
            Vector3 a = shoreCorners[k], b = shoreCorners[(k + 1) % 6];
            float ex = b.x - a.x, ey = b.y - a.y, denominator = dx * ey - dy * ex;
            if (Math.abs(denominator) < 1e-9f) { continue; }
            float qx = a.x - center.x, qy = a.y - center.y;
            float s = (qx * ey - qy * ex) / denominator, u = (qx * dy - qy * dx) / denominator;
            if (s > 0 && u >= -.00001f && u <= 1.00001f) { nearest = Math.min(nearest, s); }
        }
        return new Vector3(center.x + dx * nearest, center.y + dy * nearest, center.z);
    }

    /**
     * Point {@code segment} of an open mouth from {@code a} to {@code b}, laid out from the end both hexes of the mouth
     * order first, so they compute the bit-identical point.
     */
    /** A canal mouth's points past its first end: on the floor, from one lining's foot to the other's. */
    private Vector3 canalMouthPoint(int edge, int segment) {
        float floor = canalFloor() / BoardGeometry.hexScale();
        Vector3 a = canalMouth(edge, edge, floor), b = canalMouth(edge, (edge + 1) % 6, floor);
        boolean forward = a.x < b.x || a.x == b.x && a.y < b.y;
        float t = (segment - 1) / (float) (SHORE_SEGMENTS - 2);
        return forward ? new Vector3(a).lerp(b, t) : new Vector3(b).lerp(a, 1 - t);
    }

    private static Vector3 mouthPoint(Vector3 a, Vector3 b, int segment) {
        boolean forward = a.x < b.x || a.x == b.x && a.y < b.y;
        return forward ? new Vector3(a).lerp(b, segment / (float) SHORE_SEGMENTS)
              : new Vector3(b).lerp(a, (SHORE_SEGMENTS - segment) / (float) SHORE_SEGMENTS);
    }

    /**
     * Whether the bank beside a mouth at corner k is a separated side with open water round its end ({@code mouthBefore}:
     * the mouth is the edge before k). Its strip of land stops short of the corner, so all three hexes keep their mouths
     * running on to the corner itself.
     */
    private boolean stripTip(BoardScene scene, int k, boolean mouthBefore) {
        BoardScene.Tile bank = neighbor(scene, mouthBefore ? k : (k + 5) % 6);
        BoardScene.Tile mouth = neighbor(scene, mouthBefore ? (k + 5) % 6 : k);
        return bank != null && mouth != null && bank.liquid().connects(form.liquid()) && bank.joins(mouth);
    }

    /**
     * Where an open mouth beside a bank ends, as the fraction of the mouth from corner k toward corner {@code other},
     * as the shore moves both: where the shore field turns to land on the way out from the mouth's middle toward k,
     * but no nearer k than {@link #mouthLimit} allows. Both hexes of the mouth compute it from the same corners and the
     * same field, so they end the mouth at the same point.
     */
    private float mouthEnd(int k, int other, boolean plunge) {
        Vector3 c = shoreCorners[k], o = shoreCorners[other];
        float least = mouthLimit(k, plunge) / c.dst(o);
        float mx = (c.x + o.x) / 2, my = (c.y + o.y) / 2;
        float seed = .5f;
        if (shore(mx, my) <= 0 && !form.liquid().molten()) {
            // A narrow curved stream can cross the side away from its midpoint. Find its wet centre, using the
            // same sampling order from either hex, before tracing toward either bank.
            boolean forward = c.x < o.x || c.x == o.x && c.y < o.y;
            Vector3 a = forward ? c : o, b = forward ? o : c;
            float best = 0;
            for (int i = 1; i < 96; i++) {
                float s = i / 96f, x = a.x + (b.x - a.x) * s, y = a.y + (b.y - a.y) * s;
                float wet = shore(x, y);
                if (wet <= best) { continue; }
                best = wet;
                mx = x;
                my = y;
                seed = forward ? s : 1 - s;
            }
        }
        // Fixed banks can make the field dry even between connected water hexes. Keep their opening instead of
        // tracing from land, which would collapse both mouth ends onto its midpoint.
        if (shore(mx, my) <= 0) { return least; }
        float dry = firstDry(mx, my, c.x + (o.x - c.x) * least, c.y + (o.y - c.y) * least, null);
        return dry < 0 ? least : seed - dry * (seed - least);
    }

    /**
     * How near corner k, as the shore moves it, an open mouth beside a bank may end, in world units along the mouth:
     * a bank and a unit short of a corner the shore moves at the water's level, a wet margin beyond the steps through
     * a corner where the land rises; at a corner that stays put four units less land than a beach (below a fall,
     * nearly at the corner, so the whole sheet lands in water), and beyond whatever steps through it reach into the
     * mouth.
     */
    private float mouthLimit(int k, boolean plunge) {
        float scale = BoardGeometry.hexScale(), reach = relief.cornerReach(k);
        // Water needs room for the whole sheet. Lava contracts into streams, so leave the bank at the
        // foot of the cliff instead of projecting two triangular corners of melt under the free sides.
        float cut = plunge ? (form.liquid().molten() ? HUG : PLUNGE_OPENING) : MOUTH_OPENING;
        float opening = (BEACH - cut) * scale * 1.1547005f;
        // Past a bank a deck has moved, a riverside's width across the corner, so the shore runs out to the mouth's end
        // without crossing the bank; elsewhere over lower land as at a corner that stays.
        if (relief.bayAt(k)) { return reach + BEACH * scale * 1.1547005f; }
        if (relief.overLand(k)) { return reach + opening; }
        if (shoreCorners[k].equals(corners[k])) { return Math.max(opening, reach + HUG * scale); }
        return reach > 0 ? reach + HUG * scale : (SHORE_BANK + 1) * scale;
    }

    /**
     * Where the water ends on the way from the hex centre out to {@code target} on the outline: the first point where
     * this hex's shore turns to land; the target itself if it never does.
     */
    private Vector3 along(Vector3 target, boolean[] plunge) {
        float dry = firstDry(center.x, center.y, target.x, target.y, plunge);
        return dry < 0 ? new Vector3(target) : new Vector3(center).lerp(target, dry);
    }

    /**
     * Where the way from (ax, ay) to (bx, by) first turns to land, as a fraction of it, or -1 if it never does: by the
     * shore field alone without {@code plunge}, else by this hex's shore ({@link #wet}). Even steps find the first dry
     * one, and halvings the turn within it.
     */
    private float firstDry(float ax, float ay, float bx, float by, boolean[] plunge) {
        float dx = bx - ax, dy = by - ay, lo = 0, hi = -1;
        for (int i = 1; i <= SHORE_STEPS && hi < 0; i++) {
            float s = i / (float) SHORE_STEPS;
            if (plunge == null ? shore(ax + dx * s, ay + dy * s) <= 0 : wet(ax + dx * s, ay + dy * s, plunge) <= 0) {
                lo = (i - 1) / (float) SHORE_STEPS;
                hi = s;
            }
        }
        if (hi < 0) { return -1; }
        for (int i = 0; i < SHORE_HALVINGS; i++) {
            float s = (lo + hi) / 2;
            if (plunge == null ? shore(ax + dx * s, ay + dy * s) > 0 : wet(ax + dx * s, ay + dy * s, plunge) > 0) {
                lo = s;
            } else {
                hi = s;
            }
        }
        return (lo + hi) / 2;
    }

    /**
     * This hex's shore at (x, y), positive in the water: the shore field, swollen round the foot of each fall that
     * pours into this hex, and inside the banks it keeps, the corners between them rounded over {@link #SHORE_ROUND}.
     */
    private float wet(float x, float y, boolean[] plunge) {
        if (canal) { return canalField(x, y); }
        float scale = BoardGeometry.hexScale(), value = shore(x, y);
        for (int edge = 0; edge < 6; edge++) {
            if (!plunge[edge]) { continue; }
            Vector3 middle = new Vector3(corners[edge]).lerp(corners[(edge + 1) % 6], .5f);
            Vector3 inward = edgeInward(edge);
            float into = (x - middle.x) * inward.x + (y - middle.y) * inward.y;
            // Scour opens a rounded pool downstream of the inlet. At the shared edge it vanishes smoothly,
            // leaving the canonical mouth intact instead of abruptly narrowing the swollen bank there.
            middle.mulAdd(inward, .15f * BoardGeometry.width());
            float d = (float) Math.hypot(x - middle.x, y - middle.y) / (.4f * BoardGeometry.width());
            value += PLUNGE_POOL * scale * (1 - BoardRelief.smooth(d))
                  * BoardRelief.smooth(into / (.12f * BoardGeometry.width()));
        }
        for (Bank bank : banks) {
            value = BoardRelief.smoothMin(value, bank.clearance(x, y), SHORE_ROUND * scale);
        }
        float bank = bankClearance(x, y);
        return Float.isNaN(bank) ? value : BoardRelief.smoothMin(value, bank, SHORE_ROUND * scale);
    }

    /**
     * How far inside a canal's channel (x, y) lies, in world units, negative on its shoulders. Each point belongs to the
     * spoke from the hex's centre to a mouth's middle nearest it in bearing, and lies in that spoke's straight strip of the
     * channel's half-width, which stops that far behind the centre: strips meet in mitred corners, and the next canal meets
     * a mouth at the same width. With no mouth, a hexagonal basin set in from the hex's edges.
     */
    private float canalField(float x, float y) {
        float scale = BoardGeometry.hexScale(), dx = x - center.x, dy = y - center.y, best = Float.NEGATIVE_INFINITY;
        float along = 0, across = 0;
        for (int edge = 0; edge < 6; edge++) {
            Vector3 out = new Vector3(corners[edge]).lerp(corners[(edge + 1) % 6], .5f).sub(center).nor();
            float a = dx * out.x + dy * out.y;
            if (openMouths == 0) {
                best = Math.max(best, a);
            } else if ((openMouths & 1 << edge) != 0) {
                float c = dx * out.y - dy * out.x, bearing = a / Math.max((float) Math.hypot(a, c), 1e-6f);
                if (bearing > best) {
                    best = bearing;
                    along = a;
                    across = Math.abs(c);
                }
            }
        }
        if (openMouths == 0) { return CANAL_BASIN * scale - best; }
        return Math.min(CANAL_HALF * scale - across, along + CANAL_HALF * scale);
    }

    /**
     * Where a canal deck's ramp comes down onto the next hex: the solid ramp's footprint here, from the edge to the deck's
     * level centre and the ramp's half-width either side (BoardBridgeFooting), with the ramp's height at the edge and at its
     * inner end. {@code a}, {@code b}, {@code c}, {@code d} run round it with its inside on their left.
     */
    private record RampCut(int edge, Vector3 a, Vector3 b, Vector3 c, Vector3 d, Vector3 gate, Vector3 inward, float length,
          float low, float high) {
        /** The ramp's plane at (x, y), sunk under its surface by {@link #RAMP_SINK}. */
        float floor(float x, float y) {
            float t = Math.clamp(((x - gate.x) * inward.x + (y - gate.y) * inward.y) / length, 0, 1);
            return low + (high - low) * t - RAMP_SINK * BoardGeometry.hexScale();
        }

        List<Vector3> outline() { return List.of(a, b, c, d); }
    }

    /** Tile pixels a ramp's cut lies under its surface, hidden by the ramp's own block, and inside its rails. */
    private static final float RAMP_SINK = .5f, CUT_INSET = .25f;

    private List<RampCut> rampCuts(BoardScene scene) {
        List<RampCut> result = new ArrayList<>();
        var bridge = BoardBridge.feature(tile);
        if (bridge == null || BoardBridge.family(tile) == BoardBridge.Family.NATURAL) { return result; }
        float scale = BoardGeometry.hexScale(), high = BoardBridge.deckZ(tile);
        for (int edge = 0; edge < 6; edge++) {
            int d = BoardGeometry.edgeDirection(edge);
            BoardScene.Tile next = scene.tile(tile.coords().translated(d));
            if (next == null || !BoardBridge.road(tile, next, d)) { continue; }
            float low = BoardBridge.deckZ(BoardBridge.edgeElevation(tile, next, d));
            if (low >= high - .001f) { continue; }
            // A hair inside the rails' outer faces, which then stand in the concrete instead of sharing a plane with the cut.
            float width = (((tile.deckCorridor().sides() & 1 << d) != 0 ? BoardRoad.CORRIDOR_HALF : BoardRoad.Kind.PAVED.halfWidth)
                  + BoardBridge.SHOULDER - CUT_INSET) * scale;
            Vector3 gate = new Vector3(corners[edge]).lerp(corners[(edge + 1) % 6], .5f);
            gate.z = 0;
            Vector3 inward = new Vector3(center.x - gate.x, center.y - gate.y, 0);
            float length = (1 - BoardRoadGrade.BRIDGE_START) * inward.len();
            inward.nor();
            Vector3 across = new Vector3(-inward.y, inward.x, 0);
            Vector3 a = new Vector3(gate).mulAdd(across, -width), b = new Vector3(gate).mulAdd(across, width);
            Vector3 c = new Vector3(b).mulAdd(inward, length), dd = new Vector3(a).mulAdd(inward, length);
            // Inside on the left of each side.
            boolean ccw = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) > 0;
            result.add(ccw ? new RampCut(edge, a, b, c, dd, gate, inward, length, low, high)
                  : new RampCut(edge, b, a, dd, c, gate, inward, length, low, high));
        }
        return result;
    }

    /**
     * Cuts each of a canal deck's ramps straight into the canal's concrete: its ground and water inside the ramp's
     * footprint give way to a floor under the ramp, and upright faces along the cut join that floor to the ground beside
     * it, down from a shoulder or up from the channel's lining, where the ramp's block stands in the water.
     */
    private List<Face> cutRamps() {
        List<Face> cutWalls = new ArrayList<>();
        for (RampCut cut : deckCuts) {
            List<Vector3> outline = cut.outline();
            List<Face> kept = carve(faces, outline);
            faces.clear();
            faces.addAll(kept);
            List<Face> sheet = tile.frozen() ? iceSlab : waterFaces;
            kept = subtract(sheet, outline, false);
            sheet.clear();
            sheet.addAll(kept);
            List<Vector3> floor = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Vector3 p = outline.get(i), q = outline.get((i + 1) % 4);
                floor.add(new Vector3(p.x, p.y, cut.floor(p.x, p.y)));
                // Across the edge the wall opens instead (openRamps).
                if (i == 0) { continue; }
                // Each edge of the ground lying on the cut's side, in the side's direction, down (or up) to its floor.
                float dx = q.x - p.x, dy = q.y - p.y, length2 = dx * dx + dy * dy;
                List<Vector3[]> rim = new ArrayList<>();
                for (Face face : faces) {
                    if (face.finish() == Finish.ICE) { continue; } // The ramp's wall only joins the lining.
                    Vector3[] corners = { face.a(), face.b(), face.c() };
                    for (int k = 0; k < 3; k++) {
                        Vector3 u = corners[k], v = corners[(k + 1) % 3];
                        float tu = ((u.x - p.x) * dx + (u.y - p.y) * dy) / length2, tv = ((v.x - p.x) * dx + (v.y - p.y) * dy) / length2;
                        if (Math.abs(cross(p, q, u)) < .01f * p.dst(q) && Math.abs(cross(p, q, v)) < .01f * p.dst(q)
                              && Math.min(tu, tv) > -1e-4f && Math.max(tu, tv) < 1 + 1e-4f && Math.abs(tu - tv) * length2 > 1e-8f) {
                            rim.add(tu < tv ? new Vector3[] { u, v } : new Vector3[] { v, u });
                        }
                    }
                }
                int from = faces.size();
                for (Vector3[] segment : rim) { side(cut, segment[0], segment[1]); }
                cutWalls.addAll(faces.subList(from, faces.size()));
            }
            polygon(floor.toArray(Vector3[]::new), Finish.BANK, faces);
        }
        return cutWalls;
    }

    /**
     * An upright face of a cut between two of the ground's points on its side and the cut's floor below or above them,
     * facing whichever way it is seen: into the cut from a shoulder, out of it from the channel. Split where it crosses.
     */
    private void side(RampCut cut, Vector3 a, Vector3 b) {
        Vector3 fa = new Vector3(a.x, a.y, cut.floor(a.x, a.y)), fb = new Vector3(b.x, b.y, cut.floor(b.x, b.y));
        float da = a.z - fa.z, db = b.z - fb.z;
        if (da * db < 0) {
            float t = da / (da - db);
            Vector3 middle = new Vector3(a).lerp(b, t);
            middle.z = cut.floor(middle.x, middle.y);
            side(cut, a, middle);
            side(cut, middle, b);
            return;
        }
        if (da + db >= 0) {
            quad(a, b, fb, fa, Finish.BANK, -1);
        } else {
            quad(b, a, fa, fb, Finish.BANK, -1);
        }
    }

    /**
     * The ground with what lies inside a convex outline (its inside on the left of each side) taken out: every face split
     * along each side's whole line first, so faces on either side of a line meet at the same points, then what lies inside
     * dropped. Points a split puts inside a face take its shading.
     */
    private List<Face> carve(List<Face> source, List<Vector3> outline) {
        List<Face> pieces = new ArrayList<>(source);
        for (int i = 0; i < outline.size(); i++) {
            Vector3 p = outline.get(i), q = outline.get((i + 1) % outline.size());
            List<Face> next = new ArrayList<>(pieces.size() + 16);
            for (Face face : pieces) {
                List<Vector3> triangle = List.of(face.a(), face.b(), face.c());
                List<Vector3> left = BoardTacticalGeometry.clip(triangle, p, q), right = BoardTacticalGeometry.clip(triangle, q, p);
                if (left.size() < 3 || right.size() < 3 || area(left) < 1e-6f || area(right) < 1e-6f) {
                    next.add(face);
                    continue;
                }
                for (List<Vector3> part : List.of(left, right)) {
                    for (Vector3 point : part) { shadeCut(face, point); }
                    for (int k = 1; k + 1 < part.size(); k++) {
                        if (area(List.of(part.getFirst(), part.get(k), part.get(k + 1))) > 1e-6f) {
                            next.add(new Face(part.getFirst(), part.get(k), part.get(k + 1), face.finish(), face.landEdge(), face.scatter()));
                        }
                    }
                }
            }
            pieces = next;
        }
        pieces.removeIf(face -> {
            float x = (face.a().x + face.b().x + face.c().x) / 3, y = (face.a().y + face.b().y + face.c().y) / 3;
            for (int i = 0; i < outline.size(); i++) {
                if (cross(outline.get(i), outline.get((i + 1) % outline.size()), new Vector3(x, y, 0)) < 0) { return false; }
            }
            return true;
        });
        return pieces;
    }

    /** The faces with what lies inside a convex outline (its inside on the left of each side) taken out. */
    private List<Face> subtract(List<Face> source, List<Vector3> outline, boolean shaded) {
        List<Face> kept = new ArrayList<>(source.size());
        for (Face face : source) {
            List<Vector3> triangle = List.of(face.a(), face.b(), face.c());
            List<Vector3> inside = BoardTacticalGeometry.clip(triangle, outline);
            if (inside.size() < 3 || area(inside) < 1e-6f) {
                kept.add(face);
                continue;
            }
            // What lies outside, side by side: right of each side in turn, the rest on to the next.
            List<Vector3> rest = triangle;
            for (int i = 0; i < outline.size() && rest.size() >= 3; i++) {
                Vector3 p = outline.get(i), q = outline.get((i + 1) % outline.size());
                List<Vector3> outside = BoardTacticalGeometry.clip(rest, q, p);
                for (int k = 1; k + 1 < outside.size(); k++) {
                    Vector3[] points = { outside.getFirst(), outside.get(k), outside.get(k + 1) };
                    if (shaded) {
                        for (Vector3 point : points) { shadeCut(face, point); }
                    }
                    if (area(List.of(points)) > 1e-6f) {
                        kept.add(new Face(points[0], points[1], points[2], face.finish(), face.landEdge(), face.scatter()));
                    }
                }
                rest = BoardTacticalGeometry.clip(rest, p, q);
            }
        }
        return kept;
    }

    /** A canal deck's ramp opens its edge's wall down to the ramp's cut there. */
    private List<Face> openRamps(List<Face> walls) {
        List<RampCut> cuts = deckCuts;
        if (cuts.isEmpty()) { return walls; }
        List<Face> result = new ArrayList<>(walls.size());
        for (Face face : walls) {
            RampCut cut = null;
            for (RampCut candidate : cuts) {
                if (candidate.edge() == face.landEdge()) { cut = candidate; }
            }
            if (cut == null) {
                result.add(face);
                continue;
            }
            // The wall across the ramp's width, above its cut, gives way: keep what lies beside the ramp or below the cut.
            Vector3 across = new Vector3(cut.b()).sub(cut.a()).nor();
            float s0 = across.dot(cut.a()), s1 = across.dot(cut.b());
            List<Vector3> rest = List.of(face.a(), face.b(), face.c());
            List<List<Vector3>> pieces = new ArrayList<>();
            pieces.add(planeClip(rest, p -> s0 - across.dot(p)));
            rest = planeClip(rest, p -> across.dot(p) - s0);
            pieces.add(planeClip(rest, p -> across.dot(p) - s1));
            rest = planeClip(rest, p -> s1 - across.dot(p));
            RampCut ramp = cut;
            pieces.add(planeClip(rest, p -> ramp.floor(p.x, p.y) - p.z));
            for (List<Vector3> piece : pieces) {
                for (int k = 1; k + 1 < piece.size(); k++) {
                    result.add(new Face(piece.getFirst(), piece.get(k), piece.get(k + 1), face.finish(), face.landEdge()));
                }
            }
        }
        return result;
    }

    /**
     * The part of a polygon where {@code side} is at least zero, cut along where it is zero. A cut point takes the
     * shading of the wall it was cut from.
     */
    private List<Vector3> planeClip(List<Vector3> polygon, ToDoubleFunction<Vector3> side) {
        List<Vector3> result = new ArrayList<>(polygon.size() + 1);
        if (polygon.isEmpty()) { return result; }
        Vector3 previous = polygon.getLast();
        double before = side.applyAsDouble(previous);
        for (Vector3 point : polygon) {
            double after = side.applyAsDouble(point);
            if ((before >= 0) != (after >= 0)) {
                float t = (float) (before / (before - after));
                Vector3 cut = new Vector3(previous).lerp(point, t);
                relief.interpolateShade(previous, point, t, cut);
                result.add(cut);
            }
            if (after >= 0) { result.add(point); }
            previous = point;
            before = after;
        }
        return result;
    }

    /** A point a cut puts inside a face takes the face's shading there. */
    private void shadeCut(Face face, Vector3 p) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        if (p == a || p == b || p == c) { return; }
        float d = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y);
        if (Math.abs(d) < 1e-9f) { return; }
        float wa = ((b.y - c.y) * (p.x - c.x) + (c.x - b.x) * (p.y - c.y)) / d;
        float wb = ((c.y - a.y) * (p.x - c.x) + (a.x - c.x) * (p.y - c.y)) / d;
        relief.interpolateShade(a, b, c, wa, wb, 1 - wa - wb, p);
    }

    private static float cross(Vector3 a, Vector3 b, Vector3 p) {
        return (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
    }

    private static float area(List<Vector3> polygon) {
        float sum = 0;
        for (int i = 0; i < polygon.size(); i++) {
            Vector3 p = polygon.get(i), q = polygon.get((i + 1) % polygon.size());
            sum += p.x * q.y - q.x * p.y;
        }
        return Math.abs(sum) / 2;
    }

    /** Where a canal's mouth on {@code edge} ends towards {@code corner}, {@code half} tile pixels from its middle. */
    private Vector3 canalMouth(int edge, int corner, float half) {
        Vector3 middle = new Vector3(corners[edge]).lerp(corners[(edge + 1) % 6], .5f);
        return middle.mulAdd(new Vector3(corners[corner]).sub(middle).nor(), half * BoardGeometry.hexScale());
    }

    /** A canal's floor half-width: its lining's batter, steepened where the floor would grow narrower than it keeps. */
    private float canalFloor() {
        return Math.max(CANAL_FLOOR * BoardGeometry.hexScale(), CANAL_HALF * BoardGeometry.hexScale() - depth(form) * CANAL_BATTER);
    }

    /**
     * How far past a riverside's width inside the rims of this water hex's banks over lower land a point lies, wherever
     * roads have moved them; negative on the bank, {@code NaN} without such a bank.
     */
    private float bankClearance(float x, float y) {
        float scale = BoardGeometry.hexScale();
        return relief.insideRim(x, y) - BEACH * scale - BANK_WANDER * scale * BoardRelief.bankWander(x, y);
    }

    /** Whether a point of this water hex lies on its bank over lower land, where its water keeps away. */
    boolean overBank(float x, float y) {
        return !columns && bankClearance(x, y) < 0;
    }

    /** The board's shore field of this hex's liquid at (x, y): positive in it (see {@link BoardRelief#shore}). */
    private float shore(float x, float y) {
        return relief.shore(x, y, form.liquid().molten());
    }

    /**
     * How far a bank on {@code edge} keeps the water in from the edge: beside a slope up from the water, which runs on
     * under it to the bed, a wet margin beyond how far the slope's foot reaches into the hex; elsewhere a beach.
     */
    private float least(int edge) {
        float scale = BoardGeometry.hexScale();
        return relief.slope(edge) ? relief.reach(edge) + HUG * scale : BEACH * scale;
    }

    /** Triangulates a planar outline, including concave shores and cliff rims that cannot use a centre fan. */
    static void polygon(Vector3[] contour, Finish finish, List<Face> destination) {
        float[] xy = new float[contour.length * 2];
        for (int i = 0; i < contour.length; i++) {
            xy[i * 2] = contour[i].x - contour[0].x;
            xy[i * 2 + 1] = contour[i].y - contour[0].y;
        }
        int[] indices = Triangulation.polygon(xy);
        int start = destination.size();
        for (int i = 0; i < indices.length; i += 3) {
            destination.add(new Face(contour[indices[i]], contour[indices[i + 2]],
                  contour[indices[i + 1]], finish));
        }
        // Ear clipping can leave a collinear boundary sample in a zero-area ear. Dropping that ear loses
        // the shared rim segmentation. Flip its internal diagonal into the adjacent triangle instead;
        // this keeps every boundary vertex and the same triangle count without moving the outline.
        for (int pass = 0; pass < contour.length; pass++) {
            boolean changed = false;
            for (int i = start; i < destination.size(); i++) {
                Face face = destination.get(i);
                Vector3[] p = { face.a(), face.b(), face.c() };
                int longest = 0;
                for (int k = 1; k < 3; k++) {
                    if (p[k].dst2(p[(k + 1) % 3]) > p[longest].dst2(p[(longest + 1) % 3])) { longest = k; }
                }
                Vector3 a = p[longest], b = p[(longest + 1) % 3], c = p[(longest + 2) % 3];
                float tolerance = .001f * BoardGeometry.hexScale() * a.dst(b);
                if (Math.abs(upward(face)) > tolerance) { continue; }
                for (int j = start; j < destination.size(); j++) {
                    if (i == j) { continue; }
                    Face other = destination.get(j);
                    Vector3[] q = { other.a(), other.b(), other.c() };
                    for (int k = 0; k < 3; k++) {
                        if (q[k] != b || q[(k + 1) % 3] != a) { continue; }
                        Vector3 d = q[(k + 2) % 3];
                        Face first = new Face(d, b, c, finish), second = new Face(d, c, a, finish);
                        if (Math.min(upward(first), upward(second)) <= tolerance) { continue; }
                        destination.set(i, first);
                        destination.set(j, second);
                        changed = true;
                        break;
                    }
                    if (destination.get(i) != face) { break; }
                }
            }
            if (!changed) { break; }
        }
        // Coincident outline points, as where a concrete fit collapses an edge, leave a face with no plane: it covers
        // nothing, and picking would hit it at the ray's origin.
        destination.subList(start, destination.size())
              .removeIf(face -> same(face.a(), face.b()) || same(face.b(), face.c()) || same(face.c(), face.a()));
    }

    private static boolean same(Vector3 p, Vector3 q) { return p.x == q.x && p.y == q.y; }

    /** The carriageways that may reserve ground here: this hex's own, then its neighbours'. */
    private List<BoardRoadGrade> grades(boolean corners) {
        return grades(scene, tile, corners, !columns);
    }

    private static List<BoardRoadGrade> grades(BoardScene scene, BoardScene.Tile tile, boolean corners, boolean eased) {
        List<BoardRoadGrade> grades = new ArrayList<>();
        var own = BoardRoadGrade.of(scene, tile, eased);
        if (own != null) { grades.add(own); }
        for (int d = 0; d < 6; d++) {
            var next = scene.neighbor(tile, d);
            // Only arms along an edge that ends at one of this hex's corners can reach past it into this hex. Otherwise
            // any carriageway beside this hex counts, and a roadless apron where a step between them reaches into it, or
            // where this hex's road runs on into it: this hex's ground can reach under the apron's lane at their edge.
            if (next == null) { continue; }
            int arms = corners ? 1 << (d + 2) % 6 | 1 << (d + 4) % 6 : 63;
            if ((next.wayExits() & arms) == 0 && (corners
                  || next.floor() == tile.floor() && !BoardRoadGrade.apron(tile, next, d))) { continue; }
            // A ground portal cuts its own arch in this hex. Its approach must not also cut a vertical
            // slot through the overhanging rock or split the faces along the road's outline.
            int toward = (d + 3) % 6;
            if (eased && next.elevation() < tile.elevation() && (next.roadExits() & 1 << toward) != 0
                  && BoardTunnel.entrances(scene, next).stream().anyMatch(p -> !p.bridge() && p.direction() == toward)) {
                continue;
            }
            var grade = BoardRoadGrade.of(scene, next, eased);
            if (grade != null) { grades.add(grade); }
        }
        // One order on every hex, so overlapping reserved ground takes the same grade on both sides of an edge.
        grades.sort(java.util.Comparator.comparingInt((BoardRoadGrade grade) -> grade.tile().coords().getX())
              .thenComparingInt(grade -> grade.tile().coords().getY()));
        return grades;
    }

    /**
     * The ground a hex owns: its lattice outline, fitted to concrete as its top is (BoardConcrete#corner), so the road a
     * hex meshes covers the top it replaces. A shore's move is not: the water's own shore takes the ground it frees.
     */
    private static Area cell(BoardScene scene, Coords coords, boolean fitted) {
        Path2D.Float outline = new Path2D.Float();
        for (int k = 0; k < 6; k++) {
            Vector3 corner = fitted ? BoardConcrete.of(scene).corner(coords, k) : BoardGeometry.corner(coords, 0, k);
            if (k == 0) { outline.moveTo(corner.x, corner.y); } else { outline.lineTo(corner.x, corner.y); }
        }
        outline.closePath();
        return new Area(outline);
    }

    /**
     * Carriageways reserve their ground: the top gives way to the road surface across the reserved part of this hex.
     * Natural ground first eases into the roads around ({@link BoardRoadBank}); poured ground keeps a vertical cut face,
     * as does whatever still stands off the road's edge. Level roads on level ground keep the top.
     */
    private void reserveRoads() {
        bank = new BoardRoadBank(scene, tile, relief);
        if (!bank.active()) {
            bank = null;
        } else if (form.liquid().present()) {
            // A water hex's shore reaches into the dry hexes around, whose ground it shares: split on the same grid, it
            // eases alike, though the field leaves the water's own cell as it is. Its vertices move in place, as its
            // water shares them.
            List<Face> split = new ArrayList<>(bank.split(faces));
            faces.clear();
            faces.addAll(split);
            bank.move(faces, bedOutline);
        } else if (natural()) {
            // A copy: with no bank to shape, conform hands back the list itself.
            List<Face> eased = new ArrayList<>(bank.conform(faces, Float.NEGATIVE_INFINITY));
            faces.clear();
            faces.addAll(eased);
        }
        boolean wet = form.liquid().present();
        if (wet) { bank = null; }
        if (wet && !BoardRoad.groundShown(tile)) {
            // Ice, lava or a deck keeps roads off this hex's ground, but its shore can reach into a road's reserved ground
            // beside it, and gives way there as any natural top does; its bed and water stay as they are.
            var grades = grades(false);
            if (!grades.isEmpty() && natural()) {
                var cut = new BoardRoadCut(new Area(), cell(scene, tile.coords(), true), center.z, grades, boardEdges(scene, tile));
                List<Face> shore = faces.stream().filter(face -> face.finish() == Finish.TOP).toList();
                List<Face> kept = cut.clip(shore, relief, cutFaces(retainingWalls), cutFaces(pouredWalls), roadAround(),
                      null, true, true);
                faces.removeIf(face -> face.finish() == Finish.TOP);
                faces.addAll(kept);
            }
            return;
        }
        var cut = roadCut(scene, tile);
        if (cut == null) { return; }
        BoardRoadCut.WallBuilder wall = cutFaces(retainingWalls);
        // The road's mesh is the scene's, meshed once for every level (#roadMesh); its walls take this relief's shade.
        RoadMesh mesh = roadMesh(scene, tile, cut);
        List<Face> road = new ArrayList<>(mesh.faces());
        for (RoadWall w : mesh.walls()) { wall.wall(w.topA(), w.lowA(), w.topB(), w.lowB(), w.facingX(), w.facingY()); }
        if (wet) {
            // Water is a layer over the same road ground, which only takes the bed's material under it.
            road.replaceAll(face -> new Face(face.a(), face.b(), face.c(), Finish.BED, face.landEdge()));
            renderBed = null;
        }
        reservedRoad = List.copyOf(road);
        reservedFaces.addAll(road);
        if (!wet && natural()) { faces.replaceAll(this::alignRoadCut); }
        List<Face> kept = cut.clip(faces, relief, wall, cutFaces(pouredWalls), roadAround(), bank, wet || natural(), false);
        pouredTop = pouredWalls.size();
        faces.clear();
        faces.addAll(kept);
        faces.addAll(road);
        var normals = vertexNormals(road);
        for (Face face : road) {
            for (Vector3 p : List.of(face.a(), face.b(), face.c())) { relief.roadShade(p, normals.get(p)); }
        }
    }

    /**
     * The road cutter sweeps parallel to a triangle's first side. On a level top keep a whole hex edge on that
     * side, so interior road cuts cannot add stations to the shared outline. The neighbouring chunk may draw it
     * as one segment, and even collinear extra vertices can leave single-pixel holes after rasterization.
     */
    private Face alignRoadCut(Face face) {
        if (face.finish() != Finish.TOP || face.a().z != face.b().z || face.b().z != face.c().z) { return face; }
        for (int i = 0; i < 6; i++) {
            if (face.c().equals(corners[i])) {
                if (face.b().equals(corners[(i + 5) % 6])) {
                    return new Face(face.b(), face.c(), face.a(), face.finish(), face.landEdge(), face.scatter());
                }
                if (face.a().equals(corners[(i + 1) % 6])) {
                    return new Face(face.c(), face.a(), face.b(), face.finish(), face.landEdge(), face.scatter());
                }
            }
        }
        return face;
    }

    /**
     * The cut reserving an Enhanced hex's road ground (#reserveRoads); null where none leaves the top's level, which level
     * roads on level ground keep. A bed is no level top, whatever its neighbours' levels.
     */
    private static BoardRoadCut roadCut(BoardScene scene, BoardScene.Tile tile) {
        if (!BoardRoad.groundShown(tile) || tile.ultraSublevel() || tile.backdrop().present()) { return null; }
        var grades = grades(scene, tile, false, true);
        if (tile.liquid().present() && !cell(scene, tile.coords(), true).equals(cell(scene, tile.coords(), false))) {
            // A water hex whose outline a straightened quay moved takes road ground only from the roads that run into
            // it: a carriageway beside it reaching over its shore stays the land's, cut at the quay. A shore keeping
            // its outline takes that ground as any hex does (at a bridge's mouth, say), so the road meets it flush.
            grades.removeIf(grade -> grade.tile() != tile && !runsInto(grade.tile(), tile));
        }
        if (grades.isEmpty()) { return null; }
        boolean level = !tile.liquid().present() && grades.stream().noneMatch(grade -> grade.graded()
              || grade.tile().floor() != tile.floor());
        // A paved road keeps its level slab right up to a retaining wall. Cutting out and replacing
        // the same plane can leave slivers missing where the shoulder meets the next hex.
        boolean slab = tile.surface() == BoardScene.Surface.CONCRETE && BoardRoad.carriageway(tile);
        for (int d = 0; level && d < 6; d++) {
            var next = scene.neighbor(tile, d);
            level = next == null || !next.liquid().present()
                  && (next.floor() == tile.floor() || slab && next.floor() < tile.floor());
        }
        if (level) { return null; }
        return new BoardRoadCut(new Area(), cell(scene, tile.coords(), true), BoardRoadGrade.ground(tile) * BoardGeometry.level(),
              grades, boardEdges(scene, tile));
    }

    /** Whether a hex's road leaves it toward a neighbouring hex. */
    private static boolean runsInto(BoardScene.Tile from, BoardScene.Tile to) {
        for (int d = 0; d < 6; d++) {
            if (from.coords().translated(d).equals(to.coords())) { return (from.wayExits() & 1 << d) != 0; }
        }
        return false;
    }

    /**
     * The road surfaces this hex's ground meets: its own and its neighbours', as they emit them, so the ground is cut
     * exactly where it meets them. Each is meshed once per scene snapshot (BoardRoadGrade#roads).
     */
    private List<Face> roadAround() {
        List<Face> around = new ArrayList<>(road(scene, tile));
        for (int d = 0; d < 6; d++) { around.addAll(road(scene, scene.neighbor(tile, d))); }
        return around;
    }

    /** The road surface a dry hex emits (#reserveRoads), for sampling; empty where it emits none. */
    static List<Face> road(BoardScene scene, BoardScene.Tile tile) {
        return tile == null ? List.of() : roadMesh(scene, tile).faces();
    }

    /** A road surface as BoardRoadCut#mesh makes it, and the walls it hangs on the way (its WallBuilder's calls). */
    record RoadMesh(List<Face> faces, List<RoadWall> walls) {
        static final RoadMesh NONE = new RoadMesh(List.of(), List.of());
    }

    /** One BoardRoadCut.WallBuilder call: a run of wall between two tops and their lows, facing (facingX, facingY). */
    record RoadWall(Vector3 topA, Vector3 lowA, Vector3 topB, Vector3 lowB, float facingX, float facingY) { }

    /**
     * A hex's road mesh, once per scene snapshot as its grades (BoardRoadGrade#roads): every build of the hex, at any
     * level, takes it, and its neighbours sample it (#roadAround). Nothing moves its vertices after.
     */
    static RoadMesh roadMesh(BoardScene scene, BoardScene.Tile tile) {
        return roadMesh(scene, tile, null);
    }

    /** Ground clipping already constructed this cut. A neighbour sampling the mesh first still creates its own. */
    private static RoadMesh roadMesh(BoardScene scene, BoardScene.Tile tile, BoardRoadCut prepared) {
        return BoardRoadGrade.roads(scene).computeIfAbsent(tile.coords(), coords -> {
            var cut = prepared != null ? prepared : roadCut(scene, tile);
            if (cut == null) { return RoadMesh.NONE; }
            List<Face> road = new ArrayList<>();
            List<RoadWall> walls = new ArrayList<>();
            cut.mesh(road, (topA, lowA, topB, lowB, fx, fy) -> walls.add(new RoadWall(topA, lowA, topB, lowB, fx, fy)));
            return new RoadMesh(List.copyOf(road), List.copyOf(walls));
        });
    }

    /**
     * Whether a face of this hex's top is road surface a neighbour's carriageway reserves here, which that road paints;
     * other ground here, such as the ground under a bridge it runs onto, lies apart from that road.
     */
    boolean carries(Face face, BoardScene.Tile source) {
        var grade = BoardRoadGrade.of(scene, source, true);
        if (grade == null) { return false; }
        if (!reservedFaces.contains(face)) { return false; }
        return grade.contains((face.a().x + face.b().x + face.c().x) / 3, (face.a().y + face.b().y + face.c().y) / 3);
    }

    /** The edges of a hex that are the board's, as a bit mask by edge: the board's cut stands under them. */
    private static int boardEdges(BoardScene scene, BoardScene.Tile tile) {
        int edges = 0;
        for (int e = 0; e < 6; e++) {
            if (scene.neighbor(tile, BoardGeometry.edgeDirection(e)) == null) { edges |= 1 << e; }
        }
        return edges;
    }

    /** Natural ground eases into the roads around; poured ground is cut clean. */
    private boolean natural() { return tile.surface() != BoardScene.Surface.CONCRETE; }

    /**
     * Cut faces into {@code into}. Poured ground has none along an edge a cast wall already closes (#sides): its own down
     * to a lower hex, or a higher poured hex's down to it. A cut face in that wall's plane would fight it.
     */
    private BoardRoadCut.WallBuilder cutFaces(List<Face> into) {
        return (topA, lowA, topB, lowB, fx, fy) -> {
            if (natural() || !onCastStep(topA, topB)) { relief.cutWall(topA, lowA, topB, lowB, fx, fy, into); }
        };
    }

    /** Whether a run lies along an edge a cast wall closes: down to a lower hex, or up to poured ground. */
    private boolean onCastStep(Vector3 a, Vector3 b) {
        float tolerance = .01f * BoardGeometry.hexScale();
        for (int edge = 0; edge < 6; edge++) {
            var next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge)));
            if (next == null || next.backdrop().present() || next.elevation() == form.elevation()
                  || next.elevation() > form.elevation() && next.surface() != BoardScene.Surface.CONCRETE) { continue; }
            Vector3 p = moved(edge), q = moved((edge + 1) % 6);
            if (edgeDistance(a, p, q) < tolerance && edgeDistance(b, p, q) < tolerance) { return true; }
        }
        return false;
    }

    /**
     * The precast walls where this hex's natural ground, with these walls, still stands over a road's edge
     * (BoardRoadCut#containmentWalls).
     */
    private void contain(BoardRoadCut cut, List<Face> walls) {
        containmentWalls.clear();
        if (!natural() || !BoardRelief.tuning().containmentWalls()) { return; }
        List<Face> ground = new ArrayList<>(groundFaces());
        ground.addAll(walls);
        cut.containmentWalls(ground, reservedRoad, relief, containmentWalls);
    }

    /** Slopes ease into the roads around, as the top does, and give way to the carriageways that reserve their ground. */
    private List<Face> reserveWalls(List<Face> walls, float floor) {
        // A water hex's walls stand past its cell, on ground the roads' banks ease. Built here, as a water hex restored
        // from finished geometry (WaterGeometry) has no field of its own.
        var field = !tile.liquid().present() ? bank : walls.isEmpty() ? null : new BoardRoadBank(scene, tile, relief);
        if (field != null && natural()) { walls = field.conform(walls, floor); }
        var grades = grades(false);
        if (grades.isEmpty()) { return walls; }
        var cut = new BoardRoadCut(new Area(), cell(scene, tile.coords(), true), center.z, grades, boardEdges(scene, tile));
        List<Face> curtains = new ArrayList<>();
        pouredWalls.subList(pouredTop, pouredWalls.size()).clear();
        List<Face> result = new ArrayList<>(cut.clip(walls, relief, cutFaces(curtains), cutFaces(pouredWalls),
              roadAround(), field, natural(), false));
        result.addAll(curtains);
        contain(cut, result);
        return result;
    }

    /**
     * The top where carriageways reserve ground: this hex's own, and a neighbour's wide corridor past a corner of its
     * edge. Each reserved piece takes its road's grade and a cut face closes it against the level top; false where no
     * carriageway leaves the top's level.
     */
    private boolean reservedTop() {
        var grades = grades(true);
        if (grades.isEmpty()) { return false; }
        Area cell = cell(scene, tile.coords(), false);
        var cut = new BoardRoadCut(cell, cell, center.z, grades, boardEdges(scene, tile));
        if (!cut.reserves() || !cut.graded()) { return false; }
        cut.mesh(faces, (topA, lowA, topB, lowB, fx, fy) -> relief.cutWall(topA, lowA, topB, lowB, fx, fy, retainingWalls));
        roadCut = true;
        return true;
    }

    /** A level road with level, dry neighbours needs only the six original terrain faces. */
    static boolean flatRoadTop(BoardScene scene, BoardScene.Tile tile, int ramps) {
        if (ramps != 0) { return false; }
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile neighbor = scene.tile(tile.coords().translated(direction));
            if (neighbor != null && (neighbor.elevation() != tile.elevation() || neighbor.liquid().present())) { return false; }
        }
        return true;
    }

    /** Area-weighted shared normals for an emitted surface, used by the mesh renderer and its road contacts. */
    static Map<Vector3, Vector3> vertexNormals(List<Face> faces) {
        Map<Vector3, Vector3> normals = new HashMap<>();
        var normal = new Vector3();
        var edge = new Vector3();
        for (Face face : faces) {
            normal.set(face.b()).sub(face.a()).crs(edge.set(face.c()).sub(face.a()));
            normals.computeIfAbsent(face.a(), key -> new Vector3()).add(normal);
            normals.computeIfAbsent(face.b(), key -> new Vector3()).add(normal);
            normals.computeIfAbsent(face.c(), key -> new Vector3()).add(normal);
        }
        normals.values().forEach(Vector3::nor);
        return normals;
    }

    private static float upward(Face face) { return upward(face.a(), face.b(), face.c()); }

    private static float upward(Vector3 a, Vector3 b, Vector3 c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
    }

    private float edgeDistance(Vector3 p, int edge) {
        return edgeDistance(p, corners[edge], corners[(edge + 1) % 6]);
    }

    private static float edgeDistance(Vector3 p, Vector3 a, Vector3 b) {
        float ex = b.x - a.x, ey = b.y - a.y;
        return Math.abs((p.x - a.x) * ey - (p.y - a.y) * ex) / (float) Math.hypot(ex, ey);
    }

    /** Raised bridge fill can receive concrete; descending approaches retain their excavated natural banks. */
    boolean bridgeSupport(Face face) {
        return ramps != 0 && bridgeSupport(scene, tile, face);
    }

    /** Finished geometry can use the same material decision for ground cover without retaining its builder. */
    static boolean bridgeSupport(BoardScene scene, BoardScene.Tile tile, Face face) {
        if (tile.wayExits() == 0 || tile.liquid().present()
              || (face.finish() != Finish.TOP && face.finish() != Finish.WALL)) { return false; }
        float ground = tile.elevation() * BoardGeometry.level(), epsilon = .001f * BoardGeometry.hexScale();
        float high = Math.max(face.a().z, Math.max(face.b().z, face.c().z));
        float low = Math.min(face.a().z, Math.min(face.b().z, face.c().z));
        if (high <= ground + epsilon && low >= ground - epsilon) { return false; }
        int edge = face.landEdge();
        if (edge < 0) {
            var middle = new Vector3(face.a()).add(face.b()).add(face.c()).scl(1f / 3);
            float nearest = Float.POSITIVE_INFINITY;
            for (int i = 0; i < 6; i++) {
                float distance = edgeDistance(middle, BoardGeometry.corner(tile.coords(), 0, i),
                      BoardGeometry.corner(tile.coords(), 0, i + 1));
                if (distance < nearest) { nearest = distance; edge = i; }
            }
        }
        int direction = BoardGeometry.edgeDirection(edge);
        var next = scene.tile(tile.coords().translated(direction));
        if (next == null || connectingBridge(tile, next, direction) == null) { return false; }
        float rise = roadEdgeElevation(tile, next, direction) - BoardRoadGrade.ground(tile);
        return rise > 0 && high > ground + epsilon;
    }

    private void fan(Vector3[] polygon, float z, Finish finish) {
        Vector3 middle = new Vector3(center.x, center.y, z);
        for (int i = 0; i < polygon.length; i++) {
            triangle(middle, polygon[i], polygon[(i + 1) % polygon.length], finish);
        }
    }

    private void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Finish finish) {
        quad(a, b, c, d, finish, -1);
    }

    private void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Finish finish, int landEdge) {
        triangle(a, b, c, finish, landEdge);
        triangle(a, c, d, finish, landEdge);
    }

    private void triangle(Vector3 a, Vector3 b, Vector3 c, Finish finish) {
        triangle(a, b, c, finish, -1);
    }

    private void triangle(Vector3 a, Vector3 b, Vector3 c, Finish finish, int landEdge) {
        if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 0.000001f) {
            faces.add(new Face(new Vector3(a), new Vector3(b), new Vector3(c), finish, landEdge));
        }
    }

    /** Banks and exposed bars continue the land across their own edge, even on a hex with several shore materials. */
    BoardScene.Surface family(Face face) {
        if (gaps.contains(face)) { return groundBelow(); }
        // Rock shed by a cliff takes the cliff's family wherever it lies (BoardRelief#shed).
        BoardScene.Surface shed = relief.shed(face);
        if (shed != null) { return shed; }
        BoardScene.Tile land = tile.liquid().present() && face.landEdge() >= 0 ? neighbor(scene, face.landEdge()) : null;
        // The rock under an elevated stream continues the high bank. Only its foot meets the lower meadow.
        if (gorgeRock != null && (face.finish() == Finish.WALL || face.finish() == Finish.CAP
              || face.finish() == Finish.OUTCROP) && BoardSurfaceBlend.natural(land) && land.elevation() < tile.elevation()) {
            return gorgeRock;
        }
        // A crust tile can have an arbitrary ground theme. Its exposed bank is cooled basalt.
        if (land != null && BoardSurfaceBlend.family(land) == BoardSurfaceBlend.CRUST) { return BoardScene.Surface.VOLCANO; }
        return land != null && !land.liquid().present() ? land.surface() : BoardScene.Surface.FAMILIES.get(relief.family());
    }

    float height(float x, float y) {
        return height(faces, x, y);
    }

    /** The finished terrain before Rough cover, sharing the rendered vertices rather than a second height field. */
    List<Face> groundFaces() {
        return faces.subList(0, faces.size() - rough.size());
    }

    /** Use the walls already built for this surface, or finish a standalone surface outside the current chunk. */
    List<Face> finishedWalls() {
        return wallFaces == null ? walls(scene, BoardGeometry.floor(scene)) : wallFaces;
    }

    /** Coatings also reach the walkable upper rim, which is emitted with the wall mesh. */
    List<Face> coatingFaces() {
        List<Face> result = new ArrayList<>();
        for (var face : groundFaces()) {
            if (face.finish() == Finish.TOP || face.finish() == Finish.BED || face.finish() == Finish.SHORE) {
                result.add(face);
            }
        }
        if (!columns && !tile.liquid().present()) {
            // A road spilling past the plateau keeps its rounded rim, without coating a lower slope or talus.
            float rim = BoardGeometry.groundZ(tile) - .1f * BoardGeometry.level();
            for (var face : BoardTacticalGeometry.lying(finishedWalls())) {
                if ((face.finish() == Finish.WALL || face.finish() == Finish.CAP)
                      && Math.min(face.a().z, Math.min(face.b().z, face.c().z)) >= rim) { result.add(face); }
            }
        }
        return result;
    }

    /** The ground or bed a structure can stand on: loose rocks are no foundation, and under ice the floor is the bed. */
    List<Face> foundation() {
        return faces.stream().filter(f -> f.finish() != Finish.OUTCROP && f.finish() != Finish.DRESSING
              && f.finish() != Finish.ICE).toList();
    }

    private float height(List<Face> geometry, float x, float y) {
        return sampleHeight(geometry, x, y, BoardGeometry.groundZ(tile));
    }

    /** Shared triangle sampler for ground support and embedded rock placement. */
    static float sampleHeight(List<Face> geometry, float x, float y, float fallback) {
        return sampleHeight(geometry, x, y, fallback, false);
    }

    private static final EnumSet<Finish> SOLID = EnumSet.complementOf(EnumSet.of(Finish.DRESSING));
    private static final EnumSet<Finish> GROUND = EnumSet.complementOf(EnumSet.of(Finish.DRESSING, Finish.ICE));
    private static final EnumSet<Finish> LAND_TOP = EnumSet.of(Finish.TOP);
    private static final EnumSet<Finish> WET_TOP = EnumSet.of(Finish.TOP, Finish.BED);

    // Scatter queries this once per rock. Filter in place instead of copying the mesh for each sample.
    static float topHeight(List<Face> geometry, float x, float y, float fallback, boolean liquid) {
        return sampleHeight(geometry, 0, geometry.size(), x, y, fallback, liquid ? WET_TOP : LAND_TOP);
    }

    /** Solid contact may include ice; placement's existing ground-only queries retain their original behavior. */
    static float sampleHeight(List<Face> geometry, float x, float y, float fallback, boolean includeIce) {
        return sampleHeight(geometry, 0, geometry.size(), x, y, fallback, includeIce ? SOLID : GROUND);
    }

    /** Sample one cell of the vegetation index without constructing a sublist per plant. */
    static float sampleHeight(List<Face> geometry, int start, int end, float x, float y) {
        return start == end ? Float.NaN : sampleHeight(geometry, start, end, x, y, Float.NaN, GROUND);
    }

    private static float sampleHeight(List<Face> geometry, int start, int end, float x, float y, float fallback,
          EnumSet<Finish> support) {
        // Reuse the vertical picking grid for exact contacts. The tolerance pass still needs
        // the whole range, as a near miss can be on the other side of a cell or hex boundary.
        List<Face> candidates = geometry;
        int limit = end;
        if (start == 0 && end == geometry.size() && geometry instanceof BoardTacticalGeometry.Faces indexed) {
            candidates = indexed.under(x, y);
            limit = candidates.size();
        }
        float height = Float.NEGATIVE_INFINITY;
        for (int i = start; i < limit; i++) {
            Face face = candidates.get(i);
            if (support.contains(face.finish())) {
                float exact = face.height(x, y, 0);
                if (Float.isFinite(exact)) { height = Math.max(height, exact); }
            }
        }
        // Border tolerance recovers rounding gaps, but must not choose the higher of two neighbouring slopes
        // when one triangle actually contains the contact. Most queries hit ground exactly: only a miss needs
        // the tolerant pass, rather than testing every rejected triangle a second time on every query.
        if (Float.isFinite(height)) { return height; }
        float tolerance = .001f * BoardGeometry.hexScale();
        for (int i = start; i < end; i++) {
            Face face = geometry.get(i);
            if (support.contains(face.finish())) {
                height = Math.max(height, face.height(x, y, tolerance));
            }
        }
        return Float.isFinite(height) ? height : fallback;
    }

    /**
     * Pavement parted from the pavement beside it ({@link BoardScene.Tile#pavementApart}): the slab stops short of the side,
     * as the concrete fit moved it, and the ground it lies on shows there. Both hexes of a side do this, so the ground runs
     * between the two slabs. A side that collapsed where the fit's walls mitre round a corner has no gap of its own.
     */
    private void pavementGaps() {
        Vector3[] corners = new Vector3[6];
        for (int k = 0; k < 6; k++) { corners[k] = moved(k); }
        for (float[] planes : gapStrips(scene, tile, corners)) {
            List<Boundary> strip = new ArrayList<>();
            for (int i = 0; i < planes.length; i += 6) {
                float nx = planes[i], ny = planes[i + 1], px = planes[i + 3], py = planes[i + 4];
                strip.add(p -> (p.x - px) * nx + (p.y - py) * ny);
            }
            List<Face> tops = new ArrayList<>(), others = new ArrayList<>(), ground = new ArrayList<>();
            for (Face face : faces) { (face.finish() == Finish.TOP && !gaps.contains(face) ? tops : others).add(face); }
            subtract(tops, strip, relief, ground::add);
            gaps.addAll(ground);
            faces.clear();
            faces.addAll(others);
            faces.addAll(tops);
            faces.addAll(ground);
        }
    }

    /**
     * The strips where a paved hex's slab stops short of its separated sides, on its outline's {@code corners} as the
     * concrete fit moved them: per strip three planes of six floats (normal x, y, 0 and a point), inside where every
     * distance is at most 0. The hex's own edge closes the strip.
     */
    static List<float[]> gapStrips(BoardScene scene, BoardScene.Tile tile, Vector3[] corners) {
        float scale = BoardGeometry.hexScale(), gap = PAVEMENT_GAP * scale;
        float[] inset = new float[6];
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile next = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge)));
            if (next != null && tile.pavementApart(next, BoardGeometry.edgeDirection(edge))
                  && corners[edge].dst(corners[(edge + 1) % 6]) >= .01f * scale) { inset[edge] = gap; }
        }
        List<float[]> strips = new ArrayList<>();
        for (int edge = 0; edge < 6; edge++) {
            if (inset[edge] == 0) { continue; }
            int end = (edge + 1) % 6;
            Vector3 a = corners[edge], b = corners[end], inward = inward(corners, edge);
            float[] planes = new float[18];
            plane(planes, 0, inward.x, inward.y, a.x + inward.x * gap, a.y + inward.y * gap, a.z);
            gapEnd(scene, tile, corners, edge, edge, inset, b, planes, 6);
            gapEnd(scene, tile, corners, edge, end, inset, a, planes, 12);
            strips.add(planes);
        }
        return strips;
    }

    private static void plane(float[] planes, int at, float nx, float ny, float px, float py, float pz) {
        planes[at] = nx;
        planes[at + 1] = ny;
        planes[at + 2] = 0;
        planes[at + 3] = px;
        planes[at + 4] = py;
        planes[at + 5] = pz;
    }

    /**
     * The end of an edge's gap at its corner {@code k}, the plane at {@code at} on the side that holds {@code keep}: square
     * where the cut stops inside the pavement, the third hex there joining both the others; else along the
     * {@link #slabCorner}.
     */
    private static void gapEnd(BoardScene scene, BoardScene.Tile tile, Vector3[] corners, int edge, int k, float[] inset,
          Vector3 keep, float[] planes, int at) {
        int other = k == edge ? (edge + 5) % 6 : k;
        BoardScene.Tile third = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(other)));
        BoardScene.Tile across = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge)));
        boolean stops = inset[other] == 0 && third != null && third.surface() == BoardScene.Surface.CONCRETE
              && !third.liquid().present() && third.elevation() == tile.elevation()
              && corners[other].dst(corners[(other + 1) % 6]) >= .01f * BoardGeometry.hexScale()
              && !across.pavementApart(third, across.coords().direction(third.coords()));
        Vector3 p = corners[k], q = stops ? new Vector3(p).add(inward(corners, edge)) : slabCorner(corners, k, inset);
        // The side of the line from p through q that holds keep.
        float nx = q.y - p.y, ny = p.x - q.x, len = (float) Math.hypot(nx, ny);
        float sign = (keep.x - p.x) * nx + (keep.y - p.y) * ny > 0 ? -1 : 1;
        plane(planes, at, sign * nx / len, sign * ny / len, p.x, p.y, p.z);
    }

    /** The inward unit normal of an edge as the concrete fit moved it. */
    private static Vector3 inward(Vector3[] corners, int edge) {
        return new Vector3(corners[(edge + 1) % 6]).sub(corners[edge]).crs(Vector3.Z).nor().scl(-1);
    }

    /**
     * Where the slab's outline turns at corner k once each edge stands in by its {@code inset}: the two lines' meeting
     * point, so a gap's strips join in a mitre round the corner and end along an edge that keeps its place. A collapsed
     * edge is passed over.
     */
    private static Vector3 slabCorner(Vector3[] corners, int k, float[] inset) {
        int before = (k + 5) % 6, after = k;
        Vector3 corner = corners[k];
        float least = .01f * BoardGeometry.hexScale();
        for (int i = 0; i < 5 && corners[before].dst(corners[(before + 1) % 6]) < least; i++) { before = (before + 5) % 6; }
        for (int i = 0; i < 5 && corners[after].dst(corners[(after + 1) % 6]) < least; i++) { after = (after + 1) % 6; }
        Vector3 first = inward(corners, before), second = inward(corners, after);
        float c1 = first.x * corner.x + first.y * corner.y + inset[before], c2 = second.x * corner.x + second.y * corner.y + inset[after];
        float determinant = first.x * second.y - first.y * second.x;
        if (Math.abs(determinant) < .01f) {
            float by = Math.max(inset[before], inset[after]);
            return new Vector3(corner.x + first.x * by, corner.y + first.y * by, corner.z);
        }
        return new Vector3((c1 * second.y - first.y * c2) / determinant, (first.x * c2 - c1 * second.x) / determinant, corner.z);
    }

    /** The ground under pavement: the nearest that is no pavement or water, on a board paved all round its meadow. */
    private BoardScene.Surface groundBelow() {
        Coords at = tile.coords();
        for (int ring = 1; ring <= SHORE_RINGS; ring++) {
            for (int x = at.getX() - ring; x <= at.getX() + ring; x++) {
                for (int y = at.getY() - ring - 1; y <= at.getY() + ring + 1; y++) {
                    BoardScene.Tile other = at.distance(x, y) == ring ? scene.tile(new Coords(x, y)) : null;
                    if (other != null && !other.liquid().present()
                          && other.surface() != BoardScene.Surface.CONCRETE) { return other.surface(); }
                }
            }
        }
        return BoardScene.Surface.GRASS;
    }

    /** Digs the hex's scenery into its top, which gives way where the scenery's models draw dug ground instead. */
    private void dig() {
        stands = BoardGroundCut.dig(scene, tile, faces, relief, this::diggable);
        dug = faces.stream().anyMatch(face -> face.finish() == Finish.DUG);
    }

    /** Scenery can dig into the hex's own top, leaving reserved roads intact. */
    private boolean diggable(Face face) {
        return face.finish() == Finish.TOP && !reservedFaces.contains(face);
    }

    /** One side of a convex region ({@link #subtract}): its signed distance at a point, positive outside. */
    interface Boundary { float distance(Vector3 point); }

    /**
     * Removes the part of {@code faces} inside the convex region within all of {@code region}'s boundaries and keeps the
     * rest, cut exactly along it. New vertices take their face's shading from {@code relief}.
     */
    static void subtract(List<Face> faces, List<Boundary> region, BoardRelief relief) {
        subtract(faces, region, relief, face -> { });
    }

    /** {@link #subtract(List, List, BoardRelief)}, handing the parts it removes to {@code removed}. */
    private static void subtract(List<Face> faces, List<Boundary> region, BoardRelief relief,
          java.util.function.Consumer<Face> removed) {
        List<Face> result = new ArrayList<>(faces.size());
        for (var face : faces) {
            List<Vector3> inside = List.of(face.a(), face.b(), face.c());
            // A separating boundary rejects almost every face without allocating clipped polygons.
            boolean outside = false;
            for (Boundary boundary : region) {
                if (inside.stream().allMatch(p -> boundary.distance(p) > 0)) { outside = true; break; }
            }
            if (outside) { result.add(face); continue; }
            for (Boundary boundary : region) {
                if (inside.size() < 3) { break; }
                List<Vector3> kept = new ArrayList<>(), cut = new ArrayList<>();
                for (int i = 0; i < inside.size(); i++) {
                    Vector3 a = inside.get(i), b = inside.get((i + 1) % inside.size());
                    float da = boundary.distance(a), db = boundary.distance(b);
                    (da <= 0 ? cut : kept).add(a);
                    if ((da < 0 && db > 0) || (da > 0 && db < 0)) {
                        float t = da / (da - db);
                        Vector3 p = new Vector3(a).lerp(b, t);
                        relief.interpolateShade(a, b, t, p);
                        kept.add(p);
                        cut.add(p);
                    } else if (da == 0) {
                        kept.add(a);
                    }
                }
                for (int i = 1; i + 1 < kept.size(); i++) {
                    Vector3 a = kept.getFirst(), b = kept.get(i), c = kept.get(i + 1);
                    if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 1e-10f) {
                        result.add(new Face(a, b, c, face.finish(), face.landEdge(), face.scatter()));
                    }
                }
                inside = cut;
            }
            for (int i = 1; i + 1 < inside.size(); i++) {
                Vector3 a = inside.getFirst(), b = inside.get(i), c = inside.get(i + 1);
                if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 1e-10f) {
                    removed.accept(new Face(a, b, c, face.finish(), face.landEdge(), face.scatter()));
                }
            }
        }
        faces.clear();
        faces.addAll(result);
    }

    private static float square(float value) { return value * value; }

    /**
     * More quay where a structure stands past this hex's fitted side (BoardConcrete#extensions): a paved top at the hex's
     * level over each extension, and a quay wall down each run of its chain to the ground across that side.
     */
    private void quay(BoardScene scene) {
        for (List<Vector3> polygon : BoardConcrete.of(scene).extensions(scene, tile)) {
            // The ground across: the side whose middle lies nearest the first and last corners' middle.
            Vector3 a = polygon.getFirst(), z = polygon.getLast();
            float mx = (a.x + z.x) / 2, my = (a.y + z.y) / 2, nearestSide = Float.MAX_VALUE;
            int edge = 0;
            for (int e = 0; e < 6; e++) {
                Vector3 p = BoardGeometry.corner(tile.coords(), 0, e), q = BoardGeometry.corner(tile.coords(), 0, e + 1);
                float d = (p.x + q.x) / 2 - mx, d2 = (p.y + q.y) / 2 - my, distance = d * d + d2 * d2;
                if (distance < nearestSide) { nearestSide = distance; edge = e; }
            }
            BoardScene.Tile across = neighbor(scene, edge);
            float low = across == null ? center.z - BoardGeometry.level() : BoardGeometry.groundZ(across);
            // Over ground at its own level the top lies a slab's edge higher, as a kit's walkway does: two tops in one
            // plane would flicker.
            float top = center.z + (Math.abs(low - center.z) < BoardRelief.metres(.01f) ? BoardRelief.metres(SLAB) : 0);
            // One vertex a corner, shared by the top's faces: the relief shades a vertex by its identity.
            List<Vector3> ring = new ArrayList<>(polygon.size());
            for (Vector3 corner : polygon) { ring.add(new Vector3(corner).add(0, 0, top)); }
            Vector3 first = ring.getFirst();
            for (int i = 1; i + 1 < ring.size(); i++) {
                Vector3 b = ring.get(i), c = ring.get(i + 1);
                boolean up = (b.x - first.x) * (c.y - first.y) - (b.y - first.y) * (c.x - first.x) > 0;
                Face face = up ? new Face(first, b, c, Finish.TOP, -1) : new Face(first, c, b, Finish.TOP, -1);
                faces.add(face);
                quayTops.add(face);
            }
            // The relief shades only its own vertices: each corner of the extension's top takes the shading of the hex's
            // paving nearest it, so the top is drawn and blended as that paving (TerrainSculpt#prepareSculpt), not as
            // formed stone.
            for (Vector3 at : ring) {
                BoardRelief.Shade nearest = null;
                float best = Float.MAX_VALUE;
                for (Face face : faces) {
                    if (face.finish() != Finish.TOP) { continue; }
                    for (Vector3 v : new Vector3[] { face.a(), face.b(), face.c() }) {
                        BoardRelief.Shade shade = relief.shade(v);
                        if (shade == null || shade.kind() != BoardRelief.Kind.GROUND || v.dst2(at) >= best) { continue; }
                        best = v.dst2(at);
                        nearest = shade;
                    }
                }
                if (nearest != null) { relief.setShade(at, nearest); }
            }
            if (low >= top) { continue; }
            int walled = quayWalls.size();
            // In open water the walls are that basin's quay, whole under its water (GpuWaterCover#coveredPolygons), so
            // they stand on the side toward it; over lower ground they are poured walls, bound to no side.
            // The last one closes the top's side on the fitted line: where that line runs on past the hex's corner over
            // water, the top would stand open toward the land.
            boolean water = TerrainShore.openWater(across) != null;
            for (int i = 0; i < polygon.size(); i++) {
                Vector3 p = new Vector3(polygon.get(i)).add(0, 0, top);
                Vector3 q = new Vector3(polygon.get((i + 1) % polygon.size())).add(0, 0, top);
                Vector3 pl = new Vector3(p.x, p.y, low), ql = new Vector3(q.x, q.y, low);
                // Facing out of the hex, away from its middle; the closing one faces it.
                boolean out = (p.x - center.x) * (q.y - p.y) + (p.y - center.y) * (p.x - q.x) > 0 == i + 1 < polygon.size();
                int side = water ? edge : -1;
                quayWalls.add(out ? new Face(p, pl, ql, Finish.WALL, side) : new Face(p, ql, pl, Finish.WALL, side));
                quayWalls.add(out ? new Face(p, ql, q, Finish.WALL, side) : new Face(p, q, ql, Finish.WALL, side));
            }
            List<Face> walls = quayWalls.subList(walled, quayWalls.size());
            if (water) { relief.submergedWalls(walls, low); } else { relief.castWalls(walls); }
            faces.addAll(walls);
        }
    }

    /** Derived once per immutable terrain snapshot; repeated pointer rays reuse the rendered topology. */
    List<Face> walls(BoardScene scene, float floor) {
        return walls(scene, floor, Map.of());
    }

    /** Vertical faces down each side to the lower neighbour: a Classic column's sides, or a Solaris elevator's shaft. */
    List<Face> straightWalls(List<Side> sides) {
        List<Face> result = new ArrayList<>();
        for (var side : sides) {
            var a = side.a(); var b = side.b();
            var lowA = new Vector3(a.x, a.y, side.lowA());
            var lowB = new Vector3(b.x, b.y, side.lowB());
            int drop = Math.round(Math.max(a.z - lowA.z, b.z - lowB.z) / BoardGeometry.level());
            Finish finish = BoardRim.high(tile, BoardGeometry.edgeDirection(side.edge()), drop)
                  ? Finish.OUTCROP : Finish.WALL;
            if (a.z > lowA.z) { result.add(new Face(a, lowA, lowB, finish, side.edge())); }
            if (b.z > lowB.z) { result.add(new Face(a, lowB, b, finish, side.edge())); }
        }
        return result;
    }

    /** A position to a thousandth of a unit: copies of one point compare alike. */
    private record Spot(int x, int y, int z) {
        Spot(Vector3 p) { this(Math.round(p.x * 1000), Math.round(p.y * 1000), Math.round(p.z * 1000)); }
    }

    /**
     * Edges with just one incident face, three bits per triangle in traversal order. Copies of a point at the
     * same spot share edges, but the cut list needs to match specific vertex objects.
     */
    private static BitSet singleEdges(List<Face> all, Map<Vector3, Spot> used) {
        Map<Set<Spot>, Integer> first = HashMap.newHashMap(2 * all.size());
        BitSet single = new BitSet(3 * all.size());
        int edge = 0;
        for (var f : all) {
            Spot p = used.computeIfAbsent(f.a(), Spot::new);
            for (int i = 0; i < 3; i++) {
                Spot q = used.computeIfAbsent(corner(f, i + 1), Spot::new);
                Integer previous = first.putIfAbsent(p.equals(q) ? Set.of(p) : Set.of(p, q), edge);
                if (previous == null) { single.set(edge); } else { single.clear(previous); }
                edge++;
                p = q;
            }
        }
        return single;
    }

    /**
     * Closes the T junctions the bank's grid cuts ({@code cuts}, BoardRoadBank#cut) leave among these lists' faces: a
     * face the bank split meets one it left whole along a straight edge (a wall split on the grid under a whole top),
     * and a cut point lying inside the whole face's edge rasterizes as pinholes. Every edge only one face uses takes a
     * copy of each such point lying strictly inside it, shaded along that edge. Split the edge from the opposite
     * corner so that rounding cannot create a sliver along it. A point a hair from an end is that end at another height, no
     * junction. Dressing stays apart; the lists change in place, and a road face's pieces stay the road's.
     * {@code across}: points of the neighbours' faces on this hex's outline (#acrossRoad), which no face here uses: a
     * T junction across the hex's edge closes the same way.
     */
    private void closeTJunctions(List<List<Face>> lists, Set<Vector3> cuts, List<Vector3> across) {
        // Without cuts on either side no edge can need splitting. Avoid indexing every triangle.
        if (cuts.isEmpty() && across.isEmpty()) { return; }
        List<Face> all = new ArrayList<>();
        lists.forEach(list -> list.stream().filter(f -> f.finish() != Finish.DRESSING && f.finish() != Finish.OUTCROP)
              .forEach(all::add));
        Map<Vector3, Spot> used = new IdentityHashMap<>(all.size());
        BitSet single = singleEdges(all, used);
        if (single.isEmpty()) { return; }
        // The cut points the faces use, by cell.
        float cell = 4 * BoardGeometry.hexScale(), tolerance = .001f * BoardGeometry.hexScale();
        record Cell(int x, int y) { }
        Map<Cell, List<Vector3>> points = new HashMap<>();
        for (Vector3 v : cuts) {
            if (used.containsKey(v)) {
                points.computeIfAbsent(new Cell((int) Math.floor(v.x / cell), (int) Math.floor(v.y / cell)),
                      k -> new ArrayList<>()).add(v);
            }
        }
        for (Vector3 v : across) {
            points.computeIfAbsent(new Cell((int) Math.floor(v.x / cell), (int) Math.floor(v.y / cell)),
                  k -> new ArrayList<>()).add(v);
        }
        if (points.isEmpty()) { return; }
        Set<Vector3> neighbours = Collections.newSetFromMap(new IdentityHashMap<>());
        neighbours.addAll(across);
        // By position: the cuts are an identity set, whose order changes from build to build, and of near points on
        // one spot the first is kept (taken).
        points.values().forEach(list -> list.sort(Comparator.<Vector3>comparingDouble(v -> v.x)
              .thenComparingDouble(v -> v.y).thenComparingDouble(v -> v.z)));
        Map<Face, List<Face>> split = new IdentityHashMap<>();
        var inside = new TreeMap<Float, Vector3>();
        Set<Spot> taken = new HashSet<>();
        Vector3 d = new Vector3(), offset = new Vector3();
        // Only a face with an unpaired edge can need a split.
        int open = single.nextSetBit(0);
        while (open >= 0) {
            int face = open / 3;
            open = single.nextSetBit(3 * (face + 1));
            var f = all.get(face);
            for (int i = 0; i < 3; i++) {
                Vector3 p = corner(f, i), q = corner(f, i + 1);
                if (!single.get(3 * face + i)) { continue; }
                d.set(q).sub(p);
                inside.clear();
                taken.clear();
                taken.add(used.get(p));
                taken.add(used.get(q));
                for (int x = (int) Math.floor(Math.min(p.x, q.x) / cell);
                      x <= Math.floor(Math.max(p.x, q.x) / cell); x++) {
                    for (int y = (int) Math.floor(Math.min(p.y, q.y) / cell);
                          y <= Math.floor(Math.max(p.y, q.y) / cell); y++) {
                        for (Vector3 v : points.getOrDefault(new Cell(x, y), List.of())) {
                            float u = offset.set(v).sub(p).dot(d) / d.len2();
                            // A neighbour's point only where it lies on the edge itself: one a hair off a sloped edge
                            // would cut slivers whose float normals point anywhere.
                            float limit = neighbours.contains(v) ? tolerance / 100 : tolerance;
                            if (u > 0 && u < 1 && offset.set(p).mulAdd(d, u).dst(v) <= limit
                                  && v.dst(p) > 10 * tolerance && v.dst(q) > 10 * tolerance
                                  && taken.add(new Spot(v))) { inside.put(u, v); }
                        }
                    }
                }
                if (inside.isEmpty()) { continue; }
                var pieces = split.computeIfAbsent(f, key -> {
                    List<Face> result = new ArrayList<>(inside.size() + 1);
                    result.add(key);
                    return result;
                });
                splitEdge(pieces, p, q, inside);
            }
        }
        for (var list : lists) {
            for (int i = list.size() - 1; i >= 0; i--) {
                var pieces = split.get(list.get(i));
                if (pieces != null) {
                    list.remove(i);
                    list.addAll(i, pieces);
                }
            }
        }
        if (reservedRoad.stream().anyMatch(split::containsKey)) {
            List<Face> road = new ArrayList<>();
            reservedRoad.forEach(f -> road.addAll(split.getOrDefault(f, List.of(f))));
            reservedRoad.forEach(reservedFaces::remove);
            reservedRoad = List.copyOf(road);
            reservedFaces.addAll(road);
        }
    }

    /** Grid cuts, road vertices and the points where a cut crosses an interior edge of a level top. */
    private Set<Vector3> joints() {
        if (reservedRoad.isEmpty() && (bank == null || bank.cut.isEmpty())) { return Set.of(); }
        Set<Vector3> points = Collections.newSetFromMap(new IdentityHashMap<>());
        if (bank != null) { points.addAll(bank.cut); }
        reservedRoad.forEach(f -> points.addAll(List.of(f.a(), f.b(), f.c())));
        // Road sweeps cut the interior of both natural tops and paved slabs. The adjoining triangle
        // must share those stations even if the road never reaches it.
        if (!reservedRoad.isEmpty() && !tile.liquid().present()) {
            for (var face : faces) {
                if (face.finish() != Finish.TOP || reservedFaces.contains(face)) { continue; }
                for (int i = 0; i < 3; i++) {
                    var point = corner(face, i);
                    if (point.z == center.z) { points.add(point); }
                }
            }
        }
        return points;
    }

    /**
     * The neighbours' road vertices on this hex's outline, within a thousandth of a hex of a shared edge in plan: a
     * road stands its stations there, where this hex's ground may run as one edge (#closeTJunctions).
     */
    private List<Vector3> acrossRoad() {
        List<Vector3> result = new ArrayList<>();
        float tolerance = .001f * BoardGeometry.hexScale();
        for (int d = 0; d < 6; d++) {
            var next = scene.neighbor(tile, d);
            if (next == null) { continue; }
            int edge = Math.floorMod(1 - d, 6);
            Vector3 a = BoardGeometry.corner(tile.coords(), 0, edge);
            Vector3 b = BoardGeometry.corner(tile.coords(), 0, edge + 1);
            float dx = b.x - a.x, dy = b.y - a.y, length2 = dx * dx + dy * dy;
            for (var f : road(scene, next)) {
                for (Vector3 v : List.of(f.a(), f.b(), f.c())) {
                    float along = ((v.x - a.x) * dx + (v.y - a.y) * dy) / length2;
                    float off = Math.abs((v.x - a.x) * dy - (v.y - a.y) * dx) / (float) Math.sqrt(length2);
                    if (along >= 0 && along <= 1 && off <= tolerance) { result.add(v); }
                }
            }
        }
        return result;
    }

    private static Vector3 corner(Face f, int i) { return i % 3 == 0 ? f.a() : i % 3 == 1 ? f.b() : f.c(); }

    // Each previous cut leaves exactly one piece with this original directed edge. Joining its
    // opposite vertex to each station is linear even when many road crossings land on one side.
    private void splitEdge(List<Face> pieces, Vector3 from, Vector3 to, TreeMap<Float, Vector3> stations) {
        for (int i = 0; i < pieces.size(); i++) {
            var face = pieces.get(i);
            for (int j = 0; j < 3; j++) {
                if (corner(face, j) != from || corner(face, j + 1) != to) { continue; }
                var opposite = corner(face, j + 2);
                var left = from;
                for (var cut : stations.entrySet()) {
                    var point = new Vector3(cut.getValue());
                    relief.interpolateShade(from, to, cut.getKey(), point);
                    pieces.add(new Face(left, point, opposite, face.finish(), face.landEdge(), face.scatter()));
                    left = point;
                }
                pieces.set(i, new Face(left, to, opposite, face.finish(), face.landEdge(), face.scatter()));
                return;
            }
        }
    }

    /** Neighbours must have completed construction; only their immutable edge topography is borrowed. */
    List<Face> walls(BoardScene scene, float floor, Map<Coords, BoardSurface> neighbors) {
        if (tile.bare() && !columns) { scene = this.scene; }
        if (farHex) {
            // The far level's own walls, the ones it draws (#farWalls): picking meets what is drawn.
            if (wallFaces == null || wallFloor != floor) {
                List<Face> far = new ArrayList<>();
                farWalls(scene, floor).values().forEach(far::addAll);
                wallFaces = far;
                wallFloor = floor;
            }
            return wallFaces;
        }
        if (wallFaces == null || wallFloor != floor) {
            if (columns || BoardFeatures.shaft(tile)) {
                wallFaces = straightWalls(sides(scene, floor, neighbors));
            } else { wallFaces = reserveWalls(relief.walls(sides(scene, floor, neighbors), neighbors), floor); }
            if (canal) { wallFaces = openRamps(wallFaces); }
            wallFaces.addAll(retainingWalls);
            for (int d = 0; d < 6; d++) {
                var lower = scene.tile(tile.coords().translated(d));
                if (lower == null || lower.elevation() >= form.elevation()) { continue; }
                for (var tunnel : BoardTunnel.entrances(scene, lower)) { tunnel.cut(wallFaces, relief); }
            }
            // The walls meet the hex's own ground at the bank's grid cuts and the road's vertices (#closeTJunctions).
            if (!columns) {
                wallFaces = new ArrayList<>(wallFaces);
                closeTJunctions(List.of(faces.subList(0, faces.size() - rough.size()), wallFaces), joints(),
                      acrossRoad());
            }
            wallFloor = floor;
        }
        return wallFaces;
    }

    private void cuts(Vector3 a, Vector3 b, TreeSet<Float> cuts) {
        float dx = b.x - a.x, dy = b.y - a.y;
        float length2 = dx * dx + dy * dy;
        for (Face face : edgeTopography) {
            for (Vector3 point : List.of(face.a(), face.b(), face.c())) {
                if (Math.abs(dx * (point.y - a.y) - dy * (point.x - a.x)) < 0.02f) {
                    float t = ((point.x - a.x) * dx + (point.y - a.y) * dy) / length2;
                    if (t > 0.001f && t < 0.999f) {
                        cuts.add(Math.round(t * 100000) / 100000f);
                    }
                }
            }
        }
    }

    /** See {@link #shoreShifts}. */
    private void settleRelief() {
        if (columns) { return; }
        // The next stretch of a raised river can still carry the same cliff above the meadow below.
        if (tile.liquid().present() && !tile.liquid().volcanic() && !tile.frozen()) {
            gorgeRock = BoardRelief.gorgeRock(scene, tile);
        }
        for (int k = 0; k < 6; k++) {
            shoreShifts[k] = tile.backdrop().present() ? new float[2] : relief.shoreShift(k);
            wetCliffs[k] = relief.wetCliff(k);
        }
    }

    /** Corner k as the shore moves it (see {@link BoardRelief#shoreShift}). */
    private Vector3 moved(int k) {
        if (columns) { return new Vector3(corners[k]); }
        return new Vector3(corners[k]).add(shoreShifts[k][0], shoreShifts[k][1], 0);
    }

    /** Road profiles and graded banks precede relief; flat concrete and other ground already include the fit. */
    private Vector3 topographyCorner(int k) {
        return moved(Math.floorMod(k, 6));
    }

    /** Whether connected liquid continues across this edge, which a bank never crosses and only a fall descends. */
    boolean mouth(int edge) {
        return (openMouths & 1 << edge) != 0;
    }

    /**
     * Only the higher column contributes a shared wall; road gates meet at the same height. Under a fall the wall
     * stands beneath its crest, from the ledge the water pours over down to the pool below.
     */
    List<Side> sides(BoardScene scene, float floor) {
        return sides(scene, floor, Map.of());
    }

    /** A cut has two heights at its shoulder. Select the interval's roof inside it, then use that roof's endpoint. */
    private float edgeHeight(Vector3 point, Vector3 interval) {
        if (interval == null) { return height(edgeTopography, point.x, point.y); }
        float x = interval.x + (center.x - interval.x) * .0001f;
        float y = interval.y + (center.y - interval.y) * .0001f;
        float highest = Float.NEGATIVE_INFINITY, result = Float.NEGATIVE_INFINITY;
        for (Face face : edgeTopography) {
            float sample = face.height(x, y, 0);
            if (sample > highest) {
                // Merging nearly coincident edge cuts can put the endpoint just beyond this triangle.
                // Continue the selected roof's plane instead of falling back to the higher uncut slab.
                Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
                float endpoint = face.a().z - (normal.x * (point.x - face.a().x)
                      + normal.y * (point.y - face.a().y)) / normal.z;
                if (Float.isFinite(endpoint)) { highest = sample; result = endpoint; }
            }
        }
        return Float.isFinite(result) ? result : height(edgeTopography, point.x, point.y);
    }

    /** The build's completed surfaces save reconstructing neighbouring tops; the lookup is not retained. */
    List<Side> sides(BoardScene scene, float floor, Map<Coords, BoardSurface> neighbors) {
        if (tile.bare() && !columns) { scene = this.scene; }
        if (tile.backdrop().present()) { return List.of(); }
        List<Side> result = new ArrayList<>();
        for (int edge = 0; edge < 6; edge++) {
            // The edge as the shore moves its corners, where both hexes' tops meet.
            Vector3 a = moved(edge), b = moved((edge + 1) % 6);
            BoardScene.Tile neighbor = neighbor(scene, edge);
            // An aerospace picking plane has no solid ground to hide this column's exposed side.
            if (neighbor != null && neighbor.backdrop().present()) { neighbor = null; }
            // The basin already joins the bed to this apron. Its nominal uphill level is not a second wall.
            if (!columns && wetCliffs[edge] && neighbor != null && neighbor.elevation() < form.elevation()) { continue; }
            if (mouth(edge) && neighbor != null && neighbor.elevation() == form.elevation()) {
                continue; // Beds of one level share their mouth's profile and their banks' top: nothing stands between.
            }
            // Water at this dry hex's level owns the bank between them: its sculpted shore rises to this hex's top.
            if (!columns && neighbor != null && neighbor.liquid().present() && !form.liquid().present()
                  && neighbor.elevation() == form.elevation() && relief.sculpted()) { continue; }
            BoardSurface adjacent = neighbor == null ? null : neighbors.get(neighbor.coords());
            // A far neighbour (this hex keeps DISTANT, #keepsDistant): met as a DISTANT chunk's edge meets it.
            if (neighbor != null && (adjacent == null || columns && !adjacent.columns || adjacent.farHex)) {
                adjacent = columns ? columns(scene, neighbor, lod) : new BoardSurface(scene, neighbor, false, lod);
            }
            // The basin owns the submerged cliff. The upper column stops at its rim instead of drawing
            // another wall over the same concrete quay or drowned cliff down to the seabed.
            boolean basin = !columns && adjacent != null && adjacent.wetCliffs[(edge + 3) % 6];
            // Compare both profiles at the same edge parameter, in each profile's own coordinate space.
            // Sampling a road at the shifted shore instead samples inside its ramp and leaves its wall short.
            Vector3 roofA = topographyCorner(edge), roofB = topographyCorner(edge + 1);
            Vector3 footA = adjacent == null ? null : adjacent.topographyCorner(edge + 4);
            Vector3 footB = adjacent == null ? null : adjacent.topographyCorner(edge + 3);
            TreeSet<Float> cuts = new TreeSet<>(List.of(0f, 1f));
            cuts(roofA, roofB, cuts);
            if (adjacent != null) {
                adjacent.cuts(footA, footB, cuts);
            }
            // The stretch of the edge a crest spans, where its own wall replaces the straight one.
            Crest crest = crests[edge];
            float spanA = crest == null ? 2 : joinA[edge] != null ? 0 : along(a, b, crest.a());
            float spanB = crest == null ? 2 : joinB[edge] != null ? 1 : along(a, b, crest.b());
            List<Float> points = new ArrayList<>(cuts);
            int previous = 0;
            for (int i = 1; i < points.size(); i++) {
                float from = points.get(previous), to = points.get(i);
                // Merge nearly coincident cuts into the next interval instead of leaving a slit in the wall.
                if (to - from < 0.0001f) { continue; }
                previous = i;
                if (from > spanA - 0.0001f && to < spanB + 0.0001f) { continue; }
                // A graded bank or a bed running right up to the quay already meets the other pool.
                // Sampling the dry rim at the endpoint would put a vertical fin across the mouth.
                if (!columns && mouth(edge) && waterSlope(form, neighbor)) {
                    int corner = from + to < 1 ? edge : edge + 1;
                    if (relief.sharedStreamBank(corner) || relief.wetCliffCorner(corner)) { continue; }
                }
                Vector3 start = new Vector3(a).lerp(b, from);
                Vector3 end = new Vector3(a).lerp(b, to);
                boolean graded = ramps != 0 || roadCut || adjacent != null && (adjacent.ramps != 0 || adjacent.roadCut);
                // Graded roads and gentle liquid mouths need their exact endpoints, including beside water;
                // inset samples shorten the wall at the bank's breaks and leave pinholes along the ramp.
                boolean inset = !graded && !waterSlope(form, neighbor);
                float sampleA = inset ? from + (to - from) * .001f : from;
                float sampleB = inset ? to - (to - from) * .001f : to;
                // A road cut is discontinuous; both endpoints must come from this interval's own roof.
                Vector3 interval = graded ? new Vector3(roofA).lerp(roofB, (from + to) / 2) : null;
                start.z = edgeHeight(new Vector3(roofA).lerp(roofB, sampleA), interval);
                end.z = edgeHeight(new Vector3(roofA).lerp(roofB, sampleB), interval);
                Vector3 lowerInterval = graded && adjacent != null ? new Vector3(footA).lerp(footB, (from + to) / 2) : null;
                float lowA = adjacent == null ? floor : basin ? neighbor.elevation() * BoardGeometry.level()
                      : adjacent.edgeHeight(new Vector3(footA).lerp(footB, sampleA), lowerInterval);
                float lowB = adjacent == null ? floor : basin ? neighbor.elevation() * BoardGeometry.level()
                      : adjacent.edgeHeight(new Vector3(footA).lerp(footB, sampleB), lowerInterval);
                float dA = start.z - lowA, dB = end.z - lowB;
                if (dA < -0.001f && dB > 0.001f) {
                    float t = -dA / (dB - dA);
                    start.lerp(end, t);
                    lowA = start.z;
                } else if (dB < -0.001f && dA > 0.001f) {
                    float t = dA / (dA - dB);
                    end.set(new Vector3(start).lerp(end, t));
                    lowB = end.z;
                }
                if (Math.max(start.z - lowA, end.z - lowB) > 0.01f) {
                    result.add(new Side(start, end, Math.min(start.z, lowA), Math.min(end.z, lowB), edge));
                }
            }
            if (crest != null) {
                for (int i = 0; i < SHORE_SEGMENTS; i++) {
                    Vector3 start = new Vector3(bedOutline[edge * SHORE_SEGMENTS + i]);
                    Vector3 end = new Vector3(bedOutline[(edge * SHORE_SEGMENTS + i + 1) % bedOutline.length]);
                    float lowA = adjacent == null ? floor : basin ? neighbor.elevation() * BoardGeometry.level()
                          : adjacent.height(adjacent.edgeTopography, start.x, start.y);
                    float lowB = adjacent == null ? floor : basin ? neighbor.elevation() * BoardGeometry.level()
                          : adjacent.height(adjacent.edgeTopography, end.x, end.y);
                    if (Math.max(start.z - lowA, end.z - lowB) > 0.01f) {
                        result.add(new Side(start, end, Math.min(start.z, lowA), Math.min(end.z, lowB), edge));
                    }
                }
            }
        }
        return result;
    }

    /** Where p lies along the edge from a to b, 0 at a and 1 at b. */
    private static float along(Vector3 a, Vector3 b, Vector3 p) {
        float dx = b.x - a.x, dy = b.y - a.y;
        return ((p.x - a.x) * dx + (p.y - a.y) * dy) / (dx * dx + dy * dy);
    }
}
