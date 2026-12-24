/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.BitSet;
import java.util.List;

import megamek.common.board.Coords;
import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.ShortArray;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** A view's visible rows of candidate ground cover. The backend draws each run over its own ground map. */
final class GroundCoverPlan {
    /** The ranks a hex's worth of candidates span: a blade stands while its rank is below its density times these. */
    static final int RANKS_PER_HEX = 4096;
    /**
     * An eight-metre square holds seven tall blades or wheat stalks per square metre, plus shorter grass up close.
     * Tundra fills {@link #TUFTS} tufts of {@link #TUFT_BLADES} blades. Each maize cell holds up to two plants.
     */
    static final float TILE_METRES = 8;
    static final int TILE_BLADES = 448, TUFTS = 2, TUFT_BLADES = 112, CROP_CELLS = 5;
    // Two rounds of leaves in each of the four half-metre cells around a tall clump.
    private static final int SHORT_PASSES = 8;
    private static final float SHORT_PIXELS = 2390;
    /** Projected pixels per hex over which grass blades grow in. */
    static final float START_PIXELS = 120, FULL_PIXELS = 500;
    /**
     * Projected pixels per hex over which a tussock's blades stand up, a little before the meadow's first blades, and
     * below which fewer of them stand, each widening by as much (terrain-grass.glsl).
     */
    static final float TUFT_START_PIXELS = 100, TUFT_STAND_PIXELS = 140, TUFT_KEEP_PIXELS = 400;
    // Keep the cheap template at distance. Extra segments grow from a coarse vertex over the next 80 pixels.
    static final float FINE_START = 280, FINE_FULL = 360;

    // Each strip gives its part, then pairs of (coarse, fine) fractions starting at the root.
    // Repeated coarse knots collapse onto the same edge. Keep wheat's ear knots on their side of WHEAT_EAR.
    private static final float[][] GRASS = { { 0, 0, 0, 0, .25f, .5f, .5f, .5f, .80f, .5f, .91f } };
    private static final float[][] TUSSOCK = { { 10, 0, 0, 0, .25f, .5f, .5f, .5f, .75f } };
    private static final float[][] WHEAT = { { 1, 0, 0, 0, .45f, .8f, .8f, .96f, .83f, .96f, .96f } };
    private static final float[][] MAIZE = {
          { 2, 0, 0, 0, .3f, .55f, .6f, .9f, .9f }, leaf(3), leaf(4), leaf(5), leaf(6), leaf(7), leaf(8) };

    private static float[] leaf(int part) { return new float[] { part, 0, 0, 0, .3f, .5f, .6f, .5f, .85f }; }

    /** The tallest standing blade, as a fraction of the hex width; shared with cosmetic shrub sizing. */
    static final float MAX_HEIGHT_FRACTION = .07f;

    static final String BLADE_DEFINES = "#define GRASS_START_PIXELS " + START_PIXELS + "\n#define GRASS_FULL_PIXELS " + FULL_PIXELS
          + "\n#define GRASS_TUFT_START " + TUFT_START_PIXELS + "\n#define GRASS_TUFT_STAND " + TUFT_STAND_PIXELS
          + "\n#define GRASS_TUFT_KEEP " + TUFT_KEEP_PIXELS + "\n#define GRASS_ROOTS_PER_HEX " + RANKS_PER_HEX
          + "\n#define GRASS_TILE_METRES " + TILE_METRES + "\n#define GRASS_TILE_BLADES " + TILE_BLADES + ".0"
          + "\n#define GRASS_TUFTS " + TUFTS + "\n#define GRASS_TUFT_BLADES " + TUFT_BLADES + ".0"
          + "\n#define CROP_CELLS " + CROP_CELLS + "\n#define CROP_HEADLAND " + BoardFields.HEADLAND
          + "\n#define CROP_ROW_METRES " + BoardBiome.ROW_METRES + "\n#define CROP_SPACING " + GpuBiomeVegetation.CROP_SPACING
          + "\n#define CROP_ROW_HALF_WIDTH " + GpuBiomeVegetation.ROW_HALF_WIDTH
          + "\n#define CROP_STALK_REACH " + GpuBiomeVegetation.STALK_REACH
          + "\n#define BLADE_FINE_START " + FINE_START + "\n#define BLADE_FINE_FULL " + FINE_FULL
          + "\n#define GRASS_SHORT_PASSES " + SHORT_PASSES + ".0\n#define GRASS_SHORT_PIXELS " + SHORT_PIXELS
          + "\n#define GRASS_MAX_HEIGHT " + MAX_HEIGHT_FRACTION + "\n";

