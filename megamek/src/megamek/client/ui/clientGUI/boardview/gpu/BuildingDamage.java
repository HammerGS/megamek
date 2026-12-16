/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.KitOutline.LEVEL;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.ToDoubleFunction;

/** Local facade failure under a collapsed roof. The room, cover, doors and surviving floor slabs stay intact. */
record BuildingDamage(int pattern, int top, int links, int below, BoardScene.Ruin construction) {
    private static final float[] WHITE = { 1, 1, 1 };
    private static final double[] FRONT = { 0, 1, 0 };

    static BuildingDamage of(int levels, int[] reach, boolean capped, long seed, BoardScene.Ruin construction) {
        int links = 0, below = 0;
        for (int i = 0; i < 6; i++) {
            if (reach[i] >= (capped ? 1 : levels)) { links |= 1 << i; }
            if (reach[i] >= (capped ? 1 : Math.max(1, levels - 1))) { below |= 1 << i; }
        }
        return new BuildingDamage(new SplittableRandom(seed).nextInt(16), levels - 1, links, below, construction);
    }

    void apply(KitDoors.Frame frame, List<KitDoors.Cut> doors, Map<String, GeneratedMesh> nodes, String id, int lod) {
        var walls = KitDoors.runs(frame, links);
        for (int level = top; level >= Math.max(0, top - 1); level--) {
            String name = id + "-storey" + level;
            var mesh = nodes.get(name);
            if (mesh == null) { continue; }
            var random = new SplittableRandom(pattern * 391L);
            double angle = random.nextDouble(2 * Math.PI);
            boolean upper = level == top;
            double ceiling = (level + 1) * LEVEL;
            if (!upper && below != links) { walls = KitDoors.runs(frame, below); }
            for (var span : walls) {
                var wall = KitDoors.opening(span[0], span[1], 3, 3, ceiling);
                if (wall.length() < 14) { continue; }
                // Keep the same breaks at all detail levels, independent of neighbours' door fittings.
                var r = random.split();
                double facing = Math.cos(angle) * wall.n()[0] + Math.sin(angle) * wall.n()[1];
                boolean major = facing > .45 && upper;
                if (!upper && facing < .84) { continue; }
                if (upper && facing < -.23 && r.nextDouble() < .36) { continue; }
                double spanWidth = Math.min(wall.to() - wall.from(), 32);
                double half = spanWidth * (major ? r.nextDouble(.29, .44) : r.nextDouble(.15, .295));
                double x = r.nextDouble(wall.from() + half, wall.to() - half);
                float px = (float) (wall.p()[0] + wall.u()[0] * x), py = (float) (wall.p()[1] + wall.u()[1] * x);
                int floor = level;
                if (doors.stream().anyMatch(d -> d.levels() > floor
                      && BoardRelief.distance(px, py, d.px(), d.py(), d.qx(), d.qy()) < half + 2)) { continue; }
                double height = major ? r.nextDouble(3.8, 6.1) : r.nextDouble(1.45, 3.2);
                double z = ceiling - (major ? r.nextDouble(5.2, 8.8) : r.nextDouble(3.6, 9.8));
                mesh = breach(mesh, wall, x, z, half, height, r, lod);
            }
            weather(mesh, ceiling, upper);
            nodes.put(name, mesh);
        }
    }

    /** Soot runs down the surviving bays, strongest just under the broken floor. */
    private void weather(GeneratedMesh mesh, double ceiling, boolean upper) {
        for (var part : mesh.parts.values()) {
            for (int i = 0; i < part.size; i += RigidGlb.STRIDE) {
                var v = part.items;
                double streak = Math.sin(.57 * v[i] + pattern) * Math.cos(.62 * v[i + 1]);
                double dust = (.63 + .37 * streak) * Math.clamp(1 - (ceiling - v[i + 2]) / LEVEL, 0, 1);
                for (int k = 6; k < 9; k++) { v[i + k] *= 1 - dust * (upper ? .66 : .36); }
            }
        }
    }

