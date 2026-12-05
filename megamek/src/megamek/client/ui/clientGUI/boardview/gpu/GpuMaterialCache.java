/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.g3d.shaders.DefaultShader;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Frustum;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;
import megamek.logging.MMLogger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL31;

/**
 * The ground material cache: the canonical material of level, dry ground tops, as the close view shows it
 * (terrain-sculpt.frag, materialFillFlag), averaged exactly into the world-locked pages of a mip pyramid
 * ({@link GpuPageCache}) and read back by a cached-lit program (materialCachedFlag), which adds the live layers and the
 * lighting. Zooming out only reads coarser pages and mips: nothing in a page depends on the view.
 * <p>
 * The fill renders the material in base tiles of {@link #TILE} texels at {@link #CLOSE_PIXEL}, world-aligned, and
 * reduces each to exact means; a page of level v (interior and gutters, 256·2^v base texels) is 2^v x 2^v base tiles,
 * whose means at v to v+2 make its three levels. So every page, gutters included, holds exact averages on one grid, and
 * a page's mip k is level v+k. Each level is then sharpened ({@link #SHARPEN}) where a top covers it, so the trilinear
 * read lands on the plain average of the pixel's footprint instead of softening it twice. A page one level coarser is
 * copied from its sixteen built children instead, at once. The first view's pages build behind the loading stage
 * ({@link #prewarm}).
 * <p>
 * A frame reads the level its pixels need for the whole view, so neighbouring pages always filter alike. A chunk's
 * tops draw cached ({@link #material}) where every cache page under them is built at that level, else directly,
 * which looks the same: after a zoom or a detail change they draw directly until their pages are built, never from a
 * coarser page, whose blur would sharpen page by page. Where the storage cannot hold the view's pages, those furthest
 * from its centre draw directly. Admission completes chunks, whose ranges can draw cached inside a partly covered
 * mesh page. Its storage follows the scene's pixel count, within the video memory.
 * <p>
 * Steep natural walls, which no page seen from above can hold, are charted ({@link Charts}): each chunk's walls lie
 * flat in its cell of a region of the same plane past the board's north edge, where their pages build and mip as the
 * tops' do, at the levels up to {@link #WALL_TOP}, read through a second page table ({@link #WALL_BINDING}).
 */
final class GpuMaterialCache {
    private static final MMLogger LOGGER = MMLogger.create(GpuMaterialCache.class);
    /**
     * {@code -Dmegamek.gpu.materialCache=false} keeps every top on its own program (the split stays). With the terrain
     * field the cache is never made (no pages, framebuffers, programs or fill): its ground draws directly.
     */
    static final boolean ENABLED = !"false".equals(System.getProperty("megamek.gpu.materialCache"))
          && !TerrainField.ON;
    /** {@code -Dmegamek.gpu.materialCacheSplit=false} builds no cache tops at all, as before the cache. */
    static final boolean SPLIT = !"false".equals(System.getProperty("megamek.gpu.materialCacheSplit"));
    private static final String TOP = "#cacheTop";
    private static final String CACHED = "#cached";
    /**
     * Page texels a side, a gutter along each edge, and the mip levels each page keeps: the view's level is chosen so
     * reads take mips 0 and 1 only (begin), whose footprints stay within the gutter; mip 2 lets a page's parent be
     * copied from it.
     */
    static final int PAGE_TEXELS = 256, GUTTER = 8, LEVELS = 3;
    /** Base tile texels a side, and its levels; a level-v page is 2^v base tiles a side. */
    private static final int TILE = 256, TILE_LEVELS = 9;
    /** The pyramid's coarsest level: its tiles' last level still holds one texel. */
    private static final int TOP_LEVEL = TILE_LEVELS - LEVELS;
    /**
     * The first coarse level: its pages render the material directly at their own texel, 4x multisampled (the source
     * maps' mips filtering the rest), in one step whatever their level. Finer levels are exact means of 2^v x 2^v base
     * tiles at the close view's texel.
     */
    private static final int COARSE = Integer.getInteger("megamek.gpu.materialCacheCoarse", 2);
    /** The uniform block binding of the page table (MaterialCachePages); no other program uses uniform blocks. */
    static final int BINDING = 1;
    /** The walls' page table and its binding: a wall's cached-lit program reads MaterialCachePages there. */
    private static final int WALL_TABLE = 1;
    static final int WALL_BINDING = 2;
    /**
     * The coarsest level walls are read at: their slots start on, and stay apart by, a mip-2 texel of it
     * ({@link Charts#ALIGN}). Coarser views draw them directly.
     */
    static final int WALL_TOP = 3;
    /** The id suffix of a wall's material, whose mesh carries each vertex's chart position ({@link #CHART}). */
    private static final String WALL = "#cacheWall";
    /** A wall vertex's place in its chart: world units in the wall region (a generic attribute, no Attribute type). */
    static final String CHART = "a_wallChart";
    /**
     * Colour and height; the sum of the unit normals with the coverage; cavity, relief, the intrinsic GGX alpha^2 and a
     * field's share (terrain-biome.glsl, cachedField). All premultiplied by the coverage, 8 bits each (12 bytes a texel): the cached ground is dielectric and does not
     * scatter (GpuTerrain.cachesGround).
     */
    private static final String[] SAMPLERS = { "u_cacheColour", "u_cacheMoments", "u_cacheDetail" };
    private static final int[] FORMATS = { GL30.GL_SRGB8_ALPHA8, GL30.GL_RGBA8, GL30.GL_RGBA8 };
    /**
     * Interior texels a scene pixel may need: 2 x 2 at a level's coarse end, times the isometric view's longer pixel
     * along the ground (√3), and a quarter more for the pages cut by the view's edges and the ring around them.
     */
    private static final float TEXELS_PER_PIXEL = 4 * 1.732f * 1.25f;
    /**
     * The pages a board's charted walls take, in units of its tops': their slots leave room around each wall, and a
     * view needs every wall it sees whichever way it faces (Kozice Valley: 1.6 to 2.0 times the tops' pages at levels
     * 0 to 2).
     */
    private static final int WALL_PAGES = 2;
    /**
     * Page memory, MiB: {@code -Dmegamek.gpu.materialCacheMiB}, else half of what the driver reports free when the
     * storage is allocated (capacity), else this.
     */
    private static final long DEFAULT_CAP_MIB = 512;
    private static final Long CAP_MIB = Long.getLong("megamek.gpu.materialCacheMiB");
    /** Layers the view's pages leave free, so a stale page always finds a spare to rebuild in. */
    private static final int SPARES = 8;
    /** Frames a changed scene size must hold before the storage follows it. */
    private static final int SETTLE_FRAMES = 30;
    /** The base tiles' texel, metres: the close view's pixel, whose material every page holds averaged. */
    static final float CLOSE_PIXEL = Float.parseFloat(System.getProperty("megamek.gpu.materialCacheClosePixel", ".1"));
    /**
     * The finest view pixel (metres, its shorter axis) the cache serves: closer views draw directly. Its own texel, so
     * level tops are never magnified; an override below {@link #CLOSE_PIXEL} would magnify level 0.
     */
    static final float MIN_PIXEL_METRES = Float.parseFloat(System.getProperty("megamek.gpu.materialCachePixel",
          Float.toString(CLOSE_PIXEL)));
    /**
     * Each level's sharpening, the separable kernel (-a, 1 + 2a, -a): the trilinear read's own blur taken back, so the
     * read matches the plain average of a pixel's footprint. Colour, height, cavity and relief; the normals' sums,
     * coverage and roughness stay exact means.
     */
    static final float SHARPEN = Float.parseFloat(System.getProperty("megamek.gpu.materialCacheSharpen", ".15"));
    /** A face counts as level from this normal Z: the same at every detail. */
    private static final float LEVEL_Z = .999f;
    /**
     * The steepest top, its normal's Z: the pages hold a slope from above, stretched by up to 1/Z along its fall line.
     * Steeper banks and cliffs are walls ({@link #wall}).
     */
    private static final float SLOPE_Z = .7f;
    /** The lowest normal Z a charted wall may have: a few degrees past vertical, as natural cliffs lean. */
    private static final float LEAN = -.1f;
    /** The fill's GPU time a frame (a target), and its CPU time (a bound); a loading frame's prewarm takes more. */
    private static final long FILL_NANOS = 2_000_000, FILL_CPU_NANOS = 3_000_000, PREWARM_NANOS = 30_000_000;
    /** Direct terrain is already complete; optional cache baking must not hold the loading screen indefinitely. */
    private static final long PREWARM_LIMIT_NANOS = 250_000_000;
    /**
     * Set by the GPU test tasks (gpuBoardSmoke, gpuBoardLargeMapTest): a frame builds every page it needs, within
     * {@link #AT_ONCE_NANOS}. No frame a test reads then draws a top directly while its pages build, however the test
     * settles; the pages built are the same.
     */
    private static final boolean FILL_AT_ONCE = Boolean.getBoolean("megamek.gpu.materialCacheFillAtOnce");
    private static final long AT_ONCE_NANOS = 60_000_000_000L;

    /** Draws the cache tops that reach a world rectangle (world units) with the fill programs, from {@code camera}. */
    interface Tops {
        void draw(Camera camera, float minX, float minY, float maxX, float maxY);
    }

    /**
     * A chunk's cache tops or walls this frame: its id, bounds in the pages' plane (world units: the tops',
     * or each seen wall slot's) and generation (#chunk); walls also each slot's centre on the board, which orders their
     * pages.
     */
    private record Chunk(int id, List<BoundingBox> bounds, List<Vector3> centres, int since) { }

    /** One independently drawable region: all of a chunk's visible tops, or all of its visible wall charts. */
    private record Region(Set<Long> pages, float distance, boolean resident) { }

    /** What end() leaves for the frame's draws and diagnostics. */
    private record Result(boolean active, boolean exact, int under, int admitted, int walled, int wallsOutside,
          int[] cachedChunks, int[] cachedWalls, GpuPageCache.Status pages) { }

    /** Read-only render-thread snapshot for Tuning; bytes describe requested GPU storage, not driver overhead. */
    record Status(String state, boolean active, long allocatedBytes, long pageBytes, GpuPageCache.Status pages,
          int level, int requested, int admitted, int wallsOutside,
          int topChunks, int cachedTopChunks, int wallChunks, int cachedWallChunks, String capacityReason) { }

    /** Page memory and where it came from: half the driver's free memory, a configured budget or the default. */
    record Budget(long bytes, String source) { }

    /** A page of any level, hashed as the page cache keys it: a record's own hash repeats along nearby rows. */
    private record PageKey(int at, int x, int y) {
        @Override
        public int hashCode() { return Long.hashCode(GpuPageCache.key(at, x, y)); }
    }

