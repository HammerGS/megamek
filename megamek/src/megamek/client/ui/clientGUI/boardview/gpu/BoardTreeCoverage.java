/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import javax.imageio.ImageIO;

import megamek.common.Configuration;
import megamek.common.board.BoardModelBounds;
import megamek.logging.MMLogger;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/**
 * Visual cover of the chosen plants, measured once when a scene is captured, independent of camera and LOD.
 * Solid models can supply a measured footprint. Otherwise project the mesh and its cutouts exactly as for
 * a distant view. Closing two-percent gaps groups
 * tiny leaf holes into a crown. Cacti use 85% of their XY box dimensions,
 * allowing some space between arms without treating that entire empty rectangle as foliage.
 * Bare trees contribute about fifteen percent visual cover at their normal width; neither twig pixels nor their
 * entire branch envelope gives a readable population. Their contributions accumulate instead of filling twig gaps.
 */
final class BoardTreeCoverage {
    private static final MMLogger LOGGER = MMLogger.create(BoardTreeCoverage.class);
    private static final int GRID = 32;
    /** Leave room for the closing filter around the plant's bounds. */
    private static final float PANEL_MARGIN = 1.04f;
    private static final Map<Source, Crown> CROWNS = new ConcurrentHashMap<>();

    private record Source(File root, String asset) { }

    static final BiPredicate<Float, Float> CLEAR = (x, y) -> true;
    private static final BitSet HEX = mask(CLEAR);
    private final BitSet available;
    private final BitSet covered = new BitSet(GRID * GRID);
    private float credit;

    record Addition(BitSet pixels, float credit) {
        boolean isEmpty() { return pixels.isEmpty() && credit == 0; }
    }

    /** Reload both source geometry and its matching top projection before the next scene capture. */
    static void reload() { BoardModelBounds.reload(); CROWNS.clear(); BoardPlantFootprint.reload(); }

    BoardTreeCoverage(BiPredicate<Float, Float> clear) {
        available = clear == CLEAR ? HEX : mask(clear);
    }

    private static BitSet mask(BiPredicate<Float, Float> clear) {
        var available = new BitSet(GRID * GRID);
        for (int y = 0; y < GRID; y++) {
            for (int x = 0; x < GRID; x++) {
                float px = sampleX(x), py = sampleY(y);
                if (inside(px, py, 0) && clear.test(px, py)) { available.set(y * GRID + x); }
            }
        }
        return available;
    }

    static float target(int density) { return density >= 3 ? 1 : density == 2 ? .75f : .3f; }

    /** Population limits take priority over coverage targets; ordinary plants are never resized to meet either. */
    static int canopyLimit(int density) { return Math.clamp(density, 1, 3) * 3; }
    static int cactusLimit(int density) { return density >= 3 ? 12 : density == 2 ? 8 : 3; }

    /** Rigid colonies retain their independent collision-safe packing budget. */
    static int colonyLimit(int density) { return density >= 3 ? 36 : density == 2 ? 20 : 8; }

    static boolean broadleaf(String asset) {
        return asset.startsWith("vegetation/birch") || asset.startsWith("vegetation/willow")
              || asset.startsWith("vegetation/tree") && !bare(asset);
    }

    static boolean bare(String asset) { return asset.startsWith("vegetation/tree-dead"); }
    static int bareLimit(int density) { return Math.clamp(density, 1, 3) * 2; }

    /** Whole authored crown at the supplied scale, before placement, overlap or hex-edge clipping. */
    static float crownFraction(String asset, float scale) {
        return crown(asset).area * scale * scale / (BoardGeometry.TILE_WIDTH * BoardGeometry.TILE_HEIGHT * .75f);
    }

    float fraction() { return fraction(covered.cardinality(), credit); }
    float with(Addition addition) { return fraction(covered.cardinality() + addition.pixels.cardinality(), credit + addition.credit); }
    private float fraction(int count, float sparse) { return available.isEmpty() ? 0 : Math.min(1, (float) count / available.cardinality() + sparse); }
    void add(Addition addition) { covered.or(addition.pixels); credit += addition.credit; }