    /** A clipped bay with spalled edges and an unlit recess. */
    private GeneratedMesh breach(GeneratedMesh mesh, KitDoors.Opening wall, double x, double z, double w,
          double h, SplittableRandom r, int lod) {
        double slope = r.nextDouble(-.35, .35);
        double[][] outline = {
              { -1, -.67 }, { -r.nextDouble(.34, .84), -1 }, { r.nextDouble(.36, .87), -1 },
              { 1, r.nextDouble(-.58, .36) }, { r.nextDouble(.44, .9), 1 },
              { -r.nextDouble(.26, .76), 1 }, { -1, .69 } };
        for (var p : outline) {
            p[1] = Math.min(wall.top() - .24, z + (p[1] + p[0] * slope) * h);
            p[0] = x + p[0] * w;
        }
        List<ToDoubleFunction<float[]>> inside = new ArrayList<>();
        inside.add(v -> wall.outward(v) + 4);
        inside.add(v -> 4 - wall.outward(v));
        for (int i = 0; i < outline.length; i++) {
            var a = outline[i];
            var b = outline[(i + 1) % outline.length];
            inside.add(v -> (b[0] - a[0]) * (v[2] - a[1]) - (b[1] - a[1]) * (wall.along(v) - a[0]));
        }
        var fracture = new GeneratedMesh();
        String core = BuildingRubble.debris(construction);
        mesh = KitDoors.without(mesh, inside, removed -> {
            var a = removed.getLast();
            if (a[3] * wall.n()[0] + a[4] * wall.n()[1] < .5) { return; }
            // Project only the wall or glass actually cut away. A frame across an open passage would float.
            var back = new ArrayList<float[]>(removed.size());
            for (var b : removed) {
                back.add(vertex(wall, wall.along(b), -4.03, b[2], FRONT, .16));
                for (int i = 2; i < inside.size(); i++) {
                    var plane = inside.get(i);
                    if (Math.abs(plane.applyAsDouble(a)) < .001 && Math.abs(plane.applyAsDouble(b)) < .001) {
                        edge(fracture, core, wall, a, b, lod);
                        break;
                    }
                }
                a = b;
            }
            fracture.polygon(core, back);
        });
        for (var part : mesh.parts.values()) {
            for (int i = 0; i < part.size; i += RigidGlb.STRIDE) {
                double dx = part.items[i] - wall.p()[0], dy = part.items[i + 1] - wall.p()[1];
                double t = dx * wall.u()[0] + dy * wall.u()[1] - x;
                double d = dx * wall.n()[0] + dy * wall.n()[1];
                double dz = part.items[i + 2] - z;
                double falloff = Math.clamp(1 - (t * t + d * d) / ((w + 6) * (w + 6)) - dz * dz / ((h + 8) * (h + 8)), 0, 1);
                if (falloff <= 0) { continue; }
                for (int k = 6; k < 9; k++) { part.items[i + k] *= 1 - .81 * falloff; }
            }
        }
        mesh.add(fracture);
        return mesh;
    }

    private void edge(GeneratedMesh mesh, String core, KitDoors.Opening wall, float[] a, float[] b, int lod) {
        double x = wall.along(a), y = wall.along(b), z = a[2], h = b[2];
        double dx = y - x, dz = h - z, length = Math.hypot(dx, dz);
        if (length < .001) { return; }
        double[] normal = { -.96 * dz / length, .28, .96 * dx / length };
        double e = wall.outward(a), f = wall.outward(b);
        // Texture along the cut and through the thickness of the panel.
        float[] p = wall.vertex(x, e, z, normal, WHITE, 1.56, 0, e / 8);
        float[] q = wall.vertex(y, f, h, normal, WHITE, 1.31, length / 8, f / 8);
        mesh.quad(core, p, q, wall.vertex(y, -4.04, h, normal, WHITE, .12, length / 8, -.51),
              wall.vertex(x, -4.04, z, normal, WHITE, .12, 0, -.51));
        if (lod < 2 && length > .5) {
            double chip = Math.min(length, 3.5) * (.32 + .16 * Math.sin(x * 3 + z));
            mesh.triangle(core, p, q, vertex(wall, x + .4 * dx + normal[0] * chip, (e + f) * .5 + .35,
                  z + .4 * dz + normal[2] * chip, FRONT, 1.35));
        }
        if (lod == 0 && dx < -3.8 && Math.abs(dz) < 2) {
            String beam = construction == BoardScene.Ruin.TIMBER ? BuildingRubble.TIMBER : BuildingRubble.STEEL;
            double start = x + dx * .4, at = e + (f - e) * .4, high = z + dz * .4;
            double end = start + 1.2 * Math.cos(start), low = high - Math.min(4, length * .65);
            mesh.quad(beam, vertex(wall, end, at + .5, low, FRONT, 1.3), vertex(wall, end + .56, at + .5, low + .3, FRONT, 1.6),
                  vertex(wall, start + .56, at, high + .1, FRONT, .58), vertex(wall, start, at, high, FRONT, .6));
        }
    }

    private static float[] vertex(KitDoors.Opening wall, double along, double out, double z, double[] normal, double shade) {
        return wall.vertex(along, out, z, normal, WHITE, shade, along / 12, -z / 12);
    }
}