    /** One vec4 per vertex, in the order consumed by terrain-grass.glsl. */
    record Ribbon(float[] points, short[] indices) {
        static final int STRIDE = 4;
        int vertices() { return points.length / STRIDE; }
    }

    private static Ribbon ribbon(float[][] strips, boolean fine) {
        var points = new FloatArray();
        var indices = new ShortArray();
        for (float[] strip : strips) {
            int vertex = points.size / Ribbon.STRIDE;
            for (int pair = 1; pair < strip.length; pair += 2) {
                float coarse = strip[pair];
                if (!fine && pair > 1 && coarse == strip[pair - 2]) { continue; }
                float t = fine ? strip[pair + 1] : coarse;
                for (int side = -1; side <= 1; side += 2) {
                    points.add(side, t, strip[0], coarse);
                }
            }
            points.add(0, 1, strip[0], 1);
            int count = points.size / Ribbon.STRIDE - vertex;
            for (int i = 0; i < count - 2; i++) {
                indices.add((short) (vertex + (i % 2 == 0 ? i : i + 1)),
                      (short) (vertex + (i % 2 == 0 ? i + 1 : i)), (short) (vertex + i + 2));
            }
        }
        return new Ribbon(points.toArray(), indices.toArray());
    }

    /** What a kind's tiles draw: its templates, the hexes it can grow on, and the instances a tile needs at a size. */
    enum Kind {
        GRASS(GroundCoverPlan.GRASS, TILE_BLADES),
        TUSSOCK(GroundCoverPlan.TUSSOCK, TUFTS * TUFT_BLADES),
        WHEAT(GroundCoverPlan.WHEAT, TILE_BLADES),
        MAIZE(GroundCoverPlan.MAIZE, 2 * CROP_CELLS * CROP_CELLS);

        final Ribbon[] templates;
        private final int perTile;

        Kind(float[][] strips, int perTile) {
            templates = new Ribbon[] { ribbon(strips, false), ribbon(strips, true) };
            this.perTile = perTile;
        }

        // Short grass appears well after the fine template takes over. Space is shared by all kinds and both sizes.
        int candidates(int lod) {
            return this == GRASS && lod != 0 ? perTile * (1 + SHORT_PASSES) : perTile;
        }

        /** Whether a hex can grow it, or lend its ground to a neighbour that does (a blend reaches across an edge). */
        boolean grows(BoardScene.Tile tile) {
            if (tile.backdrop().present()) { return false; }
            var biome = BoardBiome.kind(tile);
            return switch (this) {
                case GRASS -> tile.surface() == BoardScene.Surface.GRASS || biome == BoardScene.Biome.TUNDRA;
                case TUSSOCK -> biome == BoardScene.Biome.TUNDRA;
                case WHEAT, MAIZE -> biome == BoardScene.Biome.FIELD;
            };
        }

        /** The instances a tile draws where a hex is {@code pixels} wide: a prefix by rank. */
        int drawn(float pixels, BoardSwitches switches) {
            return switch (this) {
                case GRASS -> (int) Math.ceil(perTile * switches.get(BoardSwitch.MEADOW_SHARE) * density(pixels));
                case TUSSOCK -> TUFTS * (int) Math.ceil(TUFT_BLADES * tuftDensity(pixels));
                case WHEAT -> (int) Math.ceil(perTile
                      * GpuBiomeVegetation.cropDensity(BoardFields.Crop.WHEAT, pixels, switches));
                case MAIZE -> (int) Math.ceil(perTile
                      * GpuBiomeVegetation.cropDensity(BoardFields.Crop.MAIZE, pixels, switches));
            };
        }

        /** The grass and the tussocks the Grass blades option hides; a field's plants stand either way. */
        boolean grass() { return this == GRASS || this == TUSSOCK; }
    }

    /** Whether a hex can grow any blade: a meadow's or tundra's grass, or a field's plants. */
    static boolean grows(BoardScene.Tile tile) {
        return Kind.GRASS.grows(tile) || Kind.WHEAT.grows(tile);
    }

