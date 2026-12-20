/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.List;

import org.megamek.render.FloatArray;
import org.megamek.render.math.Vector3;

/** Plant marsh reeds on a chunk's finished terrain and set the crop and reed density transitions. */
final class GpuBiomeVegetation {
    private GpuBiomeVegetation() { }

    static final String SEDGE = "vegetation/marsh-sedge";
    record ReedFinish(float[] surface, float[] glow) { }

    /** Use the map means for the composited sedge cutout. Its glow includes the tinted emission map. */
    static ReedFinish reedFinish() {
        var material = GpuMaterialMaps.board(SEDGE);
        var emission = GpuMaterialMaps.emission(material);
        float[] glow = emission.glow().clone();
        if (emission.map() != null) {
            float[] mean = GpuMaterialMaps.meanColor(emission.map());
            for (int channel = 0; channel < 3; channel++) { glow[channel] += emission.tint()[channel] * mean[channel]; }
        }
        return new ReedFinish(GpuMaterialMaps.meanSurface(material), glow);
    }

    static final float[] DENSITY = { 1, .35f, .08f };
    // Cumulative reed coverage: fine plants replace medium plants, which replace the distant stems. The same intervals
    // drive conservative CPU submission and the per-root GPU cross-fade.
    private static final float START0 = 240, START1 = 64, START2 = 12, FULL0 = 480, FULL1 = 128, FULL2 = 36;
    static final float[] START_PIXELS = { START0, START1, START2 }, FULL_PIXELS = { FULL0, FULL1, FULL2 };
    // The standalone SPIR-V compiler inlines this string without loading the game or its graphics libraries.
    static final String REED_DEFINES = "#define REED_START0 " + START0 + "\n#define REED_START1 " + START1
          + "\n#define REED_START2 " + START2 + "\n#define REED_FULL0 " + FULL0 + "\n#define REED_FULL1 " + FULL1
          + "\n#define REED_FULL2 " + FULL2 + "\n";
    static final int STRIDE = 4;
    /** A crop plant's mean height in levels, to its tip, wheat and maize alike. */
    static final float CROP_HEIGHT = .9f;
    // Obstacle clearance in metres: the tallest reed or crop with its sway.
    private static final float PLANT_HEIGHT = 2;
    /** Metres a maize plant's leaves reach across its row, which clears its parcel's headland, roads and obstacles. */
    static final float ROW_HALF_WIDTH = 1.44f;
    /** Metres between maize plants along a planted row. */
    static final float CROP_SPACING = 1.25f;
    /** Metres a wheat stalk's ear reaches from its root. */
    static final float STALK_REACH = .3f;
    /**
     * Projected pixels per hex, wheat's then maize's: every plant of a field stands above its keep; below, fewer stand
     * as they shrink, each survivor widening by as much (terrain-crops.glsl).
     */
    static final float[] CROP_KEEP = { 550, 160 };
    /**
     * Projected pixels per hex over which a field's plants fade into the ground's crop colour: they stand on medium and
     * full terrain detail (BoardPlants), which a chunk keeps down to TerrainLod's 24, and on a late level's coarse.
     */
    static final float[] CROP_FADE = { 24, 40 };

    /**
     * The share of a crop's plants by rank that stands at this projected size under these switches, as terrain-crops.glsl
     * draws them.
     */
    static float cropDensity(BoardFields.Crop crop, float pixels, BoardSwitches switches) {
        // Plants stand on the detail levels the detail scale takes at larger hexes (TerrainLod.select): they fade there.
        float fade = Math.clamp((pixels / switches.get(BoardSwitch.DETAIL_SCALE) - CROP_FADE[0])
              / (CROP_FADE[1] - CROP_FADE[0]), 0, 1);
        return switches.get(BoardSwitch.CROP_SHARE) * Math.clamp(pixels / CROP_KEEP[crop.ordinal()], .001f, 1)
              * fade * fade * (3 - 2 * fade);
    }

    /** Plant a marsh hex's reeds up to the share of the lattice its chunk's detail draws, as (x, y, z, seed). */
    static FloatArray plantReeds(BoardScene scene, BoardScene.Tile tile, BoardTacticalGeometry.Surface surface, float density,
          BoardDecals.Opacity paint) {
        var patch = new Patch(scene, tile, surface, paint);
        patch.prepare(scene, tile, density);
        patch.roots.shrink();
        return patch.roots;
    }

    /** CPU-only reed roots are also useful for verifying ground contact and pool/road exclusion. */
    static final class Patch {
        // Obstacle clearance in metres: a reed clump's reach.
        private static final float REED_RADIUS = .3f;
        // The reed lattice's fixed direction, 20 degrees from the x axis.
        private static final float REED_X = .9396926f, REED_Y = .3420201f;
        final BoardVegetation.Key key;
        final List<BoardSurface.Face> ground;
        final Support support, water;
        final BoardScene.Biome kind;
        final boolean uniform;
        final float levelZ;
        final FloatArray roots = new FloatArray();
        final List<BoardRoad> roads;
        // The paint on this hex's ground, or null: no plant grows through it.
        final BoardDecals.Opacity paint;
        // Structures, objects, piers and low decks, which no plant grows through (as blades: GroundCoverPlan); null: none.
        final BoardObstacles obstacles;
        private final Vector3 root = new Vector3();
        final float across, along;
        // The reed lattice: its index ranges and the next root to consider.
        final int minX, minY, maxX, maxY;
        int x, y;
        int tier = 2;
        float prepared;

