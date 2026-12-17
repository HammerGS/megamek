/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;

/**
 * Sculpted faces split at the drawn water triangles, so absorption cannot escape onto an exposed bank or cliff. An
 * instance holds the drawn water triangles that can cover a hex's faces, in the order they are applied, binned on a
 * grid so a face tests the few triangles near it rather than every triangle of up to seven water hexes. The pieces
 * keep the terrain's vertex encoding (TerrainSculpt.sculptVertex).
 */
final class GpuWaterCover {
    private final List<WaterTop> tops;
    private final float minX, minY, cell;
    private final int columns, rows;
    private final int[][] cells;
    private final int[] seen;
    private int[] candidates = new int[64];
    private int stamp;

    private GpuWaterCover(List<WaterTop> tops) {
        this.tops = tops;
        float left = Float.POSITIVE_INFINITY, bottom = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY, top = Float.NEGATIVE_INFINITY;
        for (WaterTop water : tops) {
            left = Math.min(left, water.minX());
            bottom = Math.min(bottom, water.minY());
            right = Math.max(right, water.maxX());
            top = Math.max(top, water.maxY());
        }
        // Water triangles span a fraction of a hex; cells of a sixth of a hex width hold a few of them each.
        cell = BoardGeometry.width() / 6;
        minX = left;
        minY = bottom;
        columns = tops.isEmpty() ? 0 : (int) ((right - left) / cell) + 1;
        rows = tops.isEmpty() ? 0 : (int) ((top - bottom) / cell) + 1;
        cells = new int[columns * rows][];
        seen = new int[tops.size()];
        int[] counts = new int[cells.length];
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < tops.size(); i++) {
                WaterTop water = tops.get(i);
                for (int r = row(water.minY()); r <= row(water.maxY()); r++) {
                    for (int c = column(water.minX()); c <= column(water.maxX()); c++) {
                        if (pass == 0) { counts[r * columns + c]++; } else { cells[r * columns + c][counts[r * columns + c]++] = i; }
                    }
                }
            }
            if (pass == 0) {
                for (int i = 0; i < cells.length; i++) { cells[i] = new int[counts[i]]; }
                Arrays.fill(counts, 0);
            }
        }
    }

    private int column(float x) { return Math.clamp((int) ((x - minX) / cell), 0, columns - 1); }

    private int row(float y) { return Math.clamp((int) ((y - minY) / cell), 0, rows - 1); }

    /** The triangles whose bounds meet a face's, below a ceiling elevation, in application order. */
    private int collect(float faceMinX, float faceMaxX, float faceMinY, float faceMaxY, float faceMinZ, int ceiling) {
        if (tops.isEmpty() || faceMaxX < minX || faceMaxY < minY
              || faceMinX > minX + columns * cell || faceMinY > minY + rows * cell) { return 0; }
        stamp++;
        int count = 0;
        int lastRow = row(faceMaxY), lastColumn = column(faceMaxX);
        for (int r = row(faceMinY); r <= lastRow; r++) {
            for (int c = column(faceMinX); c <= lastColumn; c++) {
                for (int index : cells[r * columns + c]) {
                    if (seen[index] == stamp) { continue; }
                    seen[index] = stamp;
                    WaterTop water = tops.get(index);
                    if (water.water().tile.elevation() >= ceiling
                          || !water.reaches(faceMinX, faceMaxX, faceMinY, faceMaxY, faceMinZ)) { continue; }
                    if (count == candidates.length) { candidates = Arrays.copyOf(candidates, count * 2); }
                    candidates[count++] = index;
                }
            }
        }
        Arrays.sort(candidates, 0, count);
        return count;
    }

    private WaterTop candidate(int i) { return tops.get(candidates[i]); }

    /** {@link #collect(float, float, float, float, float, int)} for a face's bounds. */
    private int collect(BoardSurface.Face face, int ceiling) {
        return collect(Math.min(face.a().x, Math.min(face.b().x, face.c().x)),
              Math.max(face.a().x, Math.max(face.b().x, face.c().x)),
              Math.min(face.a().y, Math.min(face.b().y, face.c().y)),
              Math.max(face.a().y, Math.max(face.b().y, face.c().y)),
              Math.min(face.a().z, Math.min(face.b().z, face.c().z)), ceiling);
    }

    /**
     * Whether every water that reaches {@code face} ({@code corners}, its vertices) is level at {@code own}'s water
     * height and marks ground as {@code own}'s does (its palette, shallow or not): every piece a cut along these waters
     * would make of the face takes that one reference.
     */
    boolean oneLevel(BoardSurface.Face face, List<TerrainVertex> corners, BoardSurface own) {
        float level = BoardGeometry.waterZ(own.tile);
        int count = collect(face, Integer.MAX_VALUE);
        for (int i = 0; i < count; i++) {
            WaterTop water = candidate(i);
            if (water.misses(corners)) { continue; }
            BoardScene.Tile tile = water.water().tile;
            boolean same = water.nx() == 0 && water.ny() == 0 && water.top().a().z == level
                  && WaterField.palette(tile.liquid()) == WaterField.palette(own.tile.liquid())
                  && (tile.waterDepth() == 0) == (own.tile.waterDepth() == 0);
            if (!same) { return false; }
        }
        return true;
    }

    /** The open water whose drawn triangles clip a sculpted face: its own hex's, or the one past its land edge. */
    static BoardSurface clippingWater(BoardSurface surface, BoardSurface.Face face, BoardScene scene,
          Map<Coords, BoardSurface> surfaces) {
        if (TerrainShore.openWater(surface.tile) != null) { return surface; }
        if (face.landEdge() < 0) { return null; }
        BoardScene.Tile adjacent = TerrainShore.openWater(scene.neighbor(surface.tile,
              BoardGeometry.edgeDirection(face.landEdge())));
        return adjacent == null ? null
              : surfaces.computeIfAbsent(adjacent.coords(), key -> new BoardSurface(scene, adjacent));
    }

    /** One convex patch of drawn water and its clipping planes. Sloping patches remain individual triangles. */
    private record WaterTop(BoardSurface water, BoardSurface.Face top, List<Vector3> outline, float minX, float maxX, float minY, float maxY,
          float maxZ, float nx, float ny, float nz, float[] edges) {
        /** World units of slack for float rounding before a piece beyond a clipping plane is left unclipped. */
        private static final float MARGIN = .01f;

        /** Whether a face's bounds can meet this triangle's; a face wholly above its surface stays dry. */
        boolean reaches(float faceMinX, float faceMaxX, float faceMinY, float faceMaxY, float faceMinZ) {
            return faceMaxX >= minX && faceMinX <= maxX && faceMaxY >= minY && faceMinY <= maxY && faceMinZ < maxZ;
        }

        /**
         * Whether every vertex of a piece lies beyond one of the clipping planes by more than rounding. The
         * clips only ever cut a piece, so each crossing they create lies between two of its vertices and is beyond
         * that plane too: the clip at that plane would keep nothing, and the piece would be handed back whole.
         */
        boolean misses(List<TerrainVertex> polygon) {
            for (int plane = 0; plane <= outline.size(); plane++) {
                boolean edge = plane < outline.size();
                Vector3 origin = edge ? outline.get(plane) : top.a();
                float planeX = edge ? edges[plane * 2] : nx, planeY = edge ? edges[plane * 2 + 1] : ny;
                float planeZ = edge ? 0 : nz;
                boolean beyond = true;
                for (int i = 0; i < polygon.size() && beyond; i++) {
                    beyond = planeDistance(polygon.get(i).position, origin, planeX, planeY, planeZ) > MARGIN;
                }
                if (beyond) { return true; }
            }
            return false;
        }
    }

    static GpuWaterCover coveringWaters(BoardScene scene, BoardSurface own, Map<Coords, BoardSurface> surfaces) {
        List<WaterTop> joined = new ArrayList<>();
        waterTops(own, joined);
        // Rocks and cliff corners can project across a mouth into the next water hex.
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile next = TerrainShore.openWater(scene.neighbor(own.tile, direction));
            if (next != null) {
                waterTops(surfaces.computeIfAbsent(next.coords(), key -> new BoardSurface(scene, next)), joined);
            }
        }
        return new GpuWaterCover(joined);
    }

    private static GpuWaterCover waterTops(List<BoardSurface> waters) {
        List<WaterTop> result = new ArrayList<>();
        for (BoardSurface water : waters) { waterTops(water, result); }
        return new GpuWaterCover(result);
    }

    private record Edge(Vector3 from, Vector3 to) { }

    /** Merge adjacent level triangles before deriving their clipping planes. The edge index lives only for this build. */
    private static void waterTops(BoardSurface water, List<WaterTop> result) {
        var flat = new LinkedHashSet<List<Vector3>>();
        Map<Edge, List<Vector3>> edges = new HashMap<>();
        for (BoardSurface.Face top : water.waterFaces) {
            if (top.a().z == top.b().z && top.a().z == top.c().z) {
                if (turn(top.a(), top.b(), top.c()) <= 0) { continue; }
                List<Vector3> polygon = List.of(top.a(), top.b(), top.c());
                // Internal diagonals of a level pool do not change coverage or optics. Remove them only where
                // joining two pieces is convex; concave banks, holes and descending water retain their boundaries.
                boolean merged;
                do {
                    merged = false;
                    // Try neighbours in edge order, once per shared run. The first convex join starts a new search.
                    List<Vector3> previous = null;
                    for (int i = 0; i < polygon.size(); i++) {
                        var neighbour = edges.get(new Edge(polygon.get((i + 1) % polygon.size()), polygon.get(i)));
                        if (neighbour == null || neighbour == previous) { continue; }
                        previous = neighbour;
                        var joined = join(neighbour, polygon);
                        if (joined == null) { continue; }
                        flat.remove(neighbour);
                        for (int j = 0; j < neighbour.size(); j++) {
                            edges.remove(new Edge(neighbour.get(j), neighbour.get((j + 1) % neighbour.size())));
                        }
                        polygon = joined;
                        merged = true;
                        break;
                    }
                } while (merged);
                for (int i = 0; i < polygon.size(); i++) {
                    edges.put(new Edge(polygon.get(i), polygon.get((i + 1) % polygon.size())), polygon);
                }
                flat.add(polygon);
            } else { waterTop(water, top, List.of(top.a(), top.b(), top.c()), result); }
        }
        for (var polygon : flat) {
            polygon = new ArrayList<>(polygon);
            for (int i = 0; polygon.size() > 3 && i < polygon.size();) {
                if (turn(polygon.get((i + polygon.size() - 1) % polygon.size()), polygon.get(i),
                      polygon.get((i + 1) % polygon.size())) == 0) { polygon.remove(i); i = 0; }
                else { i++; }
            }
            waterTop(water, new BoardSurface.Face(polygon.get(0), polygon.get(1), polygon.get(2), BoardSurface.Finish.TOP),
                  polygon, result);
        }
    }

    /** Join across an exact, oppositely wound edge, without moving any vertex or filling a concavity. */
    private static List<Vector3> join(List<Vector3> a, List<Vector3> b) {
        if (a.getFirst().z != b.getFirst().z) { return null; }
        for (int i = 0; i < a.size(); i++) {
            // Each outline visits a vertex once. Only its preceding edge can be the reverse of this one.
            int next = b.indexOf(a.get(i));
            if (next < 0) { continue; }
            int j = next == 0 ? b.size() - 1 : next - 1;
            if (!a.get((i + 1) % a.size()).equals(b.get(j))) { continue; }
            var joined = new ArrayList<Vector3>(a.size() + b.size() - 2);
            for (int k = 0; k < a.size(); k++) { joined.add(a.get((i + 1 + k) % a.size())); }
            for (int k = 0; k < b.size() - 2; k++) { joined.add(b.get((j + 2 + k) % b.size())); }
            // A shared edge can be a chain of collinear segments. Cancel its exact out-and-back trace.
            for (int k = 0; joined.size() >= 3 && k < joined.size();) {
                if (joined.get((k + joined.size() - 1) % joined.size()).equals(joined.get((k + 1) % joined.size()))) {
                    joined.remove(k);
                    joined.remove(k % joined.size());
                    k = 0;
                } else { k++; }
            }
            if (joined.size() < 3) { return null; }
            for (int k = 0; k < joined.size(); k++) {
                var p = joined.get(k); var q = joined.get((k + 1) % joined.size());
                var r = joined.get((k + 2) % joined.size());
                if (turn(p, q, r) < 0) { return null; }
            }
            // Reject concavities first. Check the surviving short outlines for repeats without building a set.
            for (int k = 0; k < joined.size(); k++) {
                if (joined.indexOf(joined.get(k)) != k) { return null; }
            }
            return joined;
        }
        return null;
    }

    private static double turn(Vector3 p, Vector3 q, Vector3 r) {
        return (double) (q.x - p.x) * (r.y - q.y) - (double) (q.y - p.y) * (r.x - q.x);
    }

    private static void waterTop(BoardSurface water, BoardSurface.Face top, List<Vector3> outline, List<WaterTop> result) {
        Vector3 a = top.a(), b = top.b(), c = top.c();
        float abx = b.x - a.x, aby = b.y - a.y, abz = b.z - a.z, acx = c.x - a.x, acy = c.y - a.y, acz = c.z - a.z;
        float nx = aby * acz - abz * acy, ny = abz * acx - abx * acz, nz = abx * acy - aby * acx;
        float length = nx * nx + ny * ny + nz * nz;
        if (length != 0 && length != 1) {
            float scale = 1f / (float) Math.sqrt(length);
            nx *= scale;
            ny *= scale;
            nz *= scale;
        }
        if (nz <= .00001f) { return; }
        float[] edges = new float[outline.size() * 2];
        float minX = Float.POSITIVE_INFINITY, minY = minX, maxX = Float.NEGATIVE_INFINITY, maxY = maxX;
        for (int edge = 0; edge < outline.size(); edge++) {
            Vector3 from = outline.get(edge), to = outline.get((edge + 1) % outline.size());
            minX = Math.min(minX, from.x); maxX = Math.max(maxX, from.x);
            minY = Math.min(minY, from.y); maxY = Math.max(maxY, from.y);
            float ex = to.y - from.y, ey = from.x - to.x, span = ex * ex + ey * ey;
            if (span != 0 && span != 1) {
                float scale = 1f / (float) Math.sqrt(span);
                ex *= scale;
                ey *= scale;
            }
            edges[edge * 2] = ex;
            edges[edge * 2 + 1] = ey;
        }
        result.add(new WaterTop(water, top, outline, minX, maxX, minY, maxY, Math.max(a.z, Math.max(b.z, c.z)),
              nx, ny, nz, edges));
    }

    /** Split at the drawn water triangles, so absorption cannot escape onto an exposed bank or cliff. */
    static void coveredFace(MeshPartBuilder mesh, BoardSurface surface, BoardSurface.Face face,
          List<BoardSurface> waters) {
        coveredFace(() -> mesh, surface, face, waterTops(waters), new GpuTessellation.Written());
    }

    static void coveredFace(Supplier<MeshPartBuilder> triangles, BoardSurface surface, BoardSurface.Face face,
          GpuWaterCover waters, GpuTessellation.Written written) {
        coveredPolygons(surface, face, waters, polygon -> surfacePolygon(triangles, polygon, surface, written));
    }

    static void coveredPolygons(BoardSurface surface, BoardSurface.Face face, GpuWaterCover waters,
          Consumer<List<TerrainVertex>> polygonConsumer) {
        BoardRelief.Shade a = surface.relief.shade(face.a()), b = surface.relief.shade(face.b()), c = surface.relief.shade(face.c());
        boolean bank = (face.finish() == BoardSurface.Finish.TOP || face.finish() == BoardSurface.Finish.SHORE)
              && a != null && b != null && c != null && a.kind() == BoardRelief.Kind.GROUND
              && b.kind() == a.kind() && c.kind() == a.kind();
        boolean submerged = submergedCliff(a) && submergedCliff(b) && submergedCliff(c);
        // A quay's extension stands in the water past its side (BoardSurface#quay): its walls are that basin's.
        BoardSurface basin = surface.tile.liquid().present() ? surface : submerged ? waters.past(surface, face) : null;
        if (basin != null && !basin.tile.liquid().molten() && (bank || submerged)) {
            // An emerged bank needs its pool's height too: soil and damp gravel begin above the water, while
            // absorption still uses actual depth. Clipping it to the wet footprint erased that dry-side transition.
            // The pool's vertical bed boundaries also retain this reference: their projection can lie behind an
            // undercut, where an XY coverage test cannot decide submersion. Exterior cliffs still use clipping.
            // Frozen banks need the same material reference, including when neighbouring ground materials blend.
            float shore = WaterField.palette(basin.tile.liquid());
            polygonConsumer.accept(List.of(TerrainSculpt.sculptVertex(face.a(), a, shore, basin),
                  TerrainSculpt.sculptVertex(face.b(), b, shore, basin),
                  TerrainSculpt.sculptVertex(face.c(), c, shore, basin)));
            return;
        }
        // Exterior walls stand outside the basin. A recess beneath the upper pool's footprint is still solid
        // rock, not an infinitely deep water column. Only lower pools can submerge this side of the cliff;
        // the basin's own submerged walls are handled above.
        // Shoulder rocks extend down to the bed. Their exposed roots belong to the same cliff,
        // even where they tuck back under the upper pool in plan view.
        boolean exterior = surface.fallRock(face) || cliff(a) && cliff(b) && cliff(c);
        int ceiling = exterior ? surface.tile.elevation() : Integer.MAX_VALUE;
        coveredPolygons(surface, face, waters, ceiling,
              p -> TerrainSculpt.sculptVertex(p, surface.relief.shade(p), Float.NaN, surface), polygonConsumer);
    }

    /** The water of these past the side that a land hex's {@code face} stands on, or null. */
    private BoardSurface past(BoardSurface surface, BoardSurface.Face face) {
        if (face.landEdge() < 0) { return null; }
        Coords across = surface.tile.coords().translated(BoardGeometry.edgeDirection(face.landEdge()));
        for (WaterTop top : tops) {
            if (top.water().tile.coords().equals(across)) { return top.water(); }
        }
        return null;
    }

    private static boolean submergedCliff(BoardRelief.Shade shade) {
        return shade != null && shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
    }

    private static boolean cliff(BoardRelief.Shade shade) { return shade != null && shade.kind().cliff(); }

    static void coveredPolygons(BoardSurface surface, BoardSurface.Face face, GpuWaterCover waters, int ceiling,
          Function<Vector3, TerrainVertex> vertices, Consumer<List<TerrainVertex>> polygonConsumer) {
        List<TerrainVertex> corners = List.of(vertices.apply(face.a()), vertices.apply(face.b()),
              vertices.apply(face.c()));
        int count = waters.collect(face, ceiling);
        if (count == 0) {
            polygonConsumer.accept(corners);
            return;
        }
        boolean quay = face.finish() == BoardSurface.Finish.WALL && surface.family(face) == BoardScene.Surface.CONCRETE;
        List<List<TerrainVertex>> dry = List.of(corners);
        // Heights follow the wet vertices in order. Their positions already belong to the pieces.
        // Keep the marked corners and their heights in case the whole face lies under one water plane.
        List<List<TerrainVertex>> wetPieces = new ArrayList<>();
        FloatArray heights = new FloatArray();
        // Reuse this list for each cut. Only the polygons it holds can become part of the remaining dry pieces.
        List<List<TerrainVertex>> outside = new ArrayList<>();
        TerrainVertex[] marked = new TerrainVertex[3];
        float[] cornerHeights = new float[3];
        BoardSurface over = null;
        boolean oneWater = true;
        for (int i = 0; i < count && !dry.isEmpty(); i++) {
            WaterTop water = waters.candidate(i);
            BoardSurface.Face top = water.top();
            Vector3 origin = top.a();
            float[] edges = water.edges();
            // The pieces stay as they are until this triangle actually splits one of them.
            List<List<TerrainVertex>> remaining = null;
            for (int index = 0; index < dry.size(); index++) {
                List<TerrainVertex> polygon = dry.get(index);
                if (water.misses(polygon)) {
                    if (remaining != null) { remaining.add(polygon); }
                    continue;
                }
                List<TerrainVertex> wet = polygon;
                outside.clear();
                for (int edge = 0; edge < water.outline().size() && wet.size() >= 3; edge++) {
                    Vector3 corner = water.outline().get(edge);
                    float nx = edges[edge * 2], ny = edges[edge * 2 + 1];
                    // A wall on the water's edge can round to either side of its vertical plane. Test the
                    // original wall, since a thin piece left by an earlier cut can lie close to any edge.
                    if (face.finish() == BoardSurface.Finish.WALL
                          && Math.abs(planeDistance(face.a(), corner, nx, ny, 0)) <= WaterTop.MARGIN
                          && Math.abs(planeDistance(face.b(), corner, nx, ny, 0)) <= WaterTop.MARGIN
                          && Math.abs(planeDistance(face.c(), corner, nx, ny, 0)) <= WaterTop.MARGIN) { continue; }
                    wet = splitCovered(wet, corner, nx, ny, 0, outside);
                }
                if (wet.size() >= 3) { wet = splitCovered(wet, origin, water.nx(), water.ny(), water.nz(), outside); }
                if (wet.size() >= 3) {
                    if (remaining == null) {
                        remaining = new ArrayList<>(dry.size() + 1);
                        for (int j = 0; j < index; j++) { remaining.add(dry.get(j)); }
                    }
                    for (int j = 0; j < outside.size(); j++) { remaining.add(outside.get(j)); }
                    List<TerrainVertex> tinted = new ArrayList<>(wet.size());
                    for (int j = 0; j < wet.size(); j++) {
                        var vertex = wet.get(j);
                        Vector3 p = vertex.position;
                        float height = origin.z - (water.nx() * (p.x - origin.x) + water.ny() * (p.y - origin.y)) / water.nz();
                        float kind = vertex.color.b;
                        boolean ground = kind < .125f;
                        Color data = TerrainShore.waterColor(vertex.color.r, height,
                              TerrainShore.shoreTint(WaterField.palette(water.water().tile.liquid()),
                                    ground ? (vertex.color.a - .3f) / .1f : 0));
                        var shaded = new TerrainVertex(vertex.position, vertex.normal, vertex.uv.x, vertex.uv.y, data);
                        if (ground) {
                            // Water-tagged ground uses foot/rim order, like the shore material's wall projection.
                            shaded.uv.set(vertex.uv.y, TerrainShore.shoreRim(vertex.uv.x, water.water().tile));
                        } else if (quay) {
                            // A descending pool can cover part of the dry wall above its submerged panels.
                            // Use the same concrete shore material. The wall already stores foot before rim.
                            shaded.uv.y = TerrainShore.shoreRim(vertex.uv.y, water.water().tile);
                        } else {
                            shaded.color.b = (224 + 240 * data.b) / 255f;
                            // Wet rock uses alpha for the water palette. Preserve its pigment variation in the
                            // unused second UV; a submerged cliff has no per-rock tint.
                            shaded.uv.y = kind >= .875f ? vertex.color.a : 1;
                        }
                        tinted.add(shaded);
                        heights.add(height);
                        int corner = corners.indexOf(vertex);
                        if (corner >= 0) {
                            marked[corner] = shaded;
                            cornerHeights[corner] = height;
                        }
                    }
                    wetPieces.add(tinted);
                    oneWater &= over == null || over == water.water();
                    over = water.water();
                } else if (remaining != null) { remaining.add(polygon); }
            }
            if (remaining != null) { dry = remaining; }
        }
        // Wholly under one hex's water, a face needs none of the cuts along that water's triangles where its surface
        // runs straight between the face's corners: they carry its height. Between the triangles' planes rounding
        // leaves slivers, not dry ground.
        if (oneWater && wetPieces.size() > 1 && marked[0] != null && marked[1] != null && marked[2] != null
              && area(dry) <= SLIVERS * area(List.of(corners)) && straight(corners, cornerHeights, wetPieces, heights)) {
            polygonConsumer.accept(List.of(marked));
            return;
        }
        wetPieces.forEach(polygonConsumer);
        dry.forEach(polygonConsumer);
    }

    /** The share of a face's area that the slivers between a sloping water's triangles stay under. */
    private static final float SLIVERS = .001f;

    private static double area(List<List<TerrainVertex>> polygons) {
        double area = 0;
        Vector3 ab = new Vector3(), ac = new Vector3();
        for (var polygon : polygons) {
            Vector3 a = polygon.getFirst().position;
            for (int i = 1; i + 1 < polygon.size(); i++) {
                ab.set(polygon.get(i).position).sub(a);
                area += ab.crs(ac.set(polygon.get(i + 1).position).sub(a)).len() / 2;
            }
        }
        return area;
    }

    /**
     * How far a water's height may lie from the plane through a face's corners for it to run straight there: this
     * share of its depth at the point, and never less than these metres.
     */
    private static final float STRAIGHT_DEPTH = .05f, STRAIGHT_METRES = .02f;

    /**
     * Whether the water's height at each wet vertex agrees with the plane through the original three
     * {@code corners} to within {@link #STRAIGHT_DEPTH}.
     */
    private static boolean straight(List<TerrainVertex> corners, float[] cornerHeights,
          List<List<TerrainVertex>> wetPieces, FloatArray heights) {
        Vector3 a = corners.get(0).position;
        Vector3 ab = new Vector3(corners.get(1).position).sub(a), ac = new Vector3(corners.get(2).position).sub(a);
        float bb = ab.dot(ab), bc = ab.dot(ac), cc = ac.dot(ac), scale = bb * cc - bc * bc;
        if (scale == 0) { return false; }
        float slack = BoardRelief.metres(STRAIGHT_METRES);
        int i = 0;
        for (var piece : wetPieces) {
            for (var vertex : piece) {
                var p = vertex.position;
                float x = p.x - a.x, y = p.y - a.y, z = p.z - a.z;
                float pb = x * ab.x + y * ab.y + z * ab.z, pc = x * ac.x + y * ac.y + z * ac.z;
                float between = cornerHeights[0] + (cc * pb - bc * pc) / scale * (cornerHeights[1] - cornerHeights[0])
                      + (bb * pc - bc * pb) / scale * (cornerHeights[2] - cornerHeights[0]);
                float height = heights.get(i++), depth = height - p.z;
                if (Math.abs(between - height) > Math.max(slack, STRAIGHT_DEPTH * depth)) { return false; }
            }
        }
        return true;
    }

    /** Keep the half-space below a plane and retain the outside polygon for subsequent water triangles. */
    private static List<TerrainVertex> splitCovered(List<TerrainVertex> polygon,
          Vector3 origin, float nx, float ny, float nz, List<List<TerrainVertex>> outside) {
        // Most clipping planes do not cross this polygon. Keep its vertices instead of allocating two
        // replacement lists for every nearby water triangle; only an actual crossing needs interpolation.
        var previous = polygon.getLast();
        float before = planeDistance(previous.position, origin, nx, ny, nz);
        int first = 0;
        while (first < polygon.size() - 1
              && (planeDistance(polygon.get(first).position, origin, nx, ny, nz) <= 0) == (before <= 0)) {
            first++;
        }
        // If the entire piece is outside, the caller keeps the original polygon for the next water patch.
        if (first == polygon.size() - 1) { return before <= 0 ? polygon : List.of(); }
        // A plane cut adds at most one vertex to each side.
        List<TerrainVertex> inside = new ArrayList<>(polygon.size() + 1);
        List<TerrainVertex> dry = new ArrayList<>(polygon.size() + 1);
        for (int i = 0; i < polygon.size(); i++) {
            var point = polygon.get(i);
            float after = planeDistance(point.position, origin, nx, ny, nz);
            if ((before <= 0) != (after <= 0)) {
                var crossing = previous.interpolate(point, before / (before - after));
                inside.add(crossing);
                dry.add(crossing);
            }
            (after <= 0 ? inside : dry).add(point);
            previous = point;
            before = after;
        }
        if (dry.size() >= 3) { outside.add(dry); }
        return inside;
    }

    private static float planeDistance(Vector3 point, Vector3 origin, float nx, float ny, float nz) {
        return (point.x - origin.x) * nx + (point.y - origin.y) * ny + (point.z - origin.z) * nz;
    }

    private static void surfacePolygon(Supplier<MeshPartBuilder> triangles, List<TerrainVertex> polygon,
          BoardSurface surface, GpuTessellation.Written written) {
        fan(polygon, t -> {
            MeshPartBuilder mesh = triangles.get();
            var indices = written.in(mesh);
            mesh.triangle(GpuTessellation.vertex(mesh, t.get(0), surface, indices),
                  GpuTessellation.vertex(mesh, t.get(1), surface, indices),
                  GpuTessellation.vertex(mesh, t.get(2), surface, indices));
        });
    }

    /** A clipped polygon's triangles, as a fan from its first vertex, without the degenerate ones. */
    static void fan(List<TerrainVertex> polygon, Consumer<List<TerrainVertex>> triangle) {
        for (int i = 1; i + 1 < polygon.size(); i++) {
            var a = polygon.getFirst();
            var b = polygon.get(i);
            var c = polygon.get(i + 1);
            if (!TerrainBlend.degenerate(a.position, b.position, c.position)) { triangle.accept(List.of(a, b, c)); }
        }
    }
}
