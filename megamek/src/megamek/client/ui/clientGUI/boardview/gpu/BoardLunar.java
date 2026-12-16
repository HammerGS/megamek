/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.DelaunayTriangulator;
import com.badlogic.gdx.math.Vector3;

/** Impacts cut into regolith. The board level, unit anchor and the entire shared outline stay fixed. */
record BoardLunar(TerrainLod detail, Vector3 centre, List<BoardSurface.Face> top, Lighting lighting) {
    @FunctionalInterface
    interface Lighting {
        void apply(Vector3 p, Vector3 normal, float light);
    }

    // The triangulator owns reusable index and sort buffers. It cannot be shared by mesh workers.
    private static final ThreadLocal<DelaunayTriangulator> MESH = ThreadLocal.withInitial(DelaunayTriangulator::new);

    // Radius, height and radial slope in units of crater radius. The last ring is back at ground level.
    private record Ring(float radius, float height, float slope, float light) { }

    private static final Ring FLOOR = new Ring(0, -.306f, 0, .50f);
    private static final Ring INNER = new Ring(.37f, -.265f, .21f, .59f);
    private static final Ring WALL = new Ring(.72f, -.087f, .81f, .79f);
    private static final Ring LIP = new Ring(.92f, .065f, .58f, .99f);
    private static final Ring RIM = new Ring(1, .091f, 0, 1);
    private static final Ring OUTER = new Ring(1.126f, .051f, -.394f, 1);
    private static final Ring DUST = new Ring(1.50f, 0, 0, 1);
    private static final Ring[] FULL = { DUST, OUTER, RIM, LIP, WALL, INNER };
    private static final Ring[] MEDIUM = { DUST, RIM, WALL, INNER };
    private static final Ring[] SMALL = { DUST, RIM, WALL };
    private static final Ring[] TINY = { DUST, RIM };

    private record Impact(float x, float y, float radius, float phase, float depth) {
        private boolean overlaps(Impact other) {
            float separation = (radius + other.radius) * DUST.radius + .29f;
            float dx = x - other.x, dy = y - other.y;
            return dx * dx + dy * dy < separation * separation;
        }

        private int steps(TerrainLod detail) {
            int n = Math.clamp(Math.round(radius * 2.5f + 2.5f), 5, 11);
            return switch (detail) {
                case FULL -> 2 * n;
                case MEDIUM -> n;
                default -> Math.min(7, n);
            };
        }

        private Ring[] rings(TerrainLod detail) {
            if (detail == TerrainLod.FULL) {
                if (radius > 1.74f) { return FULL; }
                return radius > 1.0f ? MEDIUM : SMALL;
            }
            return detail == TerrainLod.MEDIUM && radius > 1.25f ? SMALL : TINY;
        }
    }

    // Make all placement decisions independently of mesh density. Space the outermost ejecta
    // rings apart and leave a flat disk under the unit, even on the high detail mesh.
    private static List<Impact> layout(BoardScene.Tile tile, Vector3 centre, Vector3[] core, float metre) {
        int x = tile.coords().getX(), y = tile.coords().getY();
        int seed = 703 * x + 2039 * y;
        List<Impact> pits = new ArrayList<>(4);
        float age = BoardRelief.noise(x * .31f + 14.1f, y * .31f + 6.7f);
        int count = Math.min(5, (int) (.19f + age * age * 3.71f + BoardRelief.hash(seed, 13) * 1.48f));
        for (int i = 0; i < count; i++) {
            float size = BoardRelief.hash(seed + i, 5);
            float radius = i == 0 && BoardRelief.hash(seed, 48) < .76f
                  ? 1.44f + 1.81f * size : .56f + 1.06f * size * size;
            float extent = radius * DUST.radius;
            for (int attempt = 0; attempt < 5; attempt++) {
                if (i == 0 && attempt == 3) { radius *= .72f; extent = radius * DUST.radius; }
                int key = 7 * i + attempt;
                double angle = Math.PI * 2 * BoardRelief.hash(seed + 18, key);
                float far = (attempt < 3 ? 11.1f : 8.7f) - extent, near = 1.25f + extent;
                if (far < near) { break; }
                float r = near + (far - near) * BoardRelief.hash(seed + 88, key);
                var pit = new Impact((float) Math.cos(angle) * r, (float) Math.sin(angle) * r, radius,
                      6.28f * BoardRelief.hash(seed + i, 39), .64f + .61f * BoardRelief.hash(seed + i, 15));
                if (!fits(pit, centre, core, metre)) { continue; }
                boolean clear = true;
                for (var previous : pits) {
                    if (pit.overlaps(previous)) { clear = false; break; }
                }
                if (clear) { pits.add(pit); break; }
            }
        }
        return pits;
    }