        Patch(BoardScene scene, BoardScene.Tile tile, BoardTacticalGeometry.Surface surface, BoardDecals.Opacity paint) {
            this.paint = paint;
            key = BoardVegetation.key(scene, tile);
            ground = support(tile, surface);
            kind = BoardBiome.plantKind(scene, tile);
            support = new Support(ground);
            water = tile.liquid().present() ? new Support(surface.water()) : null;
            levelZ = BoardGeometry.groundZ(tile);
            uniform = key.sites().stream().allMatch(site -> site != null && site.biome() == kind
                  && site.elevation() == tile.elevation());
            roads = BoardRoad.nearbyRoads(scene, tile);
            var nearby = new BoardObstacles(scene, tile, true);
            obstacles = nearby.isEmpty() ? null : nearby;
            across = BoardBiome.ROW_METRES;
            along = 1.15f;
            float cx = BoardGeometry.centerX(tile.coords()) / BoardRelief.metres(1);
            float cy = BoardGeometry.centerY(tile.coords()) / BoardRelief.metres(1);
            float u = cx * REED_X + cy * REED_Y;
            float v = -cx * REED_Y + cy * REED_X;
            minX = (int) Math.floor((u - 21) / across);
            maxX = (int) Math.ceil((u + 21) / across);
            x = minX;
            minY = (int) Math.floor((v - 21) / along);
            y = minY;
            maxY = (int) Math.ceil((v + 21) / along);
        }

        /** Roots up to this share of the reed lattice, extending an earlier call's distant subset without moving it. */
        void prepare(BoardScene scene, BoardScene.Tile tile, float density) {
            float metre = BoardRelief.metres(1);
            // The distant subset first: a chunk at coarser terrain detail plants only the tiers it can draw, and a
            // finer replacement extends the same lattice.
            while (prepared < density) {
                if (y > maxY) {
                    prepared = DENSITY[tier--];
                    x = minX; y = minY;
                    continue;
                }
                int ix = x++, iy = y;
                if (x > maxX) { x = minX; y++; }
                // Thin the same world-space lattice at every LOD, independently of wetland coverage and plant height.
                // Reject before sampling support geometry, so omitted roots also avoid preparation and buffer cost.
                if (BoardRelief.hash(ix + 379, iy - 827) >= .46f) { continue; }
                float seed = BoardRelief.hash(ix, iy);
                if (seed >= DENSITY[tier] || (tier < 2 && seed < DENSITY[tier + 1])) { continue; }
                float u = (ix + (BoardRelief.hash(ix + 37, iy) - .5f) * .7f) * across;
                float v = (iy + (BoardRelief.hash(ix, iy + 17) - .5f) * .55f) * along;
                float px = (u * REED_X - v * REED_Y) * metre;
                float py = (u * REED_Y + v * REED_X) * metre;
                if (BoardGeometry.tile(scene, px, py) != tile) { continue; }
                // Water's tactical top includes the water plane. Roots instead follow the actual bank/bar mesh.
                float z = support.height(px, py);
                if (!Float.isFinite(z)) { continue; }
                // An interior plateau has unit coverage. Boundary and sloping samples still use the shared field.
                float cover = uniform && Math.abs(z - levelZ) <= .15f * metre ? 1
                      : BoardBiome.coverage(scene, kind, px, py, z);
                if (paint != null && cover > 0) { cover *= 1 - paint.at(px, py); }
                if (seed > .88f * BoardRelief.smooth(cover)) { continue; }
                if (water != null) {
                    if (z <= water.height(px, py) + .015f * metre) { continue; }
                }
                if (BoardRoad.distance(roads, px, py) < BoardRoad.SHOULDER + 1) { continue; }
                if (obstructed(px, py, z, REED_RADIUS * metre)) { continue; }
                float wet = BoardBiome.wetness(px / metre, py / metre);
                if (wet < .48f || wet > .80f) { continue; }
                roots.add(px, py, z - .018f * metre, seed);
            }
        }

        /** Whether a plant rooted at (x, y, z), {@code radius} wide and {@link #PLANT_HEIGHT} tall, meets an obstacle. */
        private boolean obstructed(float x, float y, float z, float radius) {
            return obstacles != null && obstacles.obstructs(root.set(x, y, z), radius, PLANT_HEIGHT * BoardRelief.metres(1));
        }
    }

    /**
     * Small CPU index of the published triangles, not a second height field. No per-root whole-mesh scan: a grid of
     * about two faces per cell, each cell's faces stored with the bounds their own height test rejects by. A rim's
     * contour asks it some sixty times per blade, so a query reads no settings and touches only the faces it might hit.
     */
    static final class Support {
        private final int side;
        private final float minX, minY, scaleX, scaleY, tolerance;
        /** Cell {@code c}'s entries are {@code start[c]} up to {@code start[c + 1]}, in the faces' order. */
        private final int[] start;
        private final List<BoardSurface.Face> entries;
        /** Each entry's face bounds widened by the tolerance: left, right, bottom, top. */
        private final float[] bounds;