    /** Leafy crowns count only new ground inside the hex; bare trees use a bounded visual contribution. */
    Addition addition(BoardScene.Feature plant) {
        var result = new BitSet(GRID * GRID);
        if (bare(plant.asset())) {
            float width = plant.scale() / 1.7f;
            return new Addition(result, available.isEmpty() ? 0 : .15f * width * width * (float) (plant.stretch().x() * plant.stretch().y()));
        }
        Crown crown = crown(plant.asset());
        float scale = scale(plant, crown.bounds[5] - crown.bounds[2]) * (plant.asset().startsWith("vegetation/cactus") ? .85f : 1);
        double angle = Math.toRadians(plant.rotation()), cos = Math.cos(angle), sin = Math.sin(angle);
        // Bound the rotated crown panel in model hex space before testing its individual samples.
        double sx = scale * plant.stretch().x(), sy = scale * plant.stretch().y();
        float[] bounds = crown.bounds;
        double mx = (bounds[0] + bounds[3]) * .5f * sx, my = (bounds[1] + bounds[4]) * .5f * sy;
        double cx = plant.x() + mx * cos - my * sin, cy = plant.y() + my * cos + mx * sin;
        double rx = .5 * crown.span * (Math.abs(sx * cos) + Math.abs(sy * sin));
        double ry = .5 * crown.span * (Math.abs(sx * sin) + Math.abs(sy * cos));
        int left = first(cx - rx, BoardGeometry.TILE_WIDTH), right = last(cx + rx, BoardGeometry.TILE_WIDTH);
        int bottom = first(cy - ry, BoardGeometry.TILE_HEIGHT), top = last(cy + ry, BoardGeometry.TILE_HEIGHT);
        for (int row = bottom; row <= top; row++) {
            float dy = sampleY(row) - plant.y();
            for (int col = left; col <= right; col++) {
                int i = row * GRID + col;
                if (!available.get(i) || covered.get(i)) { continue; }
                float dx = sampleX(col) - plant.x();
                float x = (float) ((dx * cos + dy * sin) / sx);
                float y = (float) ((dy * cos - dx * sin) / sy);
                if (crown.contains(x, y)) { result.set(i); }
            }
        }
        return new Addition(result, 0);
    }

    /** XY scale in model hex units, shared with the renderer; Mars embeds six percent of its source height. */
    static float scale(BoardScene.Feature plant, float sourceHeight) {
        boolean coral = plant.asset().startsWith("mars/");
        return coral || plant.asset().startsWith("fungus/") || plant.asset().startsWith("vegetation/foliage-")
              ? plant.height() * BoardGeometry.level() / BoardGeometry.hexScale() / (sourceHeight * (coral ? .94f : 1)) : plant.scale();
    }

    private static boolean inside(float x, float y, float margin) {
        float w = BoardGeometry.TILE_WIDTH, h = BoardGeometry.TILE_HEIGHT;
        return Math.abs(y) <= h / 2 - margin
              && h / 2 * Math.abs(x) + w / 4 * Math.abs(y) <= w * h / 4 - margin * Math.hypot(h / 2, w / 4);
    }

    // Round outwards around sample centres. The original crown test still decides all edge pixels.
    private static int first(double lower, float size) {
        return Math.max(0, (int) Math.floor(lower * GRID / size + (GRID - 1) * .5));
    }

    private static int last(double upper, float size) {
        return Math.min(GRID - 1, (int) Math.ceil(upper * GRID / size + (GRID - 1) * .5));
    }

    private static float sampleX(int column) { return ((column + .5f) / GRID - .5f) * BoardGeometry.TILE_WIDTH; }
    private static float sampleY(int row) { return ((row + .5f) / GRID - .5f) * BoardGeometry.TILE_HEIGHT; }

    private record Crown(float[] bounds, boolean[][] mask, float span, float area) {
        private Crown(float[] bounds, boolean[][] mask, float span) {
            this(bounds, mask, span, area(bounds, mask, span));
        }

        private static float area(float[] bounds, boolean[][] mask, float span) {
            if (mask == null) { return (bounds[3] - bounds[0]) * (bounds[4] - bounds[1]); }
            int pixels = 0;
            for (var row : mask) {
                for (boolean covered : row) { if (covered) { pixels++; } }
            }
            return span * span * pixels / (mask.length * mask.length);
        }

        boolean contains(float x, float y) {
            if (mask == null) { return x >= bounds[0] && x <= bounds[3] && y >= bounds[1] && y <= bounds[4]; }
            int px = (int) Math.floor(((x - (bounds[0] + bounds[3]) * .5f) / span + .5f) * mask.length);
            int py = (int) Math.floor((.5f - (y - (bounds[1] + bounds[4]) * .5f) / span) * mask.length);
            return px >= 0 && px < mask.length && py >= 0 && py < mask.length && mask[py][px];
        }
    }

    private static Crown crown(String asset) {
        return CROWNS.computeIfAbsent(new Source(Configuration.dataDir(), asset), BoardTreeCoverage::read);
    }