    private static float cross(Vector3 a, Vector3 b, Vector3 c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
    }

    // Leave a strip between the impacts and the actual cliff, keeping every point
    // of the cliff's outline available for the usual rounding pass.
    private static Vector3[] inset(Vector3 centre, List<Vector3> boundary, int[] starts,
          float inset, List<BoardSurface.Face> apron) {
        Vector3[] ring = new Vector3[6];
        for (int i = 0; i < 6; i++) {
            Vector3 point = boundary.get(starts[i]);
            ring[i] = new Vector3(centre).lerp(point, inset);
            ring[i].z = centre.z;
        }
        for (int i = 0; i < 6; i++) {
            var a = ring[i];
            var b = ring[(i + 1) % 6];
            if (cross(a, b, ring[(i + 2) % 6]) <= 0 || cross(a, b, centre) <= 0) { return null; }
            int count = starts[i + 1] - starts[i] + 1;
            var strip = new Vector3[count + 2];
            for (int j = 0; j < count; j++) {
                strip[j] = boundary.get((starts[i] + j) % boundary.size());
                // A deep notch can reach inside this inset. Never triangulate overlapping surfaces.
                if (cross(a, b, strip[j]) >= 0) { return null; }
            }
            strip[count] = b;
            strip[count + 1] = a;
            BoardSurface.polygon(strip, BoardSurface.Finish.TOP, apron);
        }
        for (var f : apron) {
            if (cross(f.a(), f.b(), f.c()) <= 0) { return null; }
        }
        return apron.size() == boundary.size() + 6 ? ring : null;
    }

    private static boolean fits(Impact pit, Vector3 centre, Vector3[] core, float metre) {
        var p = new Vector3(centre.x + pit.x * metre, centre.y + pit.y * metre, centre.z);
        for (int i = 0; i < 6; i++) {
            var a = core[i];
            var b = core[(i + 1) % 6];
            if (cross(a, b, p) <= (pit.radius * DUST.radius + .14f) * metre * a.dst(b)) { return false; }
        }
        return true;
    }

    /** Returns the inner boundary to hold fixed during rim refinement, or null for the ordinary top. */
    Vector3[] carve(BoardScene.Tile tile, List<Vector3> boundary, int[] starts, List<BoardSurface.Face> apron) {
        // Planted mats and wetlands follow the undisturbed top regardless of the underlying theme.
        if (!BoardSurfaceBlend.natural(tile) || BoardBiome.kind(tile) != BoardScene.Biome.NONE
              || tile.wayExits() != 0 || tile.road() != BoardRoad.Kind.NONE || tile.cover().structure() != 0
              || tile.groundCover().lunar() < .97f) { return null; }
        float metre = BoardRelief.metres(1);
        Vector3[] core;
        List<BoardSurface.Face> belt = List.of();
        if (top == apron && boundary.size() == 6) {
            core = boundary.toArray(Vector3[]::new);
        } else {
            belt = new ArrayList<>(boundary.size() + 6);
            core = inset(centre, boundary, starts, .80f, belt);
            if (core == null) {
                belt.clear();
                core = inset(centre, boundary, starts, .61f, belt);
            }
            if (core == null) { return null; }
        }
        var pits = layout(tile, centre, core, metre);
        if (pits.isEmpty()) { return null; }
        if (!belt.isEmpty()) {
            apron.addAll(belt);
            for (var point : core) { lighting.apply(point, new Vector3(0, 0, 1), 1); }
        }
        triangulate(pits, core, metre);
        return core;
    }

