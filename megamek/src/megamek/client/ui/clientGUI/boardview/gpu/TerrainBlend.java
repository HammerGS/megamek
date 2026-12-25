/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.megamek.render.math.Vector3;

/** Resolve the material families and coverage carried by each terrain triangle before packing either mesh. */
final class TerrainBlend {
    // Material classification waits until all adaptive edge samples are known.
    private record Face(int family, Function<TerrainVertex, BoardSurfaceBlend.Footing> cover,
          Point a, Point b, Point c) {}

    private final List<Face> faces = new ArrayList<>();
    private BoardRelief.TopEdges splits;

    record Palette(int base, int first, int second, int third) {
        Palette(int base, int first, int second) { this(base, first, second, base); }

        Palette(BoardScene.Surface base, BoardScene.Surface first, BoardScene.Surface second) {
            this(base.ordinal(), first.ordinal(), second.ordinal());
        }

        boolean volcanic() {
            return base >= BoardSurfaceBlend.CRUST || first >= BoardSurfaceBlend.CRUST
                  || second >= BoardSurfaceBlend.CRUST || third >= BoardSurfaceBlend.CRUST;
        }

        /** Unused slots repeat the base family and carry nothing. */
        float slot(BoardSurfaceBlend.Cover cover, int family) {
            return family == base ? 0 : cover.weight(family);
        }
    }

    /** A vertex and its cover; a bank's vertex also carries the ground below's uncut share of it (BoardSurfaceBlend.Footing). */
    record Point(TerrainVertex vertex, BoardSurfaceBlend.Cover cover, BoardSurfaceBlend.Cover foot) {
        Point(TerrainVertex vertex, BoardSurfaceBlend.Footing footing) {
            this(vertex, footing.cover(), footing.foot());
        }
    }

    record Triangle(Point a, Point b, Point c) {}

    /** Subdivision changes only interpolation, never the support surface or its silhouette. */
    static Map<Palette, List<Triangle>> prepare(BoardScene scene, BoardScene.Tile tile, List<BoardSurface.Face> faces,
          Function<Vector3, TerrainVertex> vertices) {
        return prepare(scene, tile, faces, vertices, spacing(TerrainLod.FULL));
    }

    /** Broad cover changes span several metres; texture height and noise provide the fine contact detail. */
    static float spacing(TerrainLod detail) {
        // A far fan's triangle is never split: its whole hex is one cover's sampling.
        if (detail == TerrainLod.FAR) { return BoardRelief.metres(60); }
        return BoardRelief.metres(detail == TerrainLod.DISTANT ? 8 : detail == TerrainLod.COARSE ? 4 : 3);
    }

    static Map<Palette, List<Triangle>> prepare(BoardScene scene, BoardScene.Tile tile, List<BoardSurface.Face> faces,
          Function<Vector3, TerrainVertex> vertices, float spacing) {
        var sampler = new BoardSurfaceBlend.Sampler(scene, tile);
        return prepare(BoardSurfaceBlend.family(tile), faces, vertices,
              v -> v.color.b > .375f && v.color.b < .625f
                    ? sampler.sampleFoot(v)
                    : new BoardSurfaceBlend.Footing(sampler.sample(v), BoardSurfaceBlend.NO_FOOT), spacing);
    }

    private static Map<Palette, List<Triangle>> prepare(int family, List<BoardSurface.Face> faces,
          Function<Vector3, TerrainVertex> vertices,
          Function<TerrainVertex, BoardSurfaceBlend.Footing> cover, float spacing) {
        var blend = new TerrainBlend();
        // Coincident cliff/top vertices deliberately carry different packed roles and UV meanings.
        Map<Vector3, Point> points = new IdentityHashMap<>();
        Function<Vector3, Point> point = p -> points.computeIfAbsent(p, key -> {
            var v = vertices.apply(key);
            return new Point(v, cover.apply(v));
        });
        for (var face : faces) {
            blend.append(family, cover, point.apply(face.a()), point.apply(face.b()), point.apply(face.c()), spacing, 0);
        }
        return blend.finish();
    }

    /** Water coverage may split a bank first; retain those vertices and their dry/submerged shading data. */
    void appendPolygon(BoardScene.Surface family,
          List<TerrainVertex> polygon, Function<TerrainVertex, BoardSurfaceBlend.Cover> cover, float spacing) {
        appendPolygon(family.ordinal(), polygon, cover, spacing);
    }