    private static Crown read(Source source) {
        String asset = source.asset();
        File file = new File(source.root(), "models/board/textures/vegetation/impostors/"
              + asset.substring(asset.lastIndexOf('/') + 1) + "_crown.png").getAbsoluteFile();
        float[] bounds = BoardModelBounds.bounds(asset);
        if (bounds == null) { return new Crown(new float[] { -3, -3, 0, 3, 3, 30 }, null, 6); }
        float span = Math.max(bounds[3] - bounds[0], bounds[4] - bounds[1]) * PANEL_MARGIN;
        if (asset.startsWith("vegetation/cactus")) { return new Crown(bounds, null, span); }
        try {
            boolean[][] mask;
            if (file.isFile()) {
                var image = ImageIO.read(file);
                if (image == null || image.getWidth() != image.getHeight()) { throw new IOException("Expected a square mask"); }
                int size = image.getHeight();
                mask = new boolean[size][size];
                for (int y = 0; y < size; y++) {
                    for (int x = 0; x < size; x++) { mask[y][x] = image.getRGB(x, y) >>> 24 >= 128; }
                }
            } else {
                File root = new File(source.root(), "models/board");
                var levels = RigidGlb.loadLods(RigidGlb.source(root, asset), root.toPath(), TreeLod.IMPOSTOR);
                mask = footprint((RigidGlb.Data) levels.getLast(), bounds, span);
            }
            int radius = Math.max(1, Math.round(mask.length * .02f));
            return new Crown(bounds, filter(filter(mask, radius, true), radius, false), span);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Cannot measure crown {}: {}. Using model XY bounds", asset, failure.getMessage());
            return new Crown(bounds, null, span);
        }
    }

    /** Project the last full mesh from overhead, accepting half of four samples per footprint cell. */
    private static boolean[][] footprint(RigidGlb.Data model, float[] bounds, float span) {
        int side = 256;
        BitSet covered = new BitSet(side * side);
        float x = (bounds[0] + bounds[3]) * .5f, y = (bounds[1] + bounds[4]) * .5f;
        GeneratedMesh.PartConsumer measure = (material, vertices, indices, frame, normals, mirror) -> {
            float cutoff = model.alphaTests.getOrDefault(material, 0f) * 255;
            var finish = model.surfaces.get(material);
            var mask = cutoff > 0 ? GpuMaterialMaps.board(finish.board()) : null;
            File opacity = mask == null ? null : mask.opacity();
            var pixels = mask == null ? null : MaterialPixels.read(opacity != null ? opacity : mask.albedo(), 0);
            int channel = opacity == null ? GodotMaterial.ALPHA : GodotMaterial.RED;
            var point = new Vector3();
            // Each part may share its vertex buffer with other materials, so transform only this triangle's UVs.
            var projected = new float[12];
            for (int first = 0; first < indices.length; first += 3) {
                for (int k = 0; k < 3; k++) {
                    int v = Short.toUnsignedInt(indices[first + k]) * RigidGlb.STRIDE;
                    point.set(vertices[v], vertices[v + 1], vertices[v + 2]).mul(frame);
                    projected[4 * k] = ((point.x - x) / span + .5f) * side;
                    projected[4 * k + 1] = (.5f - (point.y - y) / span) * side;
                    projected[4 * k + 2] = vertices[v + 10];
                    projected[4 * k + 3] = vertices[v + 11];
                }
                if (finish.card() != null) { finish.card().apply(projected, 2, projected.length, 4); }
                TreeSamples.triangle(side, projected[0], projected[1], projected[4], projected[5], projected[8],
                      projected[9], (sample, u, v, w) -> {
                          if (pixels != null) {
                              float s = u * projected[2] + v * projected[6] + w * projected[10];
                              float t = u * projected[3] + v * projected[7] + w * projected[11];
                              int at = TreeSamples.coordinate(t, pixels.height()) * pixels.width()
                                    + TreeSamples.coordinate(s, pixels.width());
                              if (pixels.value(at, channel) <= cutoff) { return; }
                          }
                          covered.set(sample);
                      });
            }
        };
        var identity = new Matrix4();
        for (var node : model.nodes) { GeneratedMesh.visit(model, node, identity, measure); }
        var mask = new boolean[side / 2][side / 2];
        for (int row = 0; row < mask.length; row++) {
            for (int col = 0; col < mask.length; col++) {
                int top = (row * side + col) * 2;
                int count = 0;
                for (int i = 0; i < 4; i++) {
                    if (covered.get(top + i / 2 * side + i % 2)) { count++; }
                }
                mask[row][col] = count >= 2;
            }
        }
        return mask;
    }

    private static boolean[][] filter(boolean[][] source, int radius, boolean dilate) {
        int size = source.length;
        boolean[][] result = new boolean[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean value = !dilate;
                search: for (int dy = -radius; dy <= radius; dy++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        boolean pixel = source[Math.clamp(y + dy, 0, size - 1)][Math.clamp(x + dx, 0, size - 1)];
                        if (pixel == dilate) { value = dilate; break search; }
                    }
                }
                result[y][x] = value;
            }
        }
        return result;
    }
}