    /** Read the used prefixes of runs and instances until the next call to prepare. */
    static final class Layer {
        final Kind kind;
        /** Per run its first tile's column, its row and the instances each tile draws (terrain-grass.glsl's u_coverRun). */
        final FloatArray runs = new FloatArray();
        final IntArray instances = new IntArray();
        /** The run being gathered along a tile row: its first column and the most any of its tiles draws. */
        private int first, most;
        /** Orthographic views have one density across every tile. */
        private int flatCount;

        Layer(Kind kind) { this.kind = kind; }

        /** The next tile of a row draws {@code drawn}: a run ends where one needs a quarter more or fewer than it draws. */
        void tile(int column, int row, int drawn, boolean last) {
            if (last || drawn > most * 1.25f || drawn < most * .8f) {
                if (most > 0) {
                    runs.addAll(first, row, most);
                    instances.add((column - first) * most);
                }
                first = column;
                most = 0;
            }
            most = Math.max(most, drawn);
        }
    }

    final Layer[] layers = { new Layer(Kind.GRASS), new Layer(Kind.TUSSOCK), new Layer(Kind.WHEAT), new Layer(Kind.MAIZE) };
    /**
     * Where each kind can grow, for the scene's tiles last asked of: a bit a tile and kind over the board's tiles from
     * {@code tilesLeft}, {@code tilesBottom}, {@code tilesAcross} a row; and the board's lowest and highest ground.
     */
    private List<BoardScene.Tile> tiles;
    private final BitSet growing = new BitSet();
    private int tilesLeft, tilesBottom, tilesAcross, tilesUp;
    private final boolean[] grown = new boolean[Kind.values().length];
    float lowest, highest;
    // The seen ground's outline (prepare): eight intersections and, for low flight, the eye.
    private final Vector3[] outline = new Vector3[11];
    { for (int point = 0; point < outline.length; point++) { outline[point] = new Vector3(); } }
    private int revision = -1, boardId = -1;
    private boolean kept, keptGrass;
    boolean mapped, fine, resurveyed;
    float minX, minY, maxX, maxY;
    private BoardSwitches keptSwitches;
    private final float[] view = new float[42], keptView = new float[42];

    private static float density(float pixels) {
        return BoardRelief.smooth((pixels - START_PIXELS) / (FULL_PIXELS - START_PIXELS))
              + SHORT_PASSES * BoardRelief.smooth((pixels - FULL_PIXELS) / (SHORT_PIXELS - FULL_PIXELS));
    }

    /** The share of a tussock's blades standing at this projected size (terrain-grass.glsl). */
    static float tuftDensity(float pixels) {
        return Math.clamp(pixels / TUFT_KEEP_PIXELS, 0, 1)
              * BoardRelief.smooth((pixels - TUFT_START_PIXELS) / (TUFT_STAND_PIXELS - TUFT_START_PIXELS));
    }

    boolean has(Kind kind) { return grown[kind.ordinal()]; }

    private boolean wetland, mud, riverbed, profiled;
    private int lowerFamilies;

    int lowerFamilies() { return lowerFamilies; }

    boolean wetland() { return wetland; }

    boolean mud() { return mud; }

    boolean needsSoil() { return fields() || wetland || mud; }

    boolean riverbed() { return riverbed; }

    boolean needsProfile() { return needsSoil() || riverbed || profiled; }

    boolean fields() { return has(Kind.WHEAT) || has(Kind.MAIZE); }

    void reset() {
        tiles = null;
        kept = mapped = false;
    }

    /** The camera is in framebuffer pixels. Returns true if the run arrays were rebuilt or cleared. */
    boolean prepare(BoardScene scene, Camera camera, boolean grass, BoardSwitches switches) {
        return prepare(scene, camera, grass, switches, 1);
    }