    private void triangulate(List<Impact> pits, Vector3[] core, float metre) {
        // Triangulate just the undisturbed space around the holes. An empty outer circle
        // keeps its rim in the triangulation. The bowls themselves have explicit radial sections.
        int count = 7;
        for (var pit : pits) { count += pit.steps(detail); }
        var points = new Vector3[count];
        var owner = new int[count];
        System.arraycopy(core, 0, points, 0, 6);
        points[6] = centre;
        int begin = 7, id = 0;
        for (var pit : pits) {
            id++;
            for (var p : bowl(pit, metre)) {
                owner[begin] = id;
                points[begin++] = p;
            }
        }
        float[] xy = new float[count * 2];
        for (int i = 0; i < count; i++) {
            xy[2 * i] = (points[i].x - centre.x) / metre;
            xy[2 * i + 1] = (points[i].y - centre.y) / metre;
        }
        var cells = MESH.get().computeTriangles(xy, false);
        for (int i = 0; i < cells.size; i += 3) {
            int a = cells.get(i), b = cells.get(i + 1), c = cells.get(i + 2);
            if (owner[a] != 0 && owner[a] == owner[b] && owner[a] == owner[c]) { continue; }
            face(points[a], points[c], points[b]);
        }
    }

    /** Return the outer circle, in the plane of the original top. */
    private Vector3[] bowl(Impact pit, float metre) {
        int n = pit.steps(detail);
        var rings = pit.rings(detail);
        Vector3[][] vertices = new Vector3[rings.length][n];
        for (int j = 0; j < n; j++) {
            double angle = Math.PI * 2 * j / n + pit.phase;
            float nx = (float) Math.cos(angle), ny = (float) Math.sin(angle);
            float twist = (float) (.063 * Math.sin(2 * angle + pit.phase) + .042 * Math.sin(5 * angle - pit.phase));
            float crumble = (float) (.28 * Math.cos(3 * angle - pit.phase) + .39 * Math.sin(7 * angle + pit.phase));
            for (int k = 0; k < rings.length; k++) {
                var ring = rings[k];
                float radial = pit.radius * ring.radius * (ring == DUST ? 1 : 1 + twist);
                float h = pit.radius * ring.height * pit.depth * (1 + (ring.height > 0 ? crumble : .13f * crumble));
                var p = new Vector3(centre.x + metre * (pit.x + nx * radial), centre.y + metre * (pit.y + ny * radial),
                      centre.z + metre * h);
                float slope = -pit.depth * ring.slope;
                lighting.apply(p, new Vector3(nx * slope, ny * slope, 1).nor(), ring.light);
                vertices[k][j] = p;
            }
        }
        var floor = new Vector3(centre.x + metre * pit.x, centre.y + metre * pit.y,
              centre.z + metre * pit.radius * FLOOR.height * pit.depth);
        lighting.apply(floor, new Vector3(0, 0, 1), FLOOR.light);
        for (int j = 0; j < n; j++) {
            int next = (j + 1) % n;
            for (int k = 1; k < vertices.length; k++) {
                Vector3[] outside = vertices[k - 1], inside = vertices[k];
                face(outside[j], outside[next], inside[j]);
                face(inside[j], outside[next], inside[next]);
            }
            face(vertices[vertices.length - 1][j], vertices[vertices.length - 1][next], floor);
        }
        return vertices[0];
    }

    private void face(Vector3 a, Vector3 b, Vector3 c) {
        top.add(new BoardSurface.Face(a, b, c, BoardSurface.Finish.TOP));
    }
}