    void appendPolygon(int family,
          List<TerrainVertex> polygon, Function<TerrainVertex, BoardSurfaceBlend.Cover> cover, float spacing) {
        List<Point> points = new ArrayList<>(polygon.size());
        Function<TerrainVertex, BoardSurfaceBlend.Footing> vertexCover
              = v -> new BoardSurfaceBlend.Footing(cover.apply(v), BoardSurfaceBlend.NO_FOOT);
        for (var vertex : polygon) { points.add(new Point(vertex, vertexCover.apply(vertex))); }
        for (int i = 1; i + 1 < points.size(); i++) {
            Point a = points.getFirst(), b = points.get(i), c = points.get(i + 1);
            if (degenerate(a.vertex().position, b.vertex().position, c.vertex().position)) { continue; }
            append(family, vertexCover, a, b, c, spacing, 0);
        }
    }

    /** Whether three positions span no area, by the squared length of their cross product. */
    static boolean degenerate(Vector3 a, Vector3 b, Vector3 c) {
        float abx = b.x - a.x, aby = b.y - a.y, abz = b.z - a.z;
        float acx = c.x - a.x, acy = c.y - a.y, acz = c.z - a.z;
        float x = aby * acz - abz * acy, y = abz * acx - abx * acz, z = abx * acy - aby * acx;
        return x * x + y * y + z * z <= 1e-8f;
    }

    void lock(Vector3 a, Vector3 b) {
        if (splits == null) { splits = BoardRelief.TopEdges.acquire(); }
        splits.lock(a, b);
    }

    private float span2(Vector3 a, Vector3 b) {
        return splits != null && splits.locked(a, b) ? 0 : a.dst2(b);
    }

    private void append(int family, Function<TerrainVertex, BoardSurfaceBlend.Footing> cover,
          Point a, Point b, Point c, float spacing, int depth) {
        int ma = a.cover().mask(), mb = b.cover().mask(), mc = c.cover().mask();
        int mask = ma | mb | mc;
        float ab = span2(a.vertex().position, b.vertex().position), bc = span2(b.vertex().position, c.vertex().position);
        float ca = span2(c.vertex().position, a.vertex().position);
        boolean crowded = Integer.bitCount(mask) > 4;
        boolean mixedPoint = Integer.bitCount(ma) > 4 || Integer.bitCount(mb) > 4 || Integer.bitCount(mc) > 4;
        // A long top fan must not stretch a four-metre boundary into a half-hex fade. Linear cover needs no
        // extra geometry; probe its edges and interior before subdividing a mixed triangle.
        float longest = Math.max(ab, Math.max(bc, ca));
        if (depth < 12 && longest > 0 && (crowded || Integer.bitCount(mask) > 1 && longest > spacing * spacing)
              && !(crowded && mixedPoint && longest <= spacing * spacing)) {
            boolean split;
            if (bc > ab && bc >= ca) { split = appendSplit(family, cover, b, c, a, spacing, depth, mask); }
            else if (ca > ab) { split = appendSplit(family, cover, c, a, b, spacing, depth, mask); }
            else { split = appendSplit(family, cover, a, b, c, spacing, depth, mask); }
            if (split) { return; }
        }
        faces.add(new Face(family, cover, a, b, c));
    }

    Map<Palette, List<Triangle>> finish() {
        Map<Palette, List<Triangle>> groups = new LinkedHashMap<>();
        for (var f : faces) { emit(groups, f, f.a, f.b, f.c); }
        if (splits != null) {
            splits.release();
            splits = null;
        }
        return groups;
    }