    private final GpuPageCache pages = new GpuPageCache(PAGE_TEXELS, GUTTER, LEVELS, TOP_LEVEL + 1, FORMATS);
    // A top's cached-lit twin, and the generic copy its fill draws: both serve every family alike (GpuFamilyPrograms),
    // so no family programs link for the cache.
    private final Map<Material, Material> twins = new IdentityHashMap<>(), generics = new IdentityHashMap<>();
    private final OrthographicCamera fillCamera = new OrthographicCamera();
    // The base tile: its targets with every level, its depth, the framebuffers that draw and copy it and that draw into
    // a page, and the programs that reduce and sharpen.
    private final int[] tiles = new int[FORMATS.length];
    private int tileFramebuffer, tileDepth, readFramebuffer, drawFramebuffer, pageFramebuffer, mipVertices;
    // A coarse page's multisampled render: its framebuffer, its targets' and its depth's storage.
    private int coarseFramebuffer, coarseDepth;
    private final int[] coarseTargets = new int[FORMATS.length];
    private ShaderProgram means, sharpen;
    private boolean active, usable = true, enabled = ENABLED, prewarmed = true, hasWalls;
    /** Whether the last load had cache tops (allocate): the switch turned on again allocates for them. */
    private boolean haveTops;
    /** The loading stage's close-up probe: nothing fills meanwhile, nothing is freed. */
    private boolean paused;
    private long prewarmStarted;
    /** Render-thread diagnostic only; never persisted or baked into the cached material. */
    private boolean debug;
    private static final float[][] DEBUG_LEVELS = {
          { .05f, 1, .1f }, { .05f, 1, 1 }, { .08f, .2f, 1 }, { .5f, .1f, 1 },
          { 1, .05f, 1 }, { 1, 1, .05f }, { 1, .4f, .03f }
    };
    // The board's extent (world units), its world metre, and the latest allocation limits.
    private final BoundingBox board = new BoundingBox();
    private float metre = 1;
    private long limit = -1;
    private final Supplier<Budget> budgets;
    private Budget memoryBudget;
    private int arrayLimit, demand, retainedCapacity;
    private long framePixels;
    /** The render size (pixels) the pool was last sized for: it is sized again only when that changes. */
    private long poolPixels;
    private String limitReason = "Not allocated", capacityReason = "Not allocated";
    // A scene size the storage does not fit yet, and the frames it has held.
    private int resized, settled;
    // The texel the fill evaluates the material at (u_cacheClosePixel): a base tile's, or a coarse page's.
    private float fillTexel = CLOSE_PIXEL;
    // This frame: the level its pixels need, the pages under the view and how many of them the storage holds, and
    // whether every visible top and wall draws cached from current pages.
    private int level, under, admitted;
    private boolean exact;
    // The chunks with cache tops or walls (all, those near the pages this frame builds), the visible tops and walls,
    // the chunks whose tops/walls draw cached, how many wall pages the frame needs and how many its table leaves out.
    private final List<BoundingBox> topBounds = new ArrayList<>(), nearBounds = new ArrayList<>();
    private final BoundingBox near = new BoundingBox();
    private final List<Chunk> visible = new ArrayList<>(), walls = new ArrayList<>();
    private final IntArray cachedChunks = new IntArray(), cachedWalls = new IntArray();
    private int walled, wallsOutside;
    // What the last end() worked from (the level, view, chunks and storage, as exact bits) and what it left, the pages'
    // changes after it, whether its build finished and whether it changed nothing: a frame with the same inputs then
    // takes its result (#end).
    private final IntArray inputs = new IntArray(), lastInputs = new IntArray();
    private Result last;
    private long lastChanges;
    private boolean built, still;
    // Pages copied from their children: their mip 2 only approximates the next level, so none is copied from them.
    private final Set<PageKey> copied = new HashSet<>();
    // Detail changes so far (detailChanged), and the one each page's build finished at: a change over a page in the
    // middle of its build restarts it (GpuPageCache.invalidate), so its content is drawn from the geometry of then.
    private int generation;
    private final Map<PageKey, Integer> stamps = new HashMap<>();
    private Camera view;
    private Tops tops;
    // Whether this frame may build pages: the fill's programs are ready.
    private boolean filling;
    // The last view frame's CPU time in end() and the steps it built (diagnostics).
    private long endNanos, endSteps;

    GpuMaterialCache() { this(GpuMaterialCache::memory); }

    /** The native allocation checks supply controlled driver snapshots instead of depending on other applications. */
    GpuMaterialCache(Supplier<Budget> budgets) { this.budgets = budgets; }

    // ---- Tops: which faces and materials ----

