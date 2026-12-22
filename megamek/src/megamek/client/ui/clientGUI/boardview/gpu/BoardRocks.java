/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.megamek.render.math.Vector3;

/** Closed terrain rocks for rough ground, rims, slopes and cliffs, with shared geology selection. */
final class BoardRocks {
    static final int BLOCKS = 8;
    static final int BOULDERS = 8;
    static final int OUTCROPS = 8;
    /** Rough cover without gravity: bedrock rising from the ground instead of loose boulders (see BoardScene.Tile.lunar). */
    static final String OUTCROP = "rough-outcrop";
    /** Each rock's kit name, built once: relief and scatter look a rock up for every one they place. */
    private static final String[] BLOCK_NAMES = names("block-", BLOCKS), BOULDER_NAMES = names("boulder-", BOULDERS);
    private static final String[] WORN_NAMES = names("worn-", BOULDERS);
    private static final BoardKit<Map<String, List<BoardShape>>> ROCKS = new BoardKit<>(BoardRocks::loadRocks);

    private BoardRocks() { }

    /** Publish complete immutable geometry; terrain workers never observe a partially reloaded kit. */
    static void reload() { ROCKS.reload(); }

    /** One geology rule for rough, rim, slope, cliff and scattered rocks. */
    static BoardShape rock(BoardScene.Surface surface, int variant, TerrainLod detail) {
        return rock(blocks(surface), variant, detail);
    }

    static boolean blocks(BoardScene.Surface surface) {
        return switch (surface) {
            case SAND, DESERT, MARS, VOLCANO, CONCRETE -> true;
            default -> false;
        };
    }

    static BoardShape rock(boolean block, int variant) {
        return rock(block, variant, TerrainLod.FULL);
    }

    static BoardShape rock(boolean block, int variant, TerrainLod detail) {
        // Each sampling tier takes the next rock level: a block is a few pixels wide where MEDIUM begins.
        int level = Math.min(2, detail.ordinal());
        return ROCKS.get().get(name(block, variant)).get(level);
    }

    /** Only the larger, water-worn rocks need the rounded close-up silhouette. */
    static BoardShape riverRock(int variant, TerrainLod detail, float width) {
        if (detail != TerrainLod.FULL || width < BoardRelief.metres(1.15f)) { return rock(false, variant, detail); }
        return ROCKS.get().get(WORN_NAMES[Math.floorMod(variant, BOULDERS)]).getFirst();
    }

    static String name(boolean block, int variant) {
        return block ? BLOCK_NAMES[Math.floorMod(variant, BLOCKS)] : BOULDER_NAMES[Math.floorMod(variant, BOULDERS)];
    }

    private static String[] names(String prefix, int count) {
        String[] names = new String[count];
        for (int variant = 0; variant < count; variant++) { names[variant] = prefix + variant; }
        return names;
    }

    /** A bedrock formation, at the same rock level per sampling tier as the other rocks. */
    static BoardShape outcrop(int variant, TerrainLod detail) {
        return ROCKS.get().get("outcrop-" + Math.floorMod(variant, OUTCROPS)).get(Math.min(2, detail.ordinal()));
    }

    private static Map<String, List<BoardShape>> loadRocks() {
        Map<String, List<BoardShape>> rocks = new HashMap<>();
        for (int variant = 0; variant < BLOCKS; variant++) { load(rocks, name(true, variant)); }
        for (int variant = 0; variant < BOULDERS; variant++) {
            String key = BOULDER_NAMES[variant];
            load(rocks, key);
            rocks.put(WORN_NAMES[variant], List.of(worn(rocks.get(key).getFirst())));
        }
        for (int variant = 0; variant < OUTCROPS; variant++) { load(rocks, "outcrop-" + variant); }
        return Map.copyOf(rocks);
    }

    /** One Loop subdivision pass on the closed kit before placement. Each face contributes its opposite
     * corner to the new edge point. Preserve the full relief so the crown still breaks the current. */
    private static BoardShape worn(BoardShape source) {
        var solid = source.solid();
        var points = solid.points();
        var indices = solid.indices();
        var vertices = new Vector3[points.length];
        int[] degree = new int[points.length];
        var mid = new Vector3[indices.length];
        Map<Long, Vector3> edges = new HashMap<>();
        for (int i = 0; i < points.length; i++) { vertices[i] = new Vector3(); }
        for (int i = 0; i < indices.length; i += 3) {
            for (int j = 0; j < 3; j++) {
                int a = indices[i + j], b = indices[i + (j + 1) % 3], c = indices[i + (j + 2) % 3];
                vertices[a].add(points[b]);
                degree[a]++;
                long edge = (long) Math.min(a, b) << 32 | Math.max(a, b);
                mid[i + j] = edges.computeIfAbsent(edge, key -> points[a].cpy().add(points[b]).scl(.375f))
                      .mulAdd(points[c], .125f);
            }
        }
        for (int i = 0; i < vertices.length; i++) {
            float weight = degree[i] == 3 ? .5625f : .375f;
            vertices[i].scl(weight / degree[i]).mulAdd(points[i], 1 - weight);
        }
        var all = new ArrayList<>(edges.values());
        all.addAll(List.of(vertices));
        float bottom = Float.POSITIVE_INFINITY, top = Float.NEGATIVE_INFINITY, radius = 0, span = 0;
        for (var p : all) {
            bottom = Math.min(bottom, p.z);
            top = Math.max(top, p.z);
            radius = Math.max(radius, (float) Math.hypot(p.x, p.y));
            span = Math.max(span, Math.max(Math.abs(p.x), Math.abs(p.y)));
        }
        float scale = Math.min(solid.radius(1, 1) / radius, .5f / span);
        for (var p : all) {
            p.x *= scale;
            p.y *= scale;
            p.z = (p.z - bottom) * source.height() / (top - bottom);
        }
        var result = new ArrayList<BoardShape.Polygon>(source.polygons().size() * 4);
        for (int i = 0; i < indices.length; i += 3) {
            var face = source.polygons().get(i / 3);
            for (int j = 0; j < 3; j++) {
                result.add(facet(face, vertices[indices[i + j]], mid[i + j], mid[i + (j + 2) % 3]));
            }
            result.add(facet(face, mid[i], mid[i + 1], mid[i + 2]));
        }
        return new BoardShape(List.copyOf(result), source.height()).indexedStone();
    }

    private static BoardShape.Polygon facet(BoardShape.Polygon face, Vector3 a, Vector3 b, Vector3 c) {
        Vector3 normal = b.cpy().sub(a).crs(c.cpy().sub(a)).nor();
        return new BoardShape.Polygon(new Vector3[] { a, b, c }, normal, face.color(), face.material());
    }

    private static void load(Map<String, List<BoardShape>> rocks, String shape) {
        Map<String, BoardShape> levels = BoardShape.loadKit("rocks/" + shape);
        for (String node : levels.keySet()) {
            if (!node.matches(shape + "-lod[0-2]")) {
                throw new IllegalArgumentException("Unexpected mesh in rock " + shape + ": " + node);
            }
        }
        rocks.put(shape, MeshLod.load(shape, 3, levels::get).stream().map(BoardShape::indexedStone).toList());
    }
}