    // Match any edge that a neighbour divided, including nested cuts. Only the position is shared.
    // A cliff, bank and top can all have different material samples, normals and water heights there.
    private void emit(Map<Palette, List<Triangle>> groups, Face face, Point a, Point b, Point c) {
        if (splits != null && (stitch(groups, face, a, b, c) || stitch(groups, face, b, c, a)
              || stitch(groups, face, c, a, b))) { return; }
        int family = face.family;
        int mask = a.cover().mask() | b.cover().mask() | c.cover().mask();
        // Authored mixtures can put more than four families at one point; subdivision cannot separate those.
        // Keep the strongest four on this already small carrier instead of growing an unbounded mesh.
        while (Integer.bitCount(mask) > 4) {
            int weakest = -1;
            float least = Float.POSITIVE_INFINITY;
            for (int candidate = 0; candidate < BoardSurfaceBlend.FAMILIES; candidate++) {
                if ((mask & (1 << candidate)) == 0) { continue; }
                float weight = a.cover().weight(candidate) + b.cover().weight(candidate) + c.cover().weight(candidate);
                if (weight < least) { weakest = candidate; least = weight; }
            }
            mask &= ~(1 << weakest);
        }
        // A slope can extend beyond its source footprint. Its absent family must not consume a palette slot.
        int base = (mask & (1 << family)) != 0 ? family : Integer.numberOfTrailingZeros(mask);
        var first = base;
        var second = base;
        var third = base;
        for (int candidate = 0; candidate < BoardSurfaceBlend.FAMILIES; candidate++) {
            if (candidate != base && (mask & (1 << candidate)) != 0) {
                if (first == base) { first = candidate; }
                else if (second == base) { second = candidate; }
                else { third = candidate; }
            }
        }
        groups.computeIfAbsent(new Palette(base, first, second, third), key -> new ArrayList<>()).add(new Triangle(a, b, c));
    }

    private boolean appendSplit(int family, Function<TerrainVertex, BoardSurfaceBlend.Footing> cover,
          Point a, Point b, Point c, float spacing, int depth, int mask) {
        var mid = between(cover, a, b, .5f);
        if (Integer.bitCount(mask) <= 4 && accurate(mid, a, b, c, .5f, .5f, 0)
              && accurate(between(cover, b, c, .5f), a, b, c, 0, .5f, .5f)
              && accurate(between(cover, c, a, .5f), a, b, c, .5f, 0, .5f)
              && accurate(between(cover, mid, c, 1 / 3f), a, b, c, 1 / 3f, 1 / 3f, 1 / 3f)) {
            return false;
        }
        var p = mid.vertex.position;
        if (p.equals(a.vertex.position) || p.equals(b.vertex.position)) { return false; }
        if (splits == null) { splits = BoardRelief.TopEdges.acquire(); }
        splits.put(a.vertex.position, b.vertex.position, p);
        append(family, cover, a, mid, c, spacing, depth + 1);
        append(family, cover, mid, b, c, spacing, depth + 1);
        return true;
    }

    private static Point between(Function<TerrainVertex, BoardSurfaceBlend.Footing> cover,
          Point a, Point b, float amount) {
        var v = a.vertex().interpolate(b.vertex(), amount);
        // The same midpoint must round identically from either side of an edge.
        if (amount == .5f) { v.position.set(a.vertex.position).add(b.vertex.position).scl(.5f); }
        // Subdivision across a whole water level puts part of the fraction in green. Move it back to
        // blue before packing the channels to bytes, or the riverbed shows a dry wedge under water.
        if (v.color.a < .25f && v.color.b <= .125f && a.vertex().color.g != b.vertex().color.g) {
            TerrainShore.setWaterLevel(v.color, v.color.g * 255 - 64 + v.color.b * 8);
        }
        v.normal.nor();
        return new Point(v, cover.apply(v));
    }

    private boolean stitch(Map<Palette, List<Triangle>> groups, Face face, Point a, Point b, Point c) {
        if (splits.middle(a.vertex.position, b.vertex.position) == null) { return false; }
        var mid = between(face.cover, a, b, .5f);
        emit(groups, face, a, mid, c);
        emit(groups, face, mid, b, c);
        return true;
    }

    private static boolean accurate(Point sample, Point a, Point b, Point c, float wa, float wb, float wc) {
        float interpolation = a.cover().interpolation() * wa + b.cover().interpolation() * wb + c.cover().interpolation() * wc;
        if (Math.abs(sample.cover().interpolation() - interpolation) > .04f) { return false; }
        for (int family = 0; family < BoardSurfaceBlend.FAMILIES; family++) {
            float expected = a.cover().weight(family) * wa + b.cover().weight(family) * wb + c.cover().weight(family) * wc;
            // Reserve twice the precision for the end of a blend so pure ground stays clean.
            float actual = sample.cover().weight(family);
            if (Math.abs(actual - expected) > (actual == 0 ? .025f : .05f)) { return false; }
            float foot = a.foot().weight(family) * wa + b.foot().weight(family) * wb + c.foot().weight(family) * wc;
            if (Math.abs(sample.foot().weight(family) - foot) > .04f) { return false; }
        }
        return true;
    }
}