        Support(List<BoardSurface.Face> faces) {
            float left = Float.POSITIVE_INFINITY, bottom = left, right = Float.NEGATIVE_INFINITY, top = right;
            for (var face : faces) {
                left = Math.min(left, Math.min(face.a().x, Math.min(face.b().x, face.c().x)));
                bottom = Math.min(bottom, Math.min(face.a().y, Math.min(face.b().y, face.c().y)));
                right = Math.max(right, Math.max(face.a().x, Math.max(face.b().x, face.c().x)));
                top = Math.max(top, Math.max(face.a().y, Math.max(face.b().y, face.c().y)));
            }
            minX = left; minY = bottom;
            side = Math.clamp((int) Math.ceil(Math.sqrt(faces.size() / 2.0)), 8, 64);
            scaleX = side / Math.max(right - left, .001f); scaleY = side / Math.max(top - bottom, .001f);
            tolerance = .001f * BoardGeometry.hexScale();
            float[] box = new float[faces.size() * 4];
            start = new int[side * side + 1];
            for (int i = 0; i < faces.size(); i++) {
                var face = faces.get(i);
                // As BoardSurface.Face.height bounds its test, so a skipped face is one it would reject.
                box[4 * i] = Math.min(face.a().x, Math.min(face.b().x, face.c().x)) - tolerance;
                box[4 * i + 1] = Math.max(face.a().x, Math.max(face.b().x, face.c().x)) + tolerance;
                box[4 * i + 2] = Math.min(face.a().y, Math.min(face.b().y, face.c().y)) - tolerance;
                box[4 * i + 3] = Math.max(face.a().y, Math.max(face.b().y, face.c().y)) + tolerance;
                for (int y = row(box[4 * i + 2]); y <= row(box[4 * i + 3]); y++) {
                    for (int x = column(box[4 * i]); x <= column(box[4 * i + 1]); x++) { start[y * side + x + 1]++; }
                }
            }
            for (int cell = 0; cell < side * side; cell++) { start[cell + 1] += start[cell]; }
            entries = Arrays.asList(new BoardSurface.Face[start[side * side]]);
            bounds = new float[entries.size() * 4];
            int[] next = Arrays.copyOf(start, side * side);
            for (int i = 0; i < faces.size(); i++) {
                for (int y = row(box[4 * i + 2]); y <= row(box[4 * i + 3]); y++) {
                    for (int x = column(box[4 * i]); x <= column(box[4 * i + 1]); x++) {
                        int entry = next[y * side + x]++;
                        entries.set(entry, faces.get(i));
                        System.arraycopy(box, 4 * i, bounds, 4 * entry, 4);
                    }
                }
            }
        }

        private int column(float x) { return Math.clamp((int) ((x - minX) * scaleX), 0, side - 1); }
        private int row(float y) { return Math.clamp((int) ((y - minY) * scaleY), 0, side - 1); }
        private int cell(float x, float y) { return row(y) * side + column(x); }

        float height(float x, float y) {
            int cell = cell(x, y);
            return BoardSurface.sampleHeight(entries, start[cell], start[cell + 1], x, y);
        }

        /** The highest indexed face holding (x, y), or null where none does. */
        BoardSurface.Face face(float x, float y) {
            int entry = highest(x, y);
            return entry < 0 ? null : entries.get(entry);
        }

        /** {@link #face}'s height at (x, y), or NaN where no face holds it. */
        float top(float x, float y) {
            int entry = highest(x, y);
            return entry < 0 ? Float.NaN : entries.get(entry).height(x, y, tolerance);
        }

        private int highest(float x, float y) {
            int cell = cell(x, y), highest = -1;
            float top = Float.NEGATIVE_INFINITY;
            for (int entry = start[cell]; entry < start[cell + 1]; entry++) {
                int b = 4 * entry;
                if (x < bounds[b] || x > bounds[b + 1] || y < bounds[b + 2] || y > bounds[b + 3]) { continue; }
                float height = entries.get(entry).height(x, y, tolerance);
                if (height > top) { top = height; highest = entry; }
            }
            return highest;
        }
    }

    private static List<BoardSurface.Face> support(BoardScene.Tile tile, BoardTacticalGeometry.Surface surface) {
        return tile.liquid().present() ? surface.faces().stream().filter(face -> face.finish() == BoardSurface.Finish.TOP
              || face.finish() == BoardSurface.Finish.SHORE || face.finish() == BoardSurface.Finish.BED).toList() : surface.top();
    }

    /** Each root cross-fades on the GPU. A chunk's projected range only selects contributing templates. */
    static boolean contributes(int lod, float nearPixels, float farPixels) {
        return nearPixels > START_PIXELS[lod] && (lod == 0 || farPixels < FULL_PIXELS[lod - 1]);
    }
}