    /**
     * A sculpt material whose level tops are cached: natural ground or pavement, alone or blended; not volcanic or iced.
     * A blend's live layers take its covers' plain proportions (terrain-sculpt.frag), so covers whose live effects
     * follow the height-blended weights stay direct: sand (its windows onto the substrate), fungus (the level grade) and
     * lunar ground (its regolith light). Bounce light, rain, wind and ground damage follow the mixture rather than each
     * patch. Pavement keeps its per-pixel occlusion live; like natural ground, its cached tops have no parallax.
     */
    static boolean cacheable(Material material) {
        if (!SPLIT || GpuTessellation.curved(material)) { return false; }
        var sculpt = (FloatAttribute) material.get(GpuTerrain.Sculpt.TYPE);
        if (sculpt == null || sculpt.value >= BoardSurfaceBlend.CRUST || material.has(GpuMagmaShader.TYPE)
              || material.has(GpuIceShader.TYPE)) { return false; }
        var blend = (GpuSurfaceBlend) material.get(GpuSurfaceBlend.TYPE);
        if (blend != null) {
            for (float family : blend.families) {
                if (family >= BoardSurfaceBlend.CRUST || family == BoardScene.Surface.SAND.ordinal()
                      || family == BoardScene.Surface.FUNGUS.ordinal() || family == BoardScene.Surface.LUNAR.ordinal()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The material a chunk's cache tops draw in: the same attributes, so the same programs, under its own id. */
    static Material top(Material material) {
        Material copy = new Material(material);
        copy.id = material.id + TOP;
        return copy;
    }

    static boolean isTop(Material material) { return material.id.endsWith(TOP); }

    /** The twin a top's cached draw takes: the cached-lit program of the generic variant. */
    static boolean isCached(Attributes material) { return material instanceof Material m && m.id.endsWith(CACHED); }

    /**
     * A face of ground or of a natural bank (a cliff of up to two levels, whose low caprock stands over none of its own
     * faces; no panel or pit wall) that lies level or slopes gently ({@link #SLOPE_Z}), in a hex that no biome cover but
     * fields reaches ({@link #uncovered}): the canonical material holds their ground, and its weathering follows the
     * cover. Water over it stays live (absorption, the column's tint, caustics), its sediment and wet bank canonical:
     * both follow the face's own water level and palette. The hex's part ({@link #uncovered}) is the caller's, asked
     * once a hex, as for {@link #bed} and the walls (GpuTerrain#prepareSculpt).
     */
    static boolean top(BoardSurface surface, BoardSurface.Face face) {
        for (Vector3 p : new Vector3[] { face.a(), face.b(), face.c() }) {
            var shade = surface.relief.shade(p);
            if (shade == null || shade.kind() != BoardRelief.Kind.GROUND && (shade.kind() != BoardRelief.Kind.CLIFF
                  || !Float.isNaN(shade.projection()) || shade.level() > 0)) { return false; }
        }
        return normalZ(face) >= SLOPE_Z;
    }

    /**
     * An open water hex's bed face the cache can hold, as {@link #top}: level or sloping gently, and overlapped from
     * above by none of the hex's bank tops ({@code banks}): an undercut bank would stand over it in the pages.
     */
    static boolean bed(BoardSurface surface, BoardSurface.Face face, List<BoardSurface.Face> banks) {
        if (normalZ(face) < SLOPE_Z) { return false; }
        float lowest = Math.min(face.a().z, Math.min(face.b().z, face.c().z)), clearance = BoardRelief.metres(.05f);
        float touch = BoardRelief.metres(TOUCH);
        Vector3[] corners = { face.a(), face.b(), face.c() };
        float[] bounds = bounds(corners), axes = axes(corners);
        for (BoardSurface.Face bank : banks) {
            if (!(Math.max(bank.a().z, Math.max(bank.b().z, bank.c().z)) > lowest + clearance)) { continue; }
            Vector3[] other = { bank.a(), bank.b(), bank.c() };
            // The face slopes gently, so it has area in plan: apart in plan, an edge of one of them separates them.
            if (apart(bounds, bounds(other))) { continue; }
            if (overlap(corners, axes, other, axes(other), touch)) { return false; }
        }
        return true;
    }

    /** How far, in metres, two triangles may overlap along a shared edge and still count as only touching. */
    private static final float TOUCH = .01f;

    /**
     * Whether two triangles overlap in XY by more than {@code touch} (BoardRelief.metres of {@link #TOUCH}) along a
     * shared edge (separating axes), given each triangle's {@link #axes}, which a caller may keep.
     */
    private static boolean overlap(Vector3[] a, float[] axesA, Vector3[] b, float[] axesB, float touch) {
        for (float[] axes : new float[][] { axesA, axesB }) {
            for (int i = 0; i < 9; i += 3) {
                float nx = axes[i], ny = axes[i + 1], length = axes[i + 2];
                if (length == 0) { continue; }
                float minA = Float.MAX_VALUE, maxA = -Float.MAX_VALUE, minB = Float.MAX_VALUE, maxB = -Float.MAX_VALUE;
                for (int k = 0; k < 3; k++) {
                    float pa = (a[k].x * nx + a[k].y * ny) / length, pb = (b[k].x * nx + b[k].y * ny) / length;
                    minA = Math.min(minA, pa);
                    maxA = Math.max(maxA, pa);
                    minB = Math.min(minB, pb);
                    maxB = Math.max(maxB, pb);
                }
                if (maxA <= minB + touch || maxB <= minA + touch) { return false; }
            }
        }
        return true;
    }

    /** A triangle's XY bounds: least and greatest x, then least and greatest y. */
    private static float[] bounds(Vector3[] t) {
        return new float[] { Math.min(t[0].x, Math.min(t[1].x, t[2].x)), Math.max(t[0].x, Math.max(t[1].x, t[2].x)),
              Math.min(t[0].y, Math.min(t[1].y, t[2].y)), Math.max(t[0].y, Math.max(t[1].y, t[2].y)) };
    }

    /**
     * Whether two triangles' bounds ({@link #bounds}) lie strictly apart in XY. When either triangle has area in plan,
     * {@link #overlap} then finds an axis that separates them, so it need not run.
     */
    private static boolean apart(float[] a, float[] b) {
        return a[1] < b[0] || b[1] < a[0] || a[3] < b[2] || b[3] < a[2];
    }

    /** A triangle's separating axes: each edge's normal in XY and its length (nx, ny, length, edge by edge). */
    private static float[] axes(Vector3[] t) {
        float[] axes = new float[9];
        for (int i = 0; i < 3; i++) {
            float nx = t[(i + 1) % 3].y - t[i].y, ny = t[i].x - t[(i + 1) % 3].x;
            axes[3 * i] = nx;
            axes[3 * i + 1] = ny;
            axes[3 * i + 2] = (float) Math.hypot(nx, ny);
        }
        return axes;
    }

    /** Whether a top lies level: the same at every detail. */
    static boolean level(BoardSurface.Face face) { return normalZ(face) >= LEVEL_Z; }

    private static float normalZ(BoardSurface.Face face) { return normalZ(face.a(), face.b(), face.c()); }

    private static float normalZ(Vector3 a, Vector3 b, Vector3 c) {
        Vector3 normal = new Vector3(b).sub(a).crs(c.x - a.x, c.y - a.y, c.z - a.z);
        float length = normal.len();
        return length > 0 ? normal.z / length : -1;
    }

    /**
     * Whether the fill holds what the biome stage makes of the hex: no biome but fields and no deck mud in it or beside
     * it (their cover reaches 14 m past a hex, less than a neighbour's width), and in it and beside it no molten or
     * frozen liquid and water of one palette at most (GpuBiomeSurface.aqueous: the stage mixes nothing in for one
     * palette). A field's ground does not follow the view but for its stand's colour as the plants thin out, which the
     * cached top lays live from the field's share the fill keeps (terrain-biome.glsl, cachedField). The hex's part of
     * {@link #top}: the height field's merged level tops ask it alone (TerrainField).
     */
    static boolean uncovered(BoardScene scene, BoardScene.Tile tile) {
        int palettes = 0;
        for (int direction = -1; direction < 6; direction++) {
            var near = direction < 0 ? tile : scene.neighbor(tile, direction);
            if (near == null) { continue; }
            var biome = BoardBiome.kind(near);
            if (biome != BoardScene.Biome.NONE && biome != BoardScene.Biome.FIELD || near.deckMud()) { return false; }
            if (near.liquid().present()) {
                if (!GpuBiomeSurface.aqueous(near)) { return false; }
                palettes |= 1 << GpuWaterShader.palette(near.liquid());
            }
        }
        return Integer.bitCount(palettes) < 2;
    }

    // ---- Walls: their charts ----

    /**
     * A natural wall's face the cache can chart: a cliff, bank or board cut (CLIFF shade at its corners),
     * {@link #steep}, in a hex that no biome cover but fields reaches ({@link #uncovered}: the caller's, as for
     * {@link #top}).
     */
    static boolean wall(BoardSurface surface, BoardSurface.Face face, BoardScene scene) {
        if (!steep(face.a(), face.b(), face.c())) { return false; }
        boolean cut = boardCut(scene, surface.tile, face.a(), face.b(), face.c());
        for (Vector3 p : new Vector3[] { face.a(), face.b(), face.c() }) {
            var shade = surface.relief.shade(p);
            if (shade == null || shade.kind() != BoardRelief.Kind.CLIFF || !cut && !Float.isNaN(shade.projection())) {
                return false;
            }
        }
        return true;
    }

    /**
     * A theme boundary's triangle of hex {@code tile} the cache can chart, as {@link #wall}: its pieces keep their
     * corners' kinds (GpuTerrain.sculptVertex: .5 a natural cliff or bank, .45 a fixed projection) instead of their
     * shades. Only the board's natural cut admits a fixed projection; poured walls still draw directly.
     */
    static boolean wall(BoardScene scene, BoardScene.Tile tile, MeshPartBuilder.VertexInfo a,
          MeshPartBuilder.VertexInfo b, MeshPartBuilder.VertexInfo c) {
        boolean natural = a.color.b == .5f && b.color.b == .5f && c.color.b == .5f;
        boolean cut = a.color.b == .45f && b.color.b == .45f && c.color.b == .45f
              && boardCut(scene, tile, a.position, b.position, c.position);
        return (natural || cut) && steep(a.position, b.position, c.position);
    }

    /** The natural board cut keeps its fixed texture projection in the fill, just as in the direct draw. */
    private static boolean boardCut(BoardScene scene, BoardScene.Tile tile, Vector3 a, Vector3 b, Vector3 c) {
        // Concrete's panel evaluator also changes occlusion, which the cache does not store.
        return tile.surface() != BoardScene.Surface.CONCRETE
              && scene.neighbor(tile, BoardGeometry.edgeDirection(Charts.facing(a, b, c))) == null;
    }

    /**
     * Whether a triangle is too steep for a top ({@link #SLOPE_Z}) but faces up, or down by no more than a few degrees
     * past vertical ({@link #LEAN}): an overhang's underside stays direct.
     */
    private static boolean steep(Vector3 a, Vector3 b, Vector3 c) {
        float z = normalZ(a, b, c);
        return z >= LEAN && z < SLOPE_Z;
    }

    /** The material a chunk's charted walls draw in: the same attributes, so the same programs, under its own id. */
    static Material wall(Material material) {
        Material copy = new Material(material);
        copy.id = material.id + WALL;
        return copy;
    }

    static boolean isWall(Material material) { return material.id.endsWith(WALL); }

    /** A wall's vertex layout: its material's own, then its chart position ({@link #CHART}). */
    static VertexAttributes chartLayout(VertexAttributes source) {
        VertexAttribute[] attributes = new VertexAttribute[source.size() + 1];
        for (int i = 0; i < source.size(); i++) { attributes[i] = source.get(i).copy(); }
        attributes[source.size()] = new VertexAttribute(VertexAttributes.Usage.Generic, 2, CHART, 6);
        return new VertexAttributes(attributes);
    }

    /** Whether a layout carries chart positions: a wall's, whose fill and cached-lit programs read them. */
    static boolean charted(VertexAttributes attributes) {
        // Chunk workers share layouts; libGDX's cached iterator is not safe across those workers.
        for (int i = 0; i < attributes.size(); i++) {
            if (attributes.get(i).alias.equals(CHART)) { return true; }
        }
        return false;
    }

    /** A layout without its chart positions: the one a wall's direct draws share with the other ground's programs. */
    static VertexAttributes uncharted(VertexAttributes attributes) {
        if (!charted(attributes)) { return attributes; }
        VertexAttribute[] plain = new VertexAttribute[attributes.size() - 1];
        for (int i = 0, j = 0; i < attributes.size(); i++) {
            if (!attributes.get(i).alias.equals(CHART)) { plain[j++] = attributes.get(i).copy(); }
        }
        return new VertexAttributes(plain);
    }

    /**
     * The sculpt vertex stage with a wall's chart (wallChartFlag): passed on to the cached-lit read, and in the fill
     * the wall drawn flat at it, keeping its depth and every other output.
     */
    static String vertex(String source) {
        source = GpuShaderSource.replaceOnce(source, "void main() {", """
              #ifdef wallChartFlag
              in vec2 a_wallChart;
              out vec2 v_wallChart;
              #endif
              void main() {""", "wall chart");
        String position = "gl_Position = u_projViewTrans * pos;";
        return GpuShaderSource.replaceOnce(source, position, position + """

              #ifdef wallChartFlag
              v_wallChart = a_wallChart;
              #ifdef materialFillFlag
              gl_Position = u_projViewTrans * vec4(a_wallChart, pos.z, 1.0);
              #endif
              #endif
              """, "wall chart");
    }

    /**
     * A chunk's wall charts. Its cell of the wall region (a part of the pages' plane past the board's north edge, twice
     * the chunk's extent a side) holds a slot for each edge of its hexes down which the ground drops: the walls a face
     * of the hex can face out over (it owns those down to its lower neighbours, BoardSurface.walls; a bank rising from
     * it faces back into it). Off-board edges drop to the same floor as the rendered cut. A slot is {@link #SLOT}
     * along the edge and as tall as the drop, a metre more each way;
     * a wall turning a corner from a deeper neighbour's drop may reach past it and stay direct. Slots are column-packed
     * in the hexes' build order from game data alone, so every detail of the chunk lays them out alike; those that do
     * not fit leave their walls direct. Slots start on, and stay apart by, a mip-2 texel of the
     * coarsest level walls are read at ({@link #ALIGN}), so no read reaches a neighbour's. A wall face takes the
     * slot of its hex's edge it faces most ({@link #place}).
     */
    static final class Charts {
        /** A slot's span along its edge, metres: the edge's 15 m and 2 m past each end. */
        private static final float SLOT = 19;
        /** A mip-2 texel of {@link #WALL_TOP}, metres. */
        private static final float ALIGN = CLOSE_PIXEL * (1 << (WALL_TOP + 2));

        /** A hex's edge (BoardGeometry.edgeDirection), the key of its slot. */
        private record Edge(Coords hex, int edge) { }

        /**
         * A slot: its corner in the region; its edge's middle and direction (counter-clockwise round the hex, so a wall
         * facing out of the hex keeps its winding in the chart); its base (z) and height (world units).
         */
        private record Slot(float x, float y, float midX, float midY, float alongX, float alongY, float base,
              float height) { }

        /** The edges' outward directions, edge k from corner k to corner k + 1 (BoardGeometry.corner). */
        private static final float[][] OUTWARD = new float[6][];

        static {
            for (int k = 0; k < 6; k++) {
                Vector3 a = BoardGeometry.modelCorner(k), b = BoardGeometry.modelCorner(k + 1);
                float x = b.x - a.x, y = b.y - a.y, length = (float) Math.hypot(x, y);
                OUTWARD[k] = new float[] { y / length, -x / length };
            }
        }

        private final Map<Edge, Slot> slots = new HashMap<>();
        // Each slot's edge, rectangle in the region, the box its faces stand in on the board, and that box's centre.
        private final List<Edge> edges = new ArrayList<>();
        private final List<BoundingBox> rectangles = new ArrayList<>(), boxes = new ArrayList<>();
        private final List<Vector3> centres = new ArrayList<>();
        // The slots holding a face: only their pages are needed.
        private final Set<Edge> used = new HashSet<>();
        // The chart triangles each slot holds so far: a face overlapping one there stays direct.
        private final Map<Slot, List<Placed>> placed = new HashMap<>();
        /** The slots' extent in the wall region (world units); invalid without any. */
        final BoundingBox bounds = new BoundingBox().inf();

        /** The charts of the chunk of {@code scene} whose first hex is (x0, y0). */
        Charts(BoardScene scene, int x0, int y0, float floor) {
            float metre = BoardRelief.metres(1), align = ALIGN * metre;
            int size = GpuTerrain.CHUNK_SIZE;
            float cellWidth = aligned(2 * size * .75f * BoardGeometry.width(), align);
            float cellHeight = aligned(2 * size * BoardGeometry.height(), align);
            // The board lies south of y = 0; the region starts two pages of WALL_TOP north of it, clear of the pages
            // (and their gutters) the board's northern tops reach at the levels walls are read at.
            float left = x0 / size * cellWidth, bottom = 2 * pageMetres(WALL_TOP) * metre + y0 / size * cellHeight;
            float column = aligned((SLOT + ALIGN) * metre, align), x = left, y = bottom;
            Vector3 a = new Vector3(), b = new Vector3();
            // The hexes in their build order (GpuTerrain.ChunkBuild.collectUntil).
            for (int hx = x0; hx < Math.min(scene.width(), x0 + size); hx++) {
                for (int hy = y0; hy < Math.min(scene.height(), y0 + size); hy++) {
                    BoardScene.Tile tile = scene.tile(hx, hy);
                    for (int edge = 0; edge < 6; edge++) {
                        var across = scene.neighbor(tile, BoardGeometry.edgeDirection(edge));
                        float low = across == null ? floor : BoardGeometry.groundZ(across);
                        if (low >= BoardGeometry.groundZ(tile)) {
                            continue;
                        }
                        float high = (across == null ? tile.groundLevel() : Math.max(tile.groundLevel(),
                              across.groundLevel())) * BoardGeometry.level();
                        float height = high - low + 2 * metre, footprint = aligned(height + align, align);
                        if (y + footprint > bottom + cellHeight) {
                            x += column;
                            y = bottom;
                        }
                        if (x + column > left + cellWidth || footprint > cellHeight) { continue; }
                        BoardGeometry.corner(a, tile.coords(), 0, edge);
                        BoardGeometry.corner(b, tile.coords(), 0, edge + 1);
                        float length = (float) Math.hypot(b.x - a.x, b.y - a.y);
                        edges.add(new Edge(tile.coords(), edge));
                        slots.put(edges.getLast(), new Slot(x, y, (a.x + b.x) / 2, (a.y + b.y) / 2,
                              (b.x - a.x) / length, (b.y - a.y) / length, low - metre, height));
                        rectangles.add(new BoundingBox(new Vector3(x, y, 0),
                              new Vector3(x + column, y + footprint, 0)));
                        bounds.ext(rectangles.getLast());
                        // Its faces stand anywhere in the hex that faces the edge, leaning out by up to their height.
                        Vector3 centre = BoardGeometry.center(tile.coords(), 0);
                        float reachX = BoardGeometry.width() / 2 + height, reachY = BoardGeometry.height() / 2 + height;
                        boxes.add(new BoundingBox(new Vector3(centre.x - reachX, centre.y - reachY, low - metre),
                              new Vector3(centre.x + reachX, centre.y + reachY, low - metre + height)));
                        centres.add(boxes.getLast().getCenter(new Vector3()));
                        y += footprint;
                    }
                }
            }
        }

        private static float aligned(float value, float align) { return (float) Math.ceil(value / align) * align; }

        /**
         * Adds the rectangles in the region of the slots holding faces whose walls {@code frustum} meets, with their
         * centres.
         */
        void seen(Frustum frustum, List<BoundingBox> into, List<Vector3> at) {
            for (int i = 0; i < boxes.size(); i++) {
                if (used.contains(edges.get(i)) && frustum.boundsInFrustum(boxes.get(i))) {
                    into.add(rectangles.get(i));
                    at.add(centres.get(i));
                }
            }
        }

        /** Whether two chunks' charts lie alike: a hex's built walls keep their place in either. */
        boolean sameLayout(Charts other, Coords hex) {
            if (other == null) { return false; }
            for (int edge = 0; edge < 6; edge++) {
                Edge key = new Edge(hex, edge);
                if (!java.util.Objects.equals(slots.get(key), other.slots.get(key))) { return false; }
            }
            return true;
        }

        /** The hex edge a triangle's outward normal faces most: the same for admission and chart placement. */
        private static int facing(Vector3 a, Vector3 b, Vector3 c) {
            float nx = (b.y - a.y) * (c.z - a.z) - (b.z - a.z) * (c.y - a.y);
            float ny = (b.z - a.z) * (c.x - a.x) - (b.x - a.x) * (c.z - a.z);
            int edge = 0;
            for (int k = 1; k < 6; k++) {
                if (nx * OUTWARD[k][0] + ny * OUTWARD[k][1] > nx * OUTWARD[edge][0] + ny * OUTWARD[edge][1]) {
                    edge = k;
                }
            }
            return edge;
        }

        /**
         * A wall triangle's place in its chart, its corners' region positions (x, y each; world units), or null: it
         * draws directly. Its slot is its hex's edge it faces most; there a corner's position is its place along the
         * edge (from the slot's start) and its height above the slot's base. A triangle reaching out of its slot,
         * folding back, or overlapping one the slot holds by more than a touch leaves the slot as it was.
         */
        float[] place(Coords hex, Vector3 a, Vector3 b, Vector3 c) {
            Edge key = new Edge(hex, facing(a, b, c));
            Slot slot = slots.get(key);
            if (slot == null) { return null; }
            float width = SLOT * BoardRelief.metres(1);
            Vector3[] chart = new Vector3[3];
            Vector3[] corners = { a, b, c };
            for (int i = 0; i < 3; i++) {
                Vector3 p = corners[i];
                float u = (p.x - slot.midX()) * slot.alongX() + (p.y - slot.midY()) * slot.alongY() + width / 2;
                float v = p.z - slot.base();
                if (u < 0 || u > width || v < 0 || v > slot.height()) { return null; }
                chart[i] = new Vector3(u, v, 0);
            }
            if ((chart[1].x - chart[0].x) * (chart[2].y - chart[0].y)
                  - (chart[1].y - chart[0].y) * (chart[2].x - chart[0].x) <= 0) { return null; }
            List<Placed> held = placed.computeIfAbsent(slot, ignored -> new ArrayList<>());
            // A slot holds many of its wall's triangles; each new one is tested against all of them.
            float touch = BoardRelief.metres(TOUCH);
            Placed placing = Placed.of(chart);
            for (Placed other : held) {
                // Apart in plan, two charts with area are apart along an edge of one of them too.
                if (apart(placing.bounds(), other.bounds())) { continue; }
                if (overlap(chart, placing.axes(), other.chart(), other.axes(), touch)) { return null; }
            }
            held.add(placing);
            used.add(key);
            return new float[] { slot.x() + chart[0].x, slot.y() + chart[0].y, slot.x() + chart[1].x,
                  slot.y() + chart[1].y, slot.x() + chart[2].x, slot.y() + chart[2].y };
        }

        /** A held chart with its separating axes (#axes) and XY bounds (#bounds), worked out once for later tests. */
        private record Placed(Vector3[] chart, float[] axes, float[] bounds) {
            static Placed of(Vector3[] t) {
                return new Placed(t, GpuMaterialCache.axes(t), GpuMaterialCache.bounds(t));
            }
        }

        /** {@code reused}: hexes whose meshes come from {@code source}'s build (sameLayout), slots and all. */
        void keep(Charts source, Set<Coords> reused) {
            if (source == null) { return; }
            for (Edge edge : source.used) {
                if (reused.contains(edge.hex())) { used.add(edge); }
            }
        }

        /** The chunk is built: the placed faces are no longer needed. */
        void built() { placed.clear(); }
    }

    /** A top or wall as this frame draws it in {@code chunk}: its cached twin once all its pages are readable. */
    Material material(int chunk, Material top) {
        boolean wall = isWall(top);
        if (!active || !wall && !isTop(top) || !(wall ? cachedWalls : cachedChunks).contains(chunk)) { return top; }
        return twins.computeIfAbsent(top, GpuMaterialCache::cachedTwin);
    }

    /** What {@link #material} answers by in {@code chunk} this frame: 1 where its tops draw cached, 2 its walls. */
    int cached(int chunk) {
        return !active ? 0 : (cachedChunks.contains(chunk) ? 1 : 0) | (cachedWalls.contains(chunk) ? 2 : 0);
    }

    /** A top as its fill draws it: the generic program's, whatever family program the top draws with directly. */
    Material fillMaterial(Material top) {
        return generics.computeIfAbsent(top, material -> {
            Material generic = new Material(material);
            generic.remove(GpuFamilyPrograms.Constants.TYPE);
            return generic;
        });
    }

    /** A top's twin for the cached-lit program of its generic variant; a warm-up sample's, behind the loading stage. */
    static Material cachedTwin(Material top) {
        Material twin = new Material(top);
        twin.remove(GpuFamilyPrograms.Constants.TYPE);
        twin.id = top.id + CACHED;
        return twin;
    }

    /** Forgets the copies of replaced chunks' materials. */
    void retireTwins() {
        twins.clear();
        generics.clear();
    }

    // ---- Storage and invalidation ----

    /**
     * A build installed the board, now spanning {@code bounds} (world units, {@code worldMetre} a metre): after an
     * edit, the pages any level holds of {@code changed} (world units) rebuild, serving their old content meanwhile,
     * and the generation its new tops are installed at is returned (#detailChanged); after a load ({@code changed} null)
     * every page is lost.
     */
    int rebuilt(BoundingBox bounds, BoundingBox changed, float worldMetre) {
        board.set(bounds);
        metre = worldMetre;
        still = false;
        if (changed == null) {
            pages.invalidateAll();
            copied.clear();
            stamps.clear();
            return generation;
        }
        return detailChanged(changed);
    }

    /**
     * A chunk whose tops follow its detail changed detail over {@code changed} (world units): its pages rebuild, serving
     * their old content meanwhile where it still fits (#chunk). The generation its new tops are installed at.
     */
    int detailChanged(BoundingBox changed) {
        invalidate(changed);
        return ++generation;
    }

    /** The pages any level holds of {@code changed} (world units) rebuild, serving their old content meanwhile. */
    void invalidate(BoundingBox changed) {
        if (!changed.isValid()) { return; }
        for (int at = 0; at <= TOP_LEVEL; at++) {
            // A page reaches its gutter beyond its interior, and its sharpening one texel more.
            float size = pageMetres(at) * metre, reach = (GUTTER + 1) * (1 << at) * CLOSE_PIXEL * metre;
            pages.invalidate(at, (int) Math.floor((changed.min.x - reach) / size),
                  (int) Math.floor((changed.min.y - reach) / size), (int) Math.floor((changed.max.x + reach) / size),
                  (int) Math.floor((changed.max.y + reach) / size));
        }
    }

    /**
     * Storage for the scene's pixels ({@link #capacity}) once the board has loaded ({@link #rebuilt}), its charted
     * walls' ({@code haveWalls}) too; none without cache tops or without a usable program. The first view's pages then
     * build behind the loading stage ({@link #prewarm}).
     */
    void allocate(boolean haveTops, boolean haveWalls) {
        this.haveTops = haveTops;
        hasWalls = haveWalls;
        prewarmed = true;
        prewarmStarted = 0;
        resized = settled = 0;
        demand = retainedCapacity = 0;
        framePixels = 0;
        if (ENABLED && haveTops && usable && tileFramebuffer == 0) { createTile(); }
        if (!ENABLED || !enabled || !haveTops || !usable) {
            pages.allocate(0);
            return;
        }
        pages.allocate(0);
        limit = -1;
        reallocate(capacity());
        prewarmed = false;
    }

    /** Growth copies the old layers; only a shrink or a new board discards their contents. */
    private void reallocate(int capacity) {
        if (pages.allocated() && capacity > pages.capacity()) {
            try {
                pages.grow(capacity);
            } catch (RuntimeException failure) {
                // Growth (the prewarm, a larger render size) is optional: its failed replacement leaves the
                // readable arrays intact, kept until the next load rather than retried every frame.
                limit = retainedCapacity = pages.capacity();
                capacityReason = limitReason = "Existing allocation after failed growth";
                LOGGER.warn("Ground material cache growth to {} pages failed; retaining {} pages", capacity,
                      pages.capacity(), failure);
                return;
            }
        } else {
            pages.allocate(capacity);
            copied.clear();
        }
        retainedCapacity = capacity;
        poolPixels = framePixels;
        LOGGER.info("Ground material cache: {} pages, {} MiB, {}", capacity,
              capacity * pages.pageBytes() >> 20, capacityReason);
    }

    /**
     * The pages the scene's pixels need ({@link #TEXELS_PER_PIXEL}) and their walls' ({@link #WALL_PAGES}), at most as
     * many as the board holds at the finest level and as the memory allows ({@link #memory}), and no more than an
     * array's layers.
     */
    private int capacity() {
        if (arrayLimit == 0) {
            IntBuffer values = BufferUtils.newIntBuffer(16);
            Gdx.gl.glGetIntegerv(GL30.GL_MAX_ARRAY_TEXTURE_LAYERS, values);
            arrayLimit = values.get(0);
        }
        if (limit < 0) { readLimit(); }
        long pixels = (long) (Gdx.graphics.getBackBufferWidth() * BoardCamera.renderScale)
              * (long) (Gdx.graphics.getBackBufferHeight() * BoardCamera.renderScale);
        if (pixels != framePixels) { demand = retainedCapacity = 0; framePixels = pixels; }
        int share = hasWalls ? 1 + WALL_PAGES : 1;
        // The pool: the scene size's tops, twice with walls (a close view's walls ask as many again), or the
        // starting view's demand plus a quarter for prefetch and eight rebuild slots where that is larger (the
        // prewarm). It does not grow in play (begin).
        long estimate = (long) Math.ceil(pixels * TEXELS_PER_PIXEL * (hasWalls ? 2 : 1)
              / Math.pow(PAGE_TEXELS - 2 * GUTTER, 2));
        long wanted = demand > 0 ? Math.max(Math.max(retainedCapacity, estimate), demand + (demand + 3L) / 4 + SPARES)
              : estimate;
        float page = pageMetres(0) * metre;
        long across = (long) Math.ceil(board.getWidth() / page) + 3, down = (long) Math.ceil(board.getHeight() / page) + 3;
        long boardLimit = across * down * share;
        capacityReason = limit <= Math.min(wanted, boardLimit) ? limitReason
              : boardLimit <= wanted ? "Board extent" : demand > 0 ? "Observed view demand" : "Render size estimate";
        return (int) Math.max(1, Math.min(Math.min(wanted, boardLimit), limit));
    }

    private void readLimit() {
        memoryBudget = budgets.get();
        long bytes = Math.max(0, memoryBudget.bytes());
        long memoryPages = bytes / pages.pageBytes();
        limit = Math.min(memoryPages, arrayLimit);
        limitReason = arrayLimit < memoryPages ? "GPU texture-array limit"
              : memoryBudget.source() + " (" + (bytes >> 20) + " MiB)";
    }

    /**
     * The page memory, read when storage is allocated, after the board's own textures, models and units: {@link #CAP_MIB}
     * when set, else half of what the driver reports free (NVX_gpu_memory_info's current available memory, or
     * ATI_meminfo's free texture pool), so units and effects loaded later, other programs and, on a GPU sharing system
     * memory, the system keep the rest; else {@link #DEFAULT_CAP_MIB}.
     */
    private static Budget memory() {
        if (CAP_MIB != null) { return new Budget(CAP_MIB << 20, "Configured budget"); }
        IntBuffer kib = BufferUtils.newIntBuffer(16);
        if (Gdx.graphics.supportsExtension("GL_NVX_gpu_memory_info")) {
            long[] values = new long[3];
            int[] queries = { 0x9047, 0x9048, 0x9049 }; // dedicated, total available, current available (KiB)
            for (int i = 0; i < 3; i++) {
                kib.clear();
                Gdx.gl.glGetIntegerv(queries[i], kib);
                values[i] = kib.get(0) * 1024L;
            }
            LOGGER.info("Ground material cache memory (NVX): dedicated {} MiB, total {} MiB, available {} MiB",
                  values[0] >> 20, values[1] >> 20, values[2] >> 20);
            return new Budget(values[2] / 2, "Driver memory budget");
        }
        if (Gdx.graphics.supportsExtension("GL_ATI_meminfo")) {
            Gdx.gl.glGetIntegerv(0x87FC, kib); // TEXTURE_FREE_MEMORY_ATI: free, largest block, aux free, aux largest
            LOGGER.info("Ground material cache memory (ATI): free {} MiB, largest {} MiB, auxiliary free {} MiB",
                  kib.get(0) >> 10, kib.get(1) >> 10, kib.get(2) >> 10);
            return new Budget(kib.get(0) * 1024L / 2, "Driver memory budget");
        }
        LOGGER.info("Ground material cache memory: not reported, {} MiB", DEFAULT_CAP_MIB);
        return new Budget(DEFAULT_CAP_MIB << 20, "Default budget");
    }

    /** A page's interior at pyramid level {@code level}, in metres. */
    private static float pageMetres(int level) { return (PAGE_TEXELS - 2 * GUTTER) * CLOSE_PIXEL * (1 << level); }

    /** Every page is lost: a setting that changes the canonical material, or a fill program's creation. */
    void invalidateAll() {
        pages.invalidateAll();
        copied.clear();
    }

    /** Whether the cache has storage (diagnostics and tests). */
    boolean allocated() { return pages.allocated(); }

    /**
     * The panel's switch: off, tops and walls draw directly and the pages are freed; on again, the pages are
     * allocated from the estimate and fill over the next frames, as after a load, with no loading stage.
     */
    void setEnabled(boolean value) {
        boolean next = ENABLED && value;
        if (next == enabled) { return; }
        enabled = next;
        if (!next) {
            pages.allocate(0);
            copied.clear();
        } else if (haveTops && usable) {
            allocate(true, hasWalls);
            prewarmed = true;
        }
    }

    /** The loading stage's close-up probe: no page fills while it draws (it would evict the view's), none is freed. */
    void pause(boolean value) { paused = value; }

    void setDebug(boolean value) { debug = value; }

    Status status() {
        // A still frame reuses its plan without calling need(): retain that plan's diagnostic counts too.
        var counts = pages.allocated() && filling && last != null && pages.changes() == lastChanges
              ? last.pages() : pages.status();
        String state;
        if (TerrainField.ON) { state = "Not used - the terrain field draws the ground directly"; }
        else if (!ENABLED || !SPLIT) { state = "Disabled at startup"; }
        else if (!enabled) { state = "Disabled - direct rendering"; }
        else if (!usable) { state = "Unavailable - GPU requirements"; }
        else if (!pages.allocated()) { state = "Not allocated"; }
        else if (!filling) { state = "Inactive - waiting for sculpted terrain / shaders"; }
        else if (!active) { state = "Inactive - current view draws directly"; }
        else if (counts.current() < counts.needed()) {
            state = !prewarmed ? "Warming up" : counts.neededStale() > 0 ? "Rebuilding stale pages" : "Building";
        } else if (!built && counts.prefetchPending() > 0) { state = "Prefetching"; }
        else { state = exact ? "Ready" : "Ready - partial coverage"; }
        return new Status(state, active && enabled && usable && pages.allocated(),
              pages.allocatedBytes() + buildBytes(), pages.pageBytes(), counts,
              level, under + walled, admitted, wallsOutside,
              visible.size(), cachedChunks.size, walls.size(), cachedWalls.size,
              pages.allocated() ? capacityReason : "Not allocated");
    }

    /** Nominal storage of the fill's textures and renderbuffers, including their mips and multisample targets. */
    private long buildBytes() {
        long bytes = 0;
        for (int tile : tiles) {
            if (tile == 0) { continue; }
            for (int mip = 0; mip < TILE_LEVELS; mip++) { bytes += (long) (TILE >> mip) * (TILE >> mip) * 4; }
        }
        if (tileDepth != 0) { bytes += (long) TILE * TILE * 2; }
        for (int target : coarseTargets) { if (target != 0) { bytes += (long) TILE * TILE * 4 * 4; } }
        if (coarseDepth != 0) { bytes += (long) TILE * TILE * 2 * 4; }
        return bytes;
    }

    /** Whether this frame drew every cache-eligible visible top and wall at the level its pixels need (tests). */
    boolean complete() {
        return active && exact && !visible.isEmpty()
              && cachedChunks.size == visible.size() && cachedWalls.size == walls.size();
    }

    /** Whether the first view's bounded cache head start is finished. */
    boolean prewarmed() { return prewarmed; }

    /** The frame's levels, its pages and those the storage holds, the build so far (diagnostics). */
    String report() {
        return String.format(Locale.ROOT, "materialCache active=%b level=%d exact=%b capacity=%d (%d MiB) "
                    + "under=%d admitted=%d shown=%d cached=%s wallPages=%d wallsOutside=%d wallsShown=%d "
                    + "wallsCached=%s fills=%d tiles=%d gpuEstimate=%.3fms endMs=%.2f endSteps=%d limit=%s",
              active, level, exact, pages.capacity(), pages.capacity() * pages.pageBytes() >> 20, under, admitted,
              visible.size(),
              cachedChunks, walled, wallsOutside, walls.size(), cachedWalls, pages.fills(), pages.steps(),
              pages.estimate(Math.clamp(level, 0, TOP_LEVEL)) / 1e6, endNanos / 1e6, endSteps, capacityReason);
    }

    // ---- The frame ----

    /**
     * Starts a view's frame: whether its camera (orthographic, medium or far zoom, at most {@link
     * GpuPageCache#MAX_ANISOTROPY} times longer pixels along the ground than across) can draw cached tops, and the
     * level its pixels need: one to two texels a pixel across, so a read's mip stays below 1. {@code eligible} carries
     * the view's own (its view camera, not Tactical View); {@code fill} whether pages can be built at all (sculpted
     * relief, every program of the lighting warmed). A scene size the storage
     * does not fit takes new storage once it held for {@link #SETTLE_FRAMES}; growth retains readable pages.
     */
    void begin(Camera camera, boolean fill, boolean eligible, Tops tops) {
        view = camera;
        this.tops = tops;
        filling = fill && enabled && !paused && usable;
        active = false;
        exact = false;
        under = admitted = walled = wallsOutside = 0;
        cachedChunks.clear();
        cachedWalls.clear();
        topBounds.clear();
        visible.clear();
        walls.clear();
        near.inf();
        pages.begin();
        if (!pages.allocated()) { return; }
        int capacity = capacity();
        if (capacity == pages.capacity()) {
            settled = 0;
        } else {
            settled = capacity == resized ? settled + 1 : 0;
            resized = capacity;
            // A pool fixed in play: sized by the starting view in the prewarm, behind the loading stage, at once; in
            // play again only for a new render size (it held 30 frames). A view asking for more pages than it holds
            // evicts the least recently needed and draws the rest direct; nothing grows (each growth copied every
            // layer and committed the larger arrays on the render thread: 18-71 ms frames).
            if (!prewarmed && demand > 0 || settled >= SETTLE_FRAMES && framePixels != poolPixels) {
                reallocate(capacity);
                settled = 0;
            }
        }
        if (!filling || !eligible || camera.projection.val[Matrix4.M33] == 0) { return; }
        float[] pixel = groundPixel(camera);
        if (pixel[0] < MIN_PIXEL_METRES || pixel[1] > pixel[0] * GpuPageCache.MAX_ANISOTROPY) { return; }
        level = Math.max(0, (int) Math.floor(Math.log(pixel[0] / CLOSE_PIXEL) / Math.log(2)));
        active = level <= TOP_LEVEL;
    }

    /**
     * The view's pixel on a level top, metres: its shorter and longer side; 0 for a view along the ground. One pixel
     * right moves its point along the camera's right; one pixel up moves the eye's ray along the screen's up, which
     * meets the level top that much further along the ground. Scene pixels, as the render resolution draws them.
     */
    private float[] groundPixel(Camera camera) {
        float scale = BoardCamera.scenePixelScale();
        float width = camera.viewportWidth * scale, height = camera.viewportHeight * scale;
        Vector3 direction = camera.direction;
        if (width <= 0 || height <= 0 || Math.abs(direction.z) < .05f) { return new float[] { 0, 0 }; }
        Vector3 right = new Vector3(direction).crs(camera.up).nor();
        Vector3 up = new Vector3(right).crs(direction).nor();
        float across = 2 / (Math.abs(camera.projection.val[Matrix4.M00]) * width) / metre;
        float upward = 2 / (Math.abs(camera.projection.val[Matrix4.M11]) * height) / metre
              * up.mulAdd(direction, -up.z / direction.z).len();
        return new float[] { Math.min(across, upward), Math.max(across, upward) };
    }

    /**
     * A chunk's cache tops ({@code bounds}, world units), its {@code id}, and whether it is in view. Tops
     * that follow its detail were installed at generation {@code since} (#detailChanged), else 0: a page built before
     * may lack their coverage, so they draw cached only from a page whose build began since.
     */
    void chunk(int id, BoundingBox bounds, boolean inView, int since) {
        if (!filling || !bounds.isValid()) { return; }
        topBounds.add(bounds);
        if (active && inView) { visible.add(new Chunk(id, List.of(bounds), null, since)); }
    }

    /**
     * A chunk's charted walls: its {@code id}, their charts, whether their bounds on the board are in
     * view, and their install (#chunk). Only the pages of the slots the view sees are needed; a view coarser than
     * {@link #WALL_TOP} draws the walls directly.
     */
    void walls(int id, Charts charts, boolean inView, int since) {
        if (!filling || !charts.bounds.isValid()) { return; }
        topBounds.add(charts.bounds);
        if (!active || level > WALL_TOP || !inView) { return; }
        Chunk chunk = new Chunk(id, new ArrayList<>(), new ArrayList<>(), since);
        charts.seen(view.frustum, chunk.bounds(), chunk.centres());
        if (!chunk.bounds().isEmpty()) { walls.add(chunk); }
    }

    /** {@link #end(long, long)} within a view frame's share of the fill. */
    void end() {
        long start = System.nanoTime(), steps = pages.steps();
        end(FILL_NANOS, FILL_CPU_NANOS);
        endNanos = System.nanoTime() - start;
        endSteps = pages.steps() - steps;
    }

    /**
     * {@link #plan}, or the last frame's result when nothing it works from changed: the same inputs, after a frame that
     * tried no build step, with pages that did not change since (a still view whose pages are built).
     */
    private boolean end(long budget, long cpuNanos) {
        if (!pages.allocated() || !filling) { return true; }
        inputs.clear();
        inputs.add(active ? level : -1, pages.capacity(), visible.size(), walls.size());
        add(inputs, view.combined.val);
        for (Chunk chunk : visible) { add(inputs, chunk); }
        for (Chunk chunk : walls) { add(inputs, chunk); }
        inputs.add(topBounds.size());
        for (BoundingBox bounds : topBounds) { add(inputs, bounds); }
        if (still && inputs.equals(lastInputs) && pages.changes() == lastChanges) {
            active = last.active();
            exact = last.exact();
            under = last.under();
            admitted = last.admitted();
            walled = last.walled();
            wallsOutside = last.wallsOutside();
            cachedChunks.addAll(last.cachedChunks());
            cachedWalls.addAll(last.cachedWalls());
            // Another terrain's cache (an editor preview) may have bound its own tables since.
            if (active) { pages.bindTable(0, BINDING); }
            if (!cachedWalls.isEmpty()) { pages.bindTable(WALL_TABLE, WALL_BINDING); }
            return true;
        }
        long changes = pages.changes();
        built = false;
        boolean done = plan(budget, cpuNanos);
        // The build's own result: a plan whose table does not fit returns done whatever is left to build.
        still = built && pages.changes() == changes;
        lastChanges = pages.changes();
        lastInputs.clear();
        lastInputs.addAll(inputs);
        last = new Result(active, exact, under, admitted, walled, wallsOutside, cachedChunks.toArray(),
              cachedWalls.toArray(), pages.status());
        return done;
    }

    private static void add(IntArray into, Chunk chunk) {
        into.add(chunk.id(), chunk.since(), chunk.bounds().size(), chunk.centres() == null ? -1 : chunk.centres().size());
        for (BoundingBox bounds : chunk.bounds()) { add(into, bounds); }
        if (chunk.centres() != null) {
            for (Vector3 centre : chunk.centres()) { add(into, centre.x, centre.y, centre.z); }
        }
    }

    private static void add(IntArray into, BoundingBox bounds) {
        add(into, bounds.min.x, bounds.min.y, bounds.min.z, bounds.max.x, bounds.max.y, bounds.max.z);
    }

    /** Floats by their exact bits. */
    private static void add(IntArray into, float... values) {
        for (float value : values) { into.add(Float.floatToRawIntBits(value)); }
    }

    /**
     * Builds what this frame reads within {@code budget} nanoseconds of GPU time and {@code cpuNanos} of CPU time and
     * publishes it: complete visible chunks at the level the view needs, retaining resident ones then preferring
     * nearby ones; a ring of prefetched pages around them, and their parents one level up wherever those copy
     * from their children, ready for a zoom out. True once nothing is left to build.
     */
    private boolean plan(long budget, long cpuNanos) {
        if (FILL_AT_ONCE) { budget = cpuNanos = AT_ONCE_NANOS; }
        long deadline = System.nanoTime() + cpuNanos;
        Set<Long> wanted = active ? under(level) : new HashSet<>();
        under = wanted.size();
        if (wanted.isEmpty()) {
            active = false;
            return build(budget, deadline);
        }
        int[] table = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (long page : wanted) { extend(table, unpackX(page), unpackY(page)); }
        if ((long) (table[2] - table[0] + 1) * (table[3] - table[1] + 1) > GpuPageCache.TABLE_ENTRIES) {
            active = false;
            return built = true; // No draw can address this window: do not build pages it cannot use.
        }
        // The view's centre on the ground, roughly: the camera's position along its direction to the board's floor.
        Vector3 focus = new Vector3(view.position);
        if (view.direction.z != 0) { focus.mulAdd(view.direction, (board.min.z - view.position.z) / view.direction.z); }
        float size = pageMetres(level) * metre;
        // The walls' pages, each as near as its nearest seen slot on the board.
        Map<Long, Float> wallPages = wallPages(level, focus);
        walled = wallPages.size();
        List<Long> wallOrder = new ArrayList<>(wallPages.keySet());
        wallOrder.sort((a, b) -> Float.compare(wallPages.get(a), wallPages.get(b)));
        // Wall charts can span more entries than the table holds. Never admit a region the shader cannot address.
        int[] wallTable = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (long page : wallOrder) {
            int[] grown = wallTable.clone();
            extend(grown, unpackX(page), unpackY(page));
            if ((long) (grown[2] - grown[0] + 1) * (grown[3] - grown[1] + 1) > GpuPageCache.TABLE_ENTRIES) {
                wallsOutside++;
            } else {
                wallTable = grown;
            }
        }
        demand = Math.max(demand, under + walled - wallsOutside);
        Set<Long> held = admit(focus, wallTable);
        admitted = held.size();
        int[] window = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (long page : held) {
            pages.need(level, unpackX(page), unpackY(page), true);
            if (wanted.contains(page)) { extend(window, unpackX(page), unpackY(page)); }
        }
        boolean haveTops = window[0] <= window[2];
        if (haveTops) { nearTops(window, level, 3); }
        // Their parents over the view and a page around it, one step each (coarse, or copied from built children),
        // ready for a zoom out, before the ring's tiles.
        if (haveTops && level < TOP_LEVEL) {
            for (int x = Math.floorDiv(window[0] - 1, 2); x <= Math.floorDiv(window[2] + 1, 2); x++) {
                for (int y = Math.floorDiv(window[1] - 1, 2); y <= Math.floorDiv(window[3] + 1, 2); y++) {
                    // Built ones stay needed, so other prefetches never take their layers back and forth.
                    if (pages.layer(level + 1, x, y) >= 0
                          || (level + 1 >= COARSE ? !empty(level + 1, x, y) : copiable(level + 1, x, y))) {
                        pages.need(level + 1, x, y, false);
                    }
                }
            }
        }
        // The ring: the pages around them that hold tops, built once the view's are, where layers are left.
        for (long page : held) {
            if (!wanted.contains(page)) { continue; }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    int x = unpackX(page) + dx, y = unpackY(page) + dy;
                    if (wanted.contains(pack(x, y)) || !touches(x * size, y * size, (x + 1) * size, (y + 1) * size)) {
                        continue;
                    }
                    pages.need(level, x, y, false);
                }
            }
        }
        // A stale page the frame reads under tops installed since its build serves them nothing (#chunk): it builds
        // first.
        Map<Long, Integer> since = since(level);
        for (var page : since.entrySet()) {
            int x = unpackX(page.getKey()), y = unpackY(page.getKey());
            if (stamps.getOrDefault(new PageKey(level, x, y), 0) < page.getValue()) { pages.urgent(level, x, y); }
        }
        boolean done = build(budget, deadline);
        if (copied.size() > 2 * pages.capacity()) { copied.removeIf(page -> pages.layer(page.at(), page.x(), page.y()) < 0); }
        if (stamps.size() > 2 * pages.capacity()) {
            stamps.keySet().removeIf(page -> pages.layer(page.at(), page.x(), page.y()) < 0);
        }
        // The table over the view's level; its addressable window was checked before admitting or filling pages.
        float metres = pageMetres(level);
        // Under tops that follow their chunk's detail, a page serves only if its build began since they were installed
        // (#chunk).
        GpuPageCache.Serves serves = (x, y) -> stamps.getOrDefault(new PageKey(level, x, y), 0)
              >= since.getOrDefault(pack(x, y), 0);
        if (!pages.upload(0, level, table[0], table[1], table[2] - table[0] + 1, table[3] - table[1] + 1,
              table[0] * metres, table[1] * metres, metres, serves)) {
            active = false;
            return true;
        }
        pages.bindTable(0, BINDING);
        // A chunk draws cached once every page under its visible tops is built and serves, else directly; the
        // frame is exact once each is current too.
        exact = true;
        Set<Integer> direct = new HashSet<>();
        Set<Long> chunkPages = new HashSet<>();
        for (Chunk chunk : visible) {
            chunkPages.clear();
            under(chunk, level, chunkPages);
            for (long page : chunkPages) {
                int x = unpackX(page), y = unpackY(page);
                int entry = pages.entry(level, x, y, serves);
                if (entry < 0) { direct.add(chunk.id()); }
                exact &= entry >= 0 && pages.current(level, x, y);
            }
        }
        for (Chunk chunk : visible) {
            if (!direct.contains(chunk.id())) { cachedChunks.add(chunk.id()); }
        }
        // The walls' table, over the same level up to WALL_TOP: a chunk draws its walls cached once every page
        // under their charts is built and serves. Its window takes the nearest pages first, as many as the table spans
        // (a wide view at a fine level, in wallOrder); walls past it draw directly.
        if (walls.isEmpty() || wallPages.isEmpty() || !pages.upload(WALL_TABLE, level, wallTable[0], wallTable[1],
              wallTable[2] - wallTable[0] + 1, wallTable[3] - wallTable[1] + 1, wallTable[0] * metres,
              wallTable[1] * metres, metres, serves)) { return done; }
        pages.bindTable(WALL_TABLE, WALL_BINDING);
        direct.clear();
        for (Chunk chunk : walls) {
            chunkPages.clear();
            under(chunk, level, chunkPages);
            for (long page : chunkPages) {
                int x = unpackX(page), y = unpackY(page), entry = pages.entry(level, x, y, serves);
                boolean inside = x >= wallTable[0] && x <= wallTable[2] && y >= wallTable[1] && y <= wallTable[3];
                if (!inside || entry < 0) { direct.add(chunk.id()); }
                exact &= inside && entry >= 0 && pages.current(level, x, y);
            }
        }
        for (Chunk chunk : walls) {
            if (!direct.contains(chunk.id())) { cachedWalls.add(chunk.id()); }
        }
        return done;
    }

    /**
     * Spend slots on complete draw regions, counting shared pages only once. Already readable regions retain
     * priority while visible, avoiding rebuilds as the camera moves slightly. Tops and walls compete together.
     */
    private Set<Long> admit(Vector3 focus, int[] wallTable) {
        List<Region> regions = new ArrayList<>();
        for (List<Chunk> chunks : List.of(visible, walls)) {
            for (Chunk chunk : chunks) {
                Set<Long> below = new HashSet<>();
                under(chunk, level, below);
                if (below.isEmpty()) { continue; }
                boolean resident = true;
                boolean addressable = true;
                for (long page : below) {
                    int x = unpackX(page), y = unpackY(page);
                    if (chunk.centres() != null) {
                        addressable &= x >= wallTable[0] && x <= wallTable[2] && y >= wallTable[1] && y <= wallTable[3];
                    }
                    resident &= pages.layer(level, x, y) >= 0
                          && stamps.getOrDefault(new PageKey(level, x, y), 0) >= chunk.since();
                }
                if (!addressable) { continue; }
                float distance = Float.MAX_VALUE;
                for (int i = 0; i < chunk.bounds().size(); i++) {
                    Vector3 centre = chunk.centres() == null ? chunk.bounds().get(i).getCenter(new Vector3())
                          : chunk.centres().get(i);
                    distance = Math.min(distance, Vector3.dst2(centre.x, centre.y, 0, focus.x, focus.y, 0));
                }
                regions.add(new Region(below, distance, resident));
            }
        }
        regions.sort(Comparator.comparing(Region::resident).reversed().thenComparingDouble(Region::distance));
        Set<Long> held = new LinkedHashSet<>();
        int available = Math.max(0, pages.capacity() - SPARES);
        for (Region region : regions) {
            int extra = 0;
            for (long page : region.pages()) { if (!held.contains(page)) { extra++; } }
            if (extra <= available - held.size()) { held.addAll(region.pages()); }
        }
        return held;
    }

    /**
     * The pages of {@code at} under the seen wall slots, each with the squared distance of its nearest slot on the
     * board to {@code focus}: what orders them.
     */
    private Map<Long, Float> wallPages(int at, Vector3 focus) {
        Map<Long, Float> nearness = new HashMap<>();
        Set<Long> below = new HashSet<>();
        for (Chunk chunk : walls) {
            for (int i = 0; i < chunk.bounds().size(); i++) {
                Vector3 centre = chunk.centres().get(i);
                float distance = Vector3.dst2(centre.x, centre.y, 0, focus.x, focus.y, 0);
                below.clear();
                under(chunk.bounds().get(i), at, below, false);
                for (long page : below) { nearness.merge(page, distance, Math::min); }
            }
        }
        return nearness;
    }

    /**
     * The pages of {@code at} under visible tops and walls that follow their detail, each with the latest install among
     * them.
     */
    private Map<Long, Integer> since(int at) {
        Map<Long, Integer> since = new HashMap<>();
        Set<Long> below = new HashSet<>();
        for (List<Chunk> chunks : List.of(visible, walls)) {
            for (Chunk chunk : chunks) {
                if (chunk.since() == 0) { continue; }
                below.clear();
                under(chunk, at, below);
                for (long page : below) { since.merge(page, chunk.since(), Math::max); }
            }
        }
        return since;
    }

    /** The pages of {@code at} under the visible tops that the view's frustum meets. */
    private Set<Long> under(int at) {
        Set<Long> pagesUnder = new HashSet<>();
        for (Chunk chunk : visible) { under(chunk, at, pagesUnder); }
        return pagesUnder;
    }

    /** Adds the pages of {@code at} under a chunk's tops that the view's frustum meets, or under its seen slots. */
    private void under(Chunk chunk, int at, Set<Long> into) {
        for (BoundingBox bounds : chunk.bounds()) { under(bounds, at, into, chunk.centres() == null); }
    }

    /**
     * Adds the pages of {@code at} under {@code bounds} (world units): with {@code frustum}, only those the view's
     * frustum meets (tops; walls' charts lie in the wall region, where their slots were seen).
     */
    private void under(BoundingBox bounds, int at, Set<Long> into, boolean frustum) {
        float size = pageMetres(at) * metre;
        int x0 = (int) Math.floor(bounds.min.x / size), x1 = (int) Math.floor(bounds.max.x / size);
        int y0 = (int) Math.floor(bounds.min.y / size), y1 = (int) Math.floor(bounds.max.y / size);
        BoundingBox box = new BoundingBox();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                box.min.set(x * size, y * size, bounds.min.z);
                box.max.set((x + 1) * size, (y + 1) * size, bounds.max.z);
                box.update();
                if (!frustum || view.frustum.boundsInFrustum(box)) { into.add(pack(x, y)); }
            }
        }
    }