    /**
     * Before a frame draws: each kind's runs of tiles under this view, and the ground map under them. The tiles cover
     * the ground the camera sees close enough for a blade to stand, where the board grows the kind; a run draws the
     * instances its nearest tile needs, and the vertex stage thins the farther ones. {@code grass}: the Grass blades
     * option, which hides the grass and the tussocks; a field's plants stand either way. {@code switches}: the terrain's,
     * which thin the meadow and the fields. Nothing is kept per tile or hex but where each kind can grow at all.
     */
    boolean prepare(BoardScene scene, Camera camera, boolean grass, BoardSwitches switches, float pixelScale) {
        resurveyed = false;
        if (scene != null && sameView(scene, camera, grass, switches, pixelScale)) { return false; }
        kept = mapped = fine = false;
        for (Layer layer : layers) {
            layer.runs.clear();
            layer.instances.clear();
        }
        if (scene == null) { return true; }
        if (revision != BoardGeometry.revision() || boardId != scene.boardId() || tiles != scene.tiles()) {
            survey(scene);
            resurveyed = true;
        }
        // From here the runs, the blades and the rectangle follow from the view, the options and the surveyed ground.
        System.arraycopy(view, 0, keptView, 0, view.length);
        keptGrass = grass;
        keptSwitches = switches;
        kept = true;
        boolean any = false;
        for (Layer layer : layers) { any |= grown[layer.kind.ordinal()] && (grass || !layer.kind.grass()); }
        if (!any) { return true; }
        boolean perspective = camera.projection.val[Matrix4.M33] == 0;
        // The smallest hex any of the board's kinds shows on: a field's plants stand much farther out than grass.
        float smallest = fields()
              ? GpuBiomeVegetation.CROP_FADE[0] * switches.get(BoardSwitch.DETAIL_SCALE)
              : TUFT_START_PIXELS;
        // Beyond this depth a hex is too small for any of them: its size falls with its depth, as at the far plane.
        float scale = perspective ? pixelScale / BoardCamera.worldUnitsPerPixel(camera, outline[8].set(camera.position)
              .mulAdd(camera.direction, camera.far)) * camera.far * BoardGeometry.width() : 0;
        float reach = perspective ? scale / smallest : Float.POSITIVE_INFINITY;
        // The seen ground's outline: where the view's corner rays meet the lowest and the highest ground.
        for (int corner = 0; corner < 4; corner++) {
            Vector3 near = outline[8].set(corner % 2 * 2 - 1, corner / 2 * 2 - 1, -1).prj(camera.invProjectionView);
            Vector3 far = outline[9].set(corner % 2 * 2 - 1, corner / 2 * 2 - 1, 1).prj(camera.invProjectionView).sub(near);
            float depth = outline[10].set(near).sub(camera.position).dot(camera.direction), along = far.dot(camera.direction);
            for (int level = 0; level < 2; level++) {
                float t = Math.abs(far.z) < 1e-6f ? 1 : ((level == 0 ? lowest : highest) - near.z) / far.z;
                // No farther than a blade shows.
                if (perspective) { t = Math.min(t < 0 ? Float.POSITIVE_INFINITY : t, Math.max(0, (reach - depth) / along)); }
                outline[corner * 2 + level].set(near).mulAdd(far, t);
            }
        }
        // When flying between valley and peak, both extrema can be far in front of the eye.
        // Include the near end of the view so the convex outline still contains the shelf below us.
        int points = 8;
        if (perspective && camera.position.z >= lowest && camera.position.z <= highest + BoardGeometry.level()) {
            outline[points++].set(camera.position);
        }
        float tile = BoardRelief.metres(TILE_METRES);
        minX = minY = Float.POSITIVE_INFINITY;
        maxX = maxY = Float.NEGATIVE_INFINITY;
        for (int point = 0; point < points; point++) {
            minX = Math.min(minX, outline[point].x); maxX = Math.max(maxX, outline[point].x);
            minY = Math.min(minY, outline[point].y); maxY = Math.max(maxY, outline[point].y);
        }
        // The board's own ground alone: no blade stands beyond it.
        float left = tilesLeft * tile, right = (tilesLeft + tilesAcross) * tile;
        minX = Math.max(minX, left); maxX = Math.min(maxX, right);
        minY = Math.max(minY, tilesBottom * tile); maxY = Math.min(maxY, (tilesBottom + tilesUp) * tile);
        if (!(maxX > minX) || !(maxY > minY)) { return true; }
        // A hex's pixels at one size everywhere, or falling with depth: a tile's nearest point is its centre's depth
        // less its half extent along the view.
        float flat = BoardGeometry.width() * (pixelScale / BoardCamera.worldUnitsPerPixel(camera, outline[0])), pixels = 0;
        if (!perspective) {
            // At board fit the projected size alone can rule out every row.
            boolean visible = false;
            for (Layer layer : layers) {
                layer.flatCount = grown[layer.kind.ordinal()] && (grass || !layer.kind.grass())
                      ? layer.kind.drawn(flat, switches) : 0;
                visible |= layer.flatCount > 0;
            }
            if (!visible) { return true; }
        }
        Vector3 eye = camera.position, view = camera.direction;
        // Roots can drift past a tile by 5 m plus a .9 m radius for tussocks, or up to .15 m for crops.
        float drift = BoardRelief.metres(grass && has(Kind.TUSSOCK) ? 5.9f : .15f);
        float half = (Math.abs(view.x) + Math.abs(view.y)) * (tile / 2 + drift)
              + Math.abs(view.z) * ((highest - lowest) / 2 + .001f * BoardGeometry.width());
        for (int row = (int) Math.floor(minY / tile); row <= Math.min((int) Math.floor(maxY / tile), tilesBottom + tilesUp - 1); row++) {
            // The outline's reach across this row of tiles: of every line between two of its points.
            float bottom = row * tile, top = bottom + tile, from = Float.POSITIVE_INFINITY, to = Float.NEGATIVE_INFINITY;
            for (int a = 0; a < points; a++) {
                for (int b = a; b < points; b++) {
                    Vector3 p = outline[a], q = outline[b];
                    if (Math.max(p.y, q.y) < bottom || Math.min(p.y, q.y) > top) { continue; }
                    float span = q.y - p.y;
                    float enter = span == 0 ? 0 : Math.clamp((bottom - p.y) / span, 0, 1);
                    float leave = span == 0 ? 1 : Math.clamp((top - p.y) / span, 0, 1);
                    float x0 = p.x + (q.x - p.x) * enter, x1 = p.x + (q.x - p.x) * leave;
                    from = Math.min(from, Math.min(x0, x1)); to = Math.max(to, Math.max(x0, x1));
                }
            }
            from = Math.max(from, left); to = Math.min(to, right);
            if (!(to > from)) { continue; }
            int first = (int) Math.floor(from / tile), end = Math.min((int) Math.floor(to / tile) + 1, tilesLeft + tilesAcross);
            for (Layer layer : layers) { layer.first = first; layer.most = 0; }
            for (int column = first; column <= end; column++) {
                float size = 0;
                int bit = -1;
                if (column < end) {
                    float depth = ((column + .5f) * tile - eye.x) * view.x + (bottom + tile / 2 - eye.y) * view.y
                          + ((lowest + highest) / 2 - eye.z) * view.z - half;
                    size = perspective ? scale / Math.max(depth, camera.near) : flat;
                    bit = ((row - tilesBottom) * tilesAcross + column - tilesLeft) * layers.length;
                }
                for (Layer layer : layers) {
                    int kind = layer.kind.ordinal();
                    boolean drawn = bit >= 0 && growing.get(bit + kind) && (grass || !layer.kind.grass());
                    int count = !drawn ? 0 : perspective ? layer.kind.drawn(size, switches) : layer.flatCount;
                    layer.tile(column, row, count, column == end);
                    if (count > 0) { mapped = true; pixels = Math.max(pixels, size); }
                }
            }
        }
        fine = pixels >= FINE_START;
        return true;
    }