    private static void extend(int[] window, int x, int y) {
        window[0] = Math.min(window[0], x);
        window[1] = Math.min(window[1], y);
        window[2] = Math.max(window[2], x);
        window[3] = Math.max(window[3], y);
    }

    /**
     * The chunks whose tops reach the pages of {@code at} in {@code window}, grown by {@code margin} pages: the only
     * ones this frame's fills and ring need, on a board of any length.
     */
    private void nearTops(int[] window, int at, int margin) {
        float size = pageMetres(at) * metre;
        float minX = (window[0] - margin) * size, minY = (window[1] - margin) * size;
        float maxX = (window[2] + margin + 1) * size, maxY = (window[3] + margin + 1) * size;
        near.set(new Vector3(minX, minY, -Float.MAX_VALUE), new Vector3(maxX, maxY, Float.MAX_VALUE));
        nearBounds.clear();
        for (BoundingBox bounds : topBounds) {
            if (bounds.max.x >= minX && bounds.min.x <= maxX && bounds.max.y >= minY && bounds.min.y <= maxY) {
                nearBounds.add(bounds);
            }
        }
    }

    /**
     * Give the first view a bounded head start, then let interactive frames finish its pages through {@link #end}.
     * Direct terrain draws wherever pages are unfinished; cache baking never keeps a complete map behind loading
     * for more than {@link #PREWARM_LIMIT_NANOS}, plus the current fill step. Offline fixtures need no head start.
     */
    void prewarm(Camera camera, boolean fill, Tops tops, Runnable chunks) {
        if (prewarmed) { return; }
        long now = System.nanoTime();
        if (prewarmStarted == 0) { prewarmStarted = now; }
        if (camera == null || now - prewarmStarted >= PREWARM_LIMIT_NANOS) {
            prewarmed = true;
            return;
        }
        begin(camera, fill, true, tops);
        chunks.run();
        prewarmed = end(PREWARM_NANOS, PREWARM_NANOS);
    }