    /**
     * Whether this frame's view, options and ground are those the kept runs were made for: the camera's matrices,
     * position, direction, planes and height in pixels, the scene pixel scale, the Grass blades option, the switches,
     * and the surveyed tiles. Leaves this frame's view in {@link #view}.
     */
    private boolean sameView(BoardScene scene, Camera camera, boolean grass, BoardSwitches switches, float pixelScale) {
        System.arraycopy(camera.projection.val, 0, view, 0, 16);
        System.arraycopy(camera.view.val, 0, view, 16, 16);
        view[32] = camera.position.x; view[33] = camera.position.y; view[34] = camera.position.z;
        view[35] = camera.direction.x; view[36] = camera.direction.y; view[37] = camera.direction.z;
        view[38] = camera.near; view[39] = camera.far; view[40] = camera.viewportHeight;
        view[41] = pixelScale;
        return kept && grass == keptGrass && switches.equals(keptSwitches) && revision == BoardGeometry.revision()
              && boardId == scene.boardId() && tiles == scene.tiles() && java.util.Arrays.equals(view, keptView);
    }

    /**
     * Where each kind can grow on the scene's tiles: every tile a growing hex or its neighbour's edge reaches, so that
     * no instance is drawn over ground that grows none of its kind; and the board's lowest and highest ground.
     */
    void survey(BoardScene scene) {
        revision = BoardGeometry.revision();
        boardId = scene.boardId();
        tiles = scene.tiles();
        float tile = BoardRelief.metres(TILE_METRES), reach = BoardGeometry.width() * .5f + BoardRelief.metres(6);
        Vector3 last = BoardGeometry.center(new Coords(scene.width() - 1, scene.height() - 1), 0);
        float edge = BoardGeometry.width();
        tilesLeft = (int) Math.floor(-edge / tile);
        tilesBottom = (int) Math.floor((Math.min(0, last.y) - edge) / tile);
        tilesAcross = (int) Math.floor((last.x + edge) / tile) - tilesLeft + 1;
        tilesUp = (int) Math.floor((Math.max(0, last.y) + edge) / tile) - tilesBottom + 1;
        growing.clear();
        wetland = mud = riverbed = profiled = false;
        lowerFamilies = 0;
        java.util.Arrays.fill(grown, false);
        lowest = Float.POSITIVE_INFINITY;
        highest = Float.NEGATIVE_INFINITY;
        Kind[] kinds = Kind.values();
        for (BoardScene.Tile hex : tiles) {
            lowest = Math.min(lowest, BoardGeometry.groundZ(hex));
            highest = Math.max(highest, BoardGeometry.groundZ(hex));
            var biome = BoardBiome.kind(hex);
            wetland |= biome == BoardScene.Biome.MARSH || biome == BoardScene.Biome.QUICKSAND;
            mud |= biome == BoardScene.Biome.MUD || hex.deckMud();
            riverbed |= TerrainShore.clearWater(hex) || hex.frozen() && hex.water();
            // Tinted lakes still need the bed profile and sublevel floor, even without a clear river.
            boolean water = TerrainShore.openWater(hex) != null;
            if (water || BoardSurfaceBlend.naturalBank(hex) || hex.surface() == BoardScene.Surface.CONCRETE) {
                profiled = true;
                if (hex.floor() < 0) { lowerFamilies |= hex.groundCover().mask(); }
            }
            int grows = 0;
            for (Kind kind : kinds) {
                if (kind.grows(hex)) {
                    grows |= 1 << kind.ordinal();
                    grown[kind.ordinal()] = true;
                }
            }
            if (grows == 0) { continue; }
            float x = BoardGeometry.centerX(hex.coords()), y = BoardGeometry.centerY(hex.coords());
            for (int row = (int) Math.floor((y - reach) / tile); row <= (int) Math.floor((y + reach) / tile); row++) {
                for (int column = (int) Math.floor((x - reach) / tile); column <= (int) Math.floor((x + reach) / tile); column++) {
                    if (row < tilesBottom || row >= tilesBottom + tilesUp || column < tilesLeft || column >= tilesLeft + tilesAcross) {
                        continue;
                    }
                    int bit = ((row - tilesBottom) * tilesAcross + column - tilesLeft) * kinds.length;
                    for (Kind kind : kinds) {
                        if ((grows & 1 << kind.ordinal()) != 0) { growing.set(bit + kind.ordinal()); }
                    }
                }
            }
        }
        if (!grown[Kind.WHEAT.ordinal()]) { return; }
        // A field's tile draws the crops of the parcels that reach it, or a plant's own offset beyond it.
        int wheat = Kind.WHEAT.ordinal(), maize = Kind.MAIZE.ordinal();
        grown[wheat] = grown[maize] = false;
        for (int index = 0; index < tilesAcross * tilesUp; index++) {
            int bit = index * kinds.length;
            if (!growing.get(bit + wheat)) { continue; }
            float left = (index % tilesAcross + tilesLeft) * TILE_METRES - .5f, right = left + TILE_METRES + 1;
            float low = (index / tilesAcross + tilesBottom) * TILE_METRES - .5f, high = low + TILE_METRES + 1;
            int crops = BoardFields.crops(left, low, right, high);
            growing.set(bit + wheat, (crops & BoardFields.Crop.WHEAT.bit) != 0);
            growing.set(bit + maize, (crops & BoardFields.Crop.MAIZE.bit) != 0);
            grown[wheat] |= growing.get(bit + wheat);
            grown[maize] |= growing.get(bit + maize);
        }
    }
}