    /** Builds the pages needed so far, with the fill's state set up and restored around it. */
    private boolean build(long budget, long deadline) {
        boolean srgb = Gdx.gl.glIsEnabled(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        int vertexArray = GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_VERTEX_ARRAY_BINDING);
        int framebuffer = GL11.glGetInteger(GL20.GL_FRAMEBUFFER_BINDING);
        IntBuffer viewport = BufferUtils.newIntBuffer(16);
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
        try {
            return built = pages.fill(budget, deadline, this::fill);
        } finally {
            if (srgb) { Gdx.gl.glEnable(GpuLinearOverlay.FRAMEBUFFER_SRGB); }
            else { Gdx.gl.glDisable(GpuLinearOverlay.FRAMEBUFFER_SRGB); }
            if (scissor) { Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST); } else { Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST); }
            org.lwjgl.opengl.GL30.glBindVertexArray(vertexArray);
            Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
            Gdx.gl.glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        }
    }

    /**
     * Whether any chunk's tops reach the world rectangle (world units): those near this frame's pages when it lies
     * among them, else every chunk's (a parent prefetched for a zoom out, say).
     */
    private boolean touches(float minX, float minY, float maxX, float maxY) {
        boolean inside = minX >= near.min.x && maxX <= near.max.x && minY >= near.min.y && maxY <= near.max.y;
        for (BoundingBox bounds : inside ? nearBounds : topBounds) {
            if (bounds.max.x >= minX && bounds.min.x <= maxX && bounds.max.y >= minY && bounds.min.y <= maxY) {
                return true;
            }
        }
        return false;
    }

    // ---- Building a page ----

    /**
     * Step {@code step} of page (x, y) of {@code at}, into {@code layer}: the whole page copied from its sixteen
     * children when they are built, else one of its tiles rendered, reduced and copied into the page's three levels,
     * then sharpened after the last (GpuPageCache.Filler). A tile whose tops drew a program that still links leaves
     * the page to start over.
     */
    private int fill(int at, int x, int y, int layer, int step) {
        if (step == 0 && copiable(at, x, y)) {
            copyChildren(at, x, y, layer);
            // Its children are current: drawn from the geometry of now.
            stamps.put(new PageKey(at, x, y), generation);
            copied.add(new PageKey(at, x, y));
            return GpuPageCache.DONE;
        }
        // An exact level averages 2^at x 2^at base tiles at the close view's texel; a coarse one is one multisampled
        // render at its own. Every tile is world-aligned on the page's grid, gutters included.
        int sub = at < COARSE ? at : 0, side = 1 << sub, i = step % side, j = step / side;
        float texel = CLOSE_PIXEL * (1 << (at - sub)), tile = TILE * texel * metre;
        float minX = (x * pageMetres(at) - GUTTER * (1 << at) * CLOSE_PIXEL) * metre + i * tile;
        float minY = (y * pageMetres(at) - GUTTER * (1 << at) * CLOSE_PIXEL) * metre + j * tile;
        int last = sub + LEVELS - 1;
        // A page may lie beyond the view's (a prefetched parent): touches then tests every chunk's tops.
        if (touches(minX, minY, minX + tile, minY + tile)) {
            int unlinked = GpuShaderProvider.unlinkedDraws();
            fillTexel = texel;
            try {
                if (at >= COARSE) { renderCoarse(minX, minY, tile, last); } else { renderTile(minX, minY, tile, last); }
            } finally {
                fillTexel = CLOSE_PIXEL;
            }
            if (GpuShaderProvider.unlinkedDraws() != unlinked) { return GpuPageCache.AGAIN; }
        } else {
            clearTile(last);
        }
        copyTile(layer, sub, i, j);
        if (step < side * side - 1) { return GpuPageCache.MORE; }
        sharpen(layer);
        copied.remove(new PageKey(at, x, y));
        stamps.put(new PageKey(at, x, y), generation);
        return GpuPageCache.DONE;
    }

    /**
     * Whether page (x, y) of {@code at} can be copied from its sixteen children: each built, current and not a copy,
     * or reached by no top (empty, beyond a board's edge).
     */
    private boolean copiable(int at, int x, int y) {
        if (at == 0 || at >= COARSE) { return false; }
        for (int cx = 2 * x - 1; cx <= 2 * x + 2; cx++) {
            for (int cy = 2 * y - 1; cy <= 2 * y + 2; cy++) {
                boolean built = pages.current(at - 1, cx, cy) && !copied.contains(new PageKey(at - 1, cx, cy));
                if (!built && !empty(at - 1, cx, cy)) { return false; }
            }
        }
        return true;
    }

    /** Whether no top reaches page (x, y) of {@code at}, gutters included. */
    private boolean empty(int at, int x, int y) {
        float size = pageMetres(at) * metre, gutter = GUTTER * (1 << at) * CLOSE_PIXEL * metre;
        return !touches(x * size - gutter, y * size - gutter, (x + 1) * size + gutter, (y + 1) * size + gutter);
    }

    /**
     * A page from its children: its levels 0 and 1 are their levels 1 and 2, the interiors of the 4 x 4 children around
     * it (the outer ones' edges make its gutters), exactly; its level 2 their means. Through the base tile's levels.
     */
    private void copyChildren(int at, int x, int y, int layer) {
        Gdx.gl.glDisable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        Gdx.gl30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        // Empty children leave their part clear.
        clearTile(LEVELS - 2);
        Gdx.gl30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        Gdx.gl30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        for (int mip = 1; mip < LEVELS; mip++) {
            int gutter = GUTTER >> mip, interior = (PAGE_TEXELS - 2 * GUTTER) >> mip;
            int extent = PAGE_TEXELS >> (mip - 1), parentGutter = GUTTER >> (mip - 1);
            for (int i = 0; i < 4; i++) {
                int d0 = parentGutter + (i - 1) * interior, x0 = Math.max(d0, 0), x1 = Math.min(d0 + interior, extent);
                for (int j = 0; j < 4; j++) {
                    int e0 = parentGutter + (j - 1) * interior, y0 = Math.max(e0, 0), y1 = Math.min(e0 + interior, extent);
                    int child = pages.layer(at - 1, 2 * x - 1 + i, 2 * y - 1 + j);
                    if (child < 0) { continue; }
                    for (int target = 0; target < FORMATS.length; target++) {
                        Gdx.gl30.glFramebufferTextureLayer(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                              pages.array(target).getTextureObjectHandle(), mip, child);
                        Gdx.gl30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                              GL20.GL_TEXTURE_2D, tiles[target], mip - 1);
                        Gdx.gl30.glBlitFramebuffer(gutter + x0 - d0, gutter + y0 - e0, gutter + x1 - d0, gutter + y1 - e0,
                              x0, y0, x1, y1, GL20.GL_COLOR_BUFFER_BIT, GL20.GL_NEAREST);
                    }
                }
            }
        }
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, tileFramebuffer);
        Gdx.gl.glEnable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        reduce(LEVELS - 1, LEVELS - 1);
        copyTile(layer, 0, 0, 0);
    }

    /** The canonical material over a base tile, top-down, then its means up to level {@code last}. */
    private void renderTile(float minX, float minY, float size, int last) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, tileFramebuffer);
        attachTile(0);
        drawTops(minX, minY, size);
        reduce(1, last);
    }

    /**
     * A coarse page's whole extent rendered once, 4x multisampled, and resolved into the base tile's first level (the
     * colour in linear light), then its means up to level {@code last}.
     */
    private void renderCoarse(float minX, float minY, float size, int last) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, coarseFramebuffer);
        drawTops(minX, minY, size);
        // With FRAMEBUFFER_SRGB on, the resolve averages the colour in linear light; GL guarantees it from 4.4, and
        // the drivers here do it on 3.3 too (else the colour's coarse levels would read slightly dark at edges).
        Gdx.gl30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, coarseFramebuffer);
        Gdx.gl30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        for (int target = 0; target < FORMATS.length; target++) {
            Gdx.gl30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0 + target);
            Gdx.gl30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D,
                  tiles[target], 0);
            Gdx.gl30.glBlitFramebuffer(0, 0, TILE, TILE, 0, 0, TILE, TILE, GL20.GL_COLOR_BUFFER_BIT, GL20.GL_NEAREST);
        }
        Gdx.gl30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, tileFramebuffer);
        reduce(1, last);
    }

    /** The canonical material over a square of the board, top-down, into the bound framebuffer's TILE x TILE. */
    private void drawTops(float minX, float minY, float size) {
        Gdx.gl.glViewport(0, 0, TILE, TILE);
        Gdx.gl.glEnable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glDepthMask(true);
        Gdx.gl.glColorMask(true, true, true, true);
        Gdx.gl.glClearColor(0, 0, 0, 0);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT | GL20.GL_DEPTH_BUFFER_BIT);
        fillCamera.viewportWidth = fillCamera.viewportHeight = size;
        fillCamera.zoom = 1;
        fillCamera.direction.set(0, 0, -1);
        fillCamera.up.set(0, 1, 0);
        fillCamera.position.set(minX + size / 2, minY + size / 2, board.max.z + metre * 100);
        fillCamera.near = metre * 50;
        fillCamera.far = board.getDepth() + metre * 200;
        fillCamera.update();
        tops.draw(fillCamera, minX, minY, minX + size, minY + size);
    }

    /** An empty base tile: no coverage at any of its levels up to {@code last}. */
    private void clearTile(int last) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, tileFramebuffer);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glColorMask(true, true, true, true);
        Gdx.gl.glClearColor(0, 0, 0, 0);
        for (int mip = 0; mip <= last; mip++) {
            attachTile(mip);
            Gdx.gl.glViewport(0, 0, TILE >> mip, TILE >> mip);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        }
    }

    /**
     * The tile's levels {@code first} to {@code last}, each the exact mean of the level above. Every value is
     * premultiplied by the coverage and the normals and roughness are kept as sums (terrain-sculpt.frag,
     * cachedMaterial), so a plain mean is the coverage-weighted average; the colour in linear light, its target being
     * sRGB. The tile's framebuffer is bound.
     */
    private void reduce(int first, int last) {
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        means.bind();
        for (int i = 0; i < FORMATS.length; i++) { means.setUniformi("u_source" + i, i); }
        org.lwjgl.opengl.GL30.glBindVertexArray(mipVertices);
        for (int mip = first; mip <= last; mip++) {
            attachTile(mip);
            // Only the level read is in range: writing the next one is no feedback loop.
            levels(mip - 1, mip - 1);
            Gdx.gl.glViewport(0, 0, TILE >> mip, TILE >> mip);
            Gdx.gl.glDrawArrays(GL20.GL_TRIANGLES, 0, 3);
        }
        unbindTile();
    }

    /**
     * A built page's levels sharpened in place ({@link #SHARPEN}): each copied to the tile's level of its size, then
     * drawn back through the kernel where the texel and its eight neighbours are fully covered, as it was elsewhere.
     */
    private void sharpen(int layer) {
        Gdx.gl.glDisable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        Gdx.gl30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        Gdx.gl30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        for (int mip = 0; mip < LEVELS; mip++) {
            int size = PAGE_TEXELS >> mip;
            for (int target = 0; target < FORMATS.length; target++) {
                Gdx.gl30.glFramebufferTextureLayer(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                      pages.array(target).getTextureObjectHandle(), mip, layer);
                Gdx.gl30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D,
                      tiles[target], mip);
                Gdx.gl30.glBlitFramebuffer(0, 0, size, size, 0, 0, size, size, GL20.GL_COLOR_BUFFER_BIT,
                      GL20.GL_NEAREST);
            }
        }
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, pageFramebuffer);
        Gdx.gl.glEnable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        sharpen.bind();
        for (int i = 0; i < FORMATS.length; i++) { sharpen.setUniformi("u_source" + i, i); }
        sharpen.setUniformf("u_sharpen", SHARPEN);
        org.lwjgl.opengl.GL30.glBindVertexArray(mipVertices);
        levels(0, LEVELS - 1);
        for (int mip = 0; mip < LEVELS; mip++) {
            pages.attach(layer, mip);
            sharpen.setUniformi("u_level", mip);
            Gdx.gl.glViewport(0, 0, PAGE_TEXELS >> mip, PAGE_TEXELS >> mip);
            Gdx.gl.glDrawArrays(GL20.GL_TRIANGLES, 0, 3);
        }
        unbindTile();
    }

    /** Binds the tile's targets to the first units with only levels {@code base} to {@code max} in range. */
    private void levels(int base, int max) {
        for (int i = 0; i < FORMATS.length; i++) {
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + i);
            Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, tiles[i]);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_BASE_LEVEL, base);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, max);
        }
    }

    /** Every level of the tile's targets in range again, and their units free. */
    private void unbindTile() {
        levels(0, TILE_LEVELS - 1);
        for (int i = 0; i < FORMATS.length; i++) {
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + i);
            Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        }
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
    }

    /** The tile's levels {@code at} to at+2 into the page's levels 0 to 2, at block (i, j) of each: plain copies. */
    private void copyTile(int layer, int at, int i, int j) {
        Gdx.gl.glDisable(GpuLinearOverlay.FRAMEBUFFER_SRGB);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        Gdx.gl30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        for (int mip = 0; mip < LEVELS; mip++) {
            int block = TILE >> (at + mip);
            for (int target = 0; target < FORMATS.length; target++) {
                Gdx.gl30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D,
                      tiles[target], at + mip);
                Gdx.gl30.glFramebufferTextureLayer(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                      pages.array(target).getTextureObjectHandle(), mip, layer);
                Gdx.gl30.glBlitFramebuffer(0, 0, block, block, i * block, j * block, (i + 1) * block, (j + 1) * block,
                      GL20.GL_COLOR_BUFFER_BIT, GL20.GL_NEAREST);
            }
        }
    }

    private void attachTile(int mip) {
        for (int i = 0; i < FORMATS.length; i++) {
            Gdx.gl30.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL20.GL_TEXTURE_2D,
                  tiles[i], mip);
        }
    }

    /** The base tile's targets with every level, its depth, its framebuffers and the reduction and sharpening. */
    private void createTile() {
        int previous = GL11.glGetInteger(GL20.GL_FRAMEBUFFER_BINDING);
        for (int i = 0; i < FORMATS.length; i++) {
            tiles[i] = Gdx.gl.glGenTexture();
            Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, tiles[i]);
            for (int mip = 0; mip < TILE_LEVELS; mip++) {
                Gdx.gl30.glTexImage2D(GL20.GL_TEXTURE_2D, mip, FORMATS[i], TILE >> mip, TILE >> mip, 0, GL20.GL_RGBA,
                      GL20.GL_UNSIGNED_BYTE, null);
            }
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, TILE_LEVELS - 1);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MIN_FILTER, GL20.GL_NEAREST_MIPMAP_NEAREST);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MAG_FILTER, GL20.GL_NEAREST);
        }
        Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        tileDepth = Gdx.gl.glGenRenderbuffer();
        Gdx.gl.glBindRenderbuffer(GL20.GL_RENDERBUFFER, tileDepth);
        Gdx.gl.glRenderbufferStorage(GL20.GL_RENDERBUFFER, GL20.GL_DEPTH_COMPONENT16, TILE, TILE);
        Gdx.gl.glBindRenderbuffer(GL20.GL_RENDERBUFFER, 0);
        IntBuffer targets = BufferUtils.newIntBuffer(FORMATS.length);
        for (int i = 0; i < FORMATS.length; i++) { targets.put(GL30.GL_COLOR_ATTACHMENT0 + i); }
        targets.flip();
        tileFramebuffer = Gdx.gl.glGenFramebuffer();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, tileFramebuffer);
        Gdx.gl.glFramebufferRenderbuffer(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_RENDERBUFFER, tileDepth);
        attachTile(0);
        Gdx.gl30.glDrawBuffers(FORMATS.length, targets);
        int status = Gdx.gl.glCheckFramebufferStatus(GL20.GL_FRAMEBUFFER);
        // The page framebuffer draws the sharpening into a page's three arrays at once (GpuPageCache.attach).
        pageFramebuffer = Gdx.gl.glGenFramebuffer();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, pageFramebuffer);
        targets.rewind();
        Gdx.gl30.glDrawBuffers(FORMATS.length, targets);
        // The coarse pages' multisampled render (4 samples, which GL 3 guarantees for these formats).
        coarseFramebuffer = Gdx.gl.glGenFramebuffer();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, coarseFramebuffer);
        for (int i = 0; i < FORMATS.length; i++) {
            coarseTargets[i] = Gdx.gl.glGenRenderbuffer();
            Gdx.gl.glBindRenderbuffer(GL20.GL_RENDERBUFFER, coarseTargets[i]);
            Gdx.gl30.glRenderbufferStorageMultisample(GL20.GL_RENDERBUFFER, 4, FORMATS[i], TILE, TILE);
            Gdx.gl.glFramebufferRenderbuffer(GL20.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL20.GL_RENDERBUFFER,
                  coarseTargets[i]);
        }
        coarseDepth = Gdx.gl.glGenRenderbuffer();
        Gdx.gl.glBindRenderbuffer(GL20.GL_RENDERBUFFER, coarseDepth);
        Gdx.gl30.glRenderbufferStorageMultisample(GL20.GL_RENDERBUFFER, 4, GL20.GL_DEPTH_COMPONENT16, TILE, TILE);
        Gdx.gl.glBindRenderbuffer(GL20.GL_RENDERBUFFER, 0);
        Gdx.gl.glFramebufferRenderbuffer(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_RENDERBUFFER, coarseDepth);
        targets.rewind();
        Gdx.gl30.glDrawBuffers(FORMATS.length, targets);
        int coarseStatus = Gdx.gl.glCheckFramebufferStatus(GL20.GL_FRAMEBUFFER);
        if (coarseStatus != GL20.GL_FRAMEBUFFER_COMPLETE) { status = coarseStatus; }
        readFramebuffer = Gdx.gl.glGenFramebuffer();
        drawFramebuffer = Gdx.gl.glGenFramebuffer();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, previous);
        if (status != GL20.GL_FRAMEBUFFER_COMPLETE) {
            usable = false;
            LOGGER.warn("Ground material cache off: base tile framebuffer incomplete ({})", status);
        }
        mipVertices = org.lwjgl.opengl.GL30.glGenVertexArrays();
        prepare();
    }

    /**
     * Links the reduction and the sharpening, as the owning terrain is made: Intel holds a link on the render thread for
     * the whole of the shader worker's current one, and the first fill comes while the terrain's programs link there (a
     * 17 s frame of a cold load on Iris Xe).
     */
    void prepare() {
        if (!ENABLED || means != null) { return; }
        means = program("ground material cache means", """
              void main() {
                  ivec2 p = ivec2(gl_FragCoord.xy) * 2;
                  colour = mean(u_source0, p);
                  moments = mean(u_source1, p);
                  detail = mean(u_source2, p);
              }
              """);
        sharpen = program("ground material cache sharpening", """
              uniform int u_level;
              uniform float u_sharpen;
              void main() {
                  ivec2 p = ivec2(gl_FragCoord.xy), size = textureSize(u_source0, u_level);
                  colour = texelFetch(u_source0, p, u_level);
                  moments = texelFetch(u_source1, p, u_level);
                  detail = texelFetch(u_source2, p, u_level);
                  if (any(lessThan(p, ivec2(1))) || any(greaterThan(p, size - 2))) return;
                  // The separable kernel (-a, 1 + 2a, -a) squared, where the texel and its neighbours are all covered:
                  // colour, height, cavity and relief; elsewhere (a top's edge) the plain average stays.
                  vec4 c = vec4(0.0);
                  vec2 d = vec2(0.0);
                  float covered = 1.0;
                  for (int j = -1; j <= 1; j++) {
                      for (int i = -1; i <= 1; i++) {
                          float w = (i == 0 ? 1.0 + 2.0 * u_sharpen : -u_sharpen)
                                * (j == 0 ? 1.0 + 2.0 * u_sharpen : -u_sharpen);
                          ivec2 q = p + ivec2(i, j);
                          covered = min(covered, texelFetch(u_source1, q, u_level).a);
                          c += w * texelFetch(u_source0, q, u_level);
                          d += w * texelFetch(u_source2, q, u_level).xy;
                      }
                  }
                  if (covered > .998) {
                      colour = clamp(c, 0.0, 1.0);
                      detail.xy = clamp(d, 0.0, 1.0);
                  }
              }
              """);
    }

    /**
     * A full-screen triangle drawing the three targets from the tile's three ({@code u_source0..2}, a texel's four
     * below it averaged by {@code mean}) with the given main.
     */
    private static ShaderProgram program(String name, String main) {
        String vertex = """
              #version 330 core
              void main() {
                  vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
              }
              """;
        String fragment = """
              #version 330 core
              uniform sampler2D u_source0, u_source1, u_source2;
              layout(location = 0) out vec4 colour;
              layout(location = 1) out vec4 moments;
              layout(location = 2) out vec4 detail;
              vec4 mean(sampler2D source, ivec2 p) {
                  return .25 * (texelFetch(source, p, 0) + texelFetch(source, p + ivec2(1, 0), 0)
                        + texelFetch(source, p + ivec2(0, 1), 0) + texelFetch(source, p + ivec2(1, 1), 0));
              }
              """ + main;
        return GpuGlsl.compile(name, vertex, fragment);
    }

    // ---- Programs ----

    /** Tint the selected draw path, not page residency: a partly covered terrain page still draws directly. */
    void registerDebug(DefaultShader shader, boolean cached) {
        shader.register("u_materialCacheDebug", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                if (cached) {
                    float[] colour = DEBUG_LEVELS[Math.clamp(level, 0, TOP_LEVEL)];
                    target.set(id, colour[0], colour[1], colour[2], debug ? .72f : 0);
                } else {
                    target.set(id, 1f, .025f, .025f, debug ? .72f : 0);
                }
            }
        });
    }

    /** A fill program's texel (fillTexel). Its creation (a load, or a shader edit) rebuilds every page. */
    void registerFill(DefaultShader shader) {
        invalidateAll();
        shader.register("u_cacheClosePixel", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                target.set(id, fillTexel);
            }
        });
    }

    /**
     * A cached-lit program's page arrays and table: a wall's ({@code wall}) at the walls' binding. A program the
     * context cannot serve (more samplers than units, a table of another size) leaves the cache unused for this
     * terrain, and frees its storage.
     */
    void registerCached(DefaultShader shader, boolean wall) {
        int program = shader.program.getHandle();
        int block = GL31.glGetUniformBlockIndex(program, "MaterialCachePages");
        if (block == GL31.GL_INVALID_INDEX) { return; }
        int size = GL31.glGetActiveUniformBlocki(program, block, GL31.GL_UNIFORM_BLOCK_DATA_SIZE);
        int samplers = 0;
        for (String name : shader.program.getUniforms()) {
            int type = shader.program.getUniformType(name);
            if (type == GL20.GL_SAMPLER_2D || type == GL20.GL_SAMPLER_CUBE || type == GL30.GL_SAMPLER_2D_ARRAY
                  || type == GL30.GL_SAMPLER_3D || type == GL30.GL_SAMPLER_2D_SHADOW) { samplers++; }
        }
        IntBuffer units = BufferUtils.newIntBuffer(16);
        Gdx.gl.glGetIntegerv(GL20.GL_MAX_TEXTURE_IMAGE_UNITS, units);
        if (size != GpuPageCache.TABLE_BYTES || samplers > units.get(0)) {
            LOGGER.warn("Ground material cache off: page table of {} bytes (expected {}), {} samplers of {} units",
                  size, GpuPageCache.TABLE_BYTES, samplers, units.get(0));
            usable = false;
            pages.allocate(0);
            prewarmed = true;
            return;
        }
        GL31.glUniformBlockBinding(program, block, wall ? WALL_BINDING : BINDING);
        for (int i = 0; i < SAMPLERS.length; i++) {
            int index = i;
            shader.register(SAMPLERS[i], new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    if (pages.allocated()) { target.set(id, pages.array(index)); }
                }
            });
        }
    }

    /** A page's (x, y), mixed as the page cache's keys are ({@link GpuPageCache#KEY_MIX}). */
    private static long pack(int x, int y) { return (((long) x << 32) | (y & 0xFFFFFFFFL)) * GpuPageCache.KEY_MIX; }

    private static int unpackX(long packed) { return (int) (packed * GpuPageCache.KEY_UNMIX >> 32); }

    private static int unpackY(long packed) { return (int) (packed * GpuPageCache.KEY_UNMIX); }

    void dispose() {
        pages.dispose();
        if (means != null) { means.dispose(); means = null; }
        if (sharpen != null) { sharpen.dispose(); sharpen = null; }
        if (mipVertices != 0) { org.lwjgl.opengl.GL30.glDeleteVertexArrays(mipVertices); mipVertices = 0; }
        for (int i = 0; i < tiles.length; i++) {
            if (tiles[i] != 0) { Gdx.gl.glDeleteTexture(tiles[i]); tiles[i] = 0; }
        }
        if (tileDepth != 0) { Gdx.gl.glDeleteRenderbuffer(tileDepth); tileDepth = 0; }
        for (int i = 0; i < coarseTargets.length; i++) {
            if (coarseTargets[i] != 0) { Gdx.gl.glDeleteRenderbuffer(coarseTargets[i]); coarseTargets[i] = 0; }
        }
        if (coarseDepth != 0) { Gdx.gl.glDeleteRenderbuffer(coarseDepth); coarseDepth = 0; }
        for (int framebuffer : new int[] { tileFramebuffer, readFramebuffer, drawFramebuffer, pageFramebuffer,
              coarseFramebuffer }) {
            if (framebuffer != 0) { Gdx.gl.glDeleteFramebuffer(framebuffer); }
        }
        tileFramebuffer = readFramebuffer = drawFramebuffer = pageFramebuffer = coarseFramebuffer = 0;
        retireTwins();
        copied.clear();
    }
}
