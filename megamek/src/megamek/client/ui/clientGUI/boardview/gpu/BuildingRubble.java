/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import megamek.common.board.Coords;
import org.megamek.render.FloatArray;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** The exposed slab, torn perimeter and fallen floors of a modular building, in the kit's own frame. */
record BuildingRubble(String kit, float scale, int links, int floors, int pattern, String storey, String paint,
      boolean ground, BoardScene.Ruin construction) {
    static final int LODS = 3;
    static final String FINISH_PREFIX = "scenery/rubble-";
    static final String SLAB = FINISH_PREFIX + "slab", CONCRETE = FINISH_PREFIX + "debris-concrete";
    static final String TIMBER = FINISH_PREFIX + "timber", STEEL = FINISH_PREFIX + "steel";

    static String debris(BoardScene.Ruin construction) {
        return switch (construction) {
            case TIMBER -> FINISH_PREFIX + "debris-timber";
            case MASONRY -> FINISH_PREFIX + "debris-masonry";
            case CONCRETE -> CONCRETE;
            default -> throw new IllegalStateException("No rubble for " + construction);
        };
    }

    static BuildingRubble layout(BoardScene.Feature feature, Coords owner) {
        // Bound the number of distinct piles in a destroyed city. Adjacent cells still break differently.
        var kit = GpuBuilding.kit(feature.asset(), feature.footprintScale());
        long seed = GpuBuilding.seed(owner, feature.asset());
        int standing = Math.round(feature.elevation());
        int lost = Math.round(feature.height());
        var original = GpuBuilding.select(kit.roles(), standing + lost, seed);
        return new BuildingRubble(feature.asset(), feature.footprintScale(), feature.connections(),
              Math.clamp(lost, 1, 4), pattern(owner), original.get(standing), feature.colours().slot(0), standing == 0,
              feature.ruin());
    }

    static int pattern(Coords owner) {
        int x = owner.getX(), y = owner.getY();
        // Neighbours and the two-hex spacing of street blocks advance different parts of the sequence.
        return (5 * x + 7 * y + x / 2 + y / 2 + (x >> 3) * 3 + (y >> 3) * 5) & 15;
    }

    RigidGlb.Data model(int lod) {
        var materials = new RigidGlb.Data();
        var mesh = new GeneratedMesh(lod);
        generate(mesh, materials);
        return GeneratedMesh.kit(materials, Map.of("ruin", mesh));
    }

    /** Keep raw triangles for consumers that weld directly into their final vertex format. */
    void generate(GeneratedMesh mesh, RigidGlb.Data materials) {
        var plan = GpuBuilding.footprint(kit, scale, links);
        int lod = mesh.lod;
        if (plan == null) { throw new IllegalArgumentException("Missing building footprint " + kit); }
        var damage = new SplittableRandom(0x51AB5EEDL + pattern * 73L + links * 97L
              + storey.hashCode() + kit.hashCode() * 31L);
        var source = facade(mesh, plan, damage);
        // The same floor polygons meet at open sides and wrap re-entrant corners. A convex hull here
        // would spread debris across the sidewalk or close an alley between two connected wings.
        double area = 0;
        for (var polygon : plan.floors()) {
            mesh.slab(FINISH_PREFIX + "fines", polygon, -.42, .16, false);
            int depth = lod == 0 ? 3 : 2;
            double[] a = polygon.getFirst();
            for (int i = 2; i < polygon.size(); i++) {
                var b = polygon.get(i - 1);
                var c = polygon.get(i);
                area += .5 * Math.abs((b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1]));
                bed(mesh, plan, a, b, c, depth);
            }
        }
        // Generate the same major fragments at every distance. Only the smallest debris drops out.
        int pieces = Math.round((float) area / (lod == 0 ? 26 : lod == 1 ? 85 : 240));
        for (int i = 0; i < pieces; i++) {
            scatter(mesh, plan, damage, i, i < area / 230 ? 2 : i < area / 70 ? 1 : 0);
        }
        if (ground && lod < 2) { spill(mesh, plan); }
        materials.id = "building-ruin-" + pattern;
        mesh.materials(materials, source.boardUVs);
        for (String material : mesh.parts.keySet()) {
            if (!source.surfaces.containsKey(material)) { continue; }
            if (source.alphaTests.containsKey(material)) {
                materials.alphaTests.put(material, source.alphaTests.get(material));
                materials.blends.remove(material);
            }
            // A distant baked facade may share one material for its wall and its powered windows.
            materials.emissions.put(material, RigidGlb.Emission.OFF);
        }
    }

    private static double room(GeneratedKit.Footprint plan, double x, double y) {
        double room = KitOutline.insideHex(x, y) / KitOutline.R;
        for (var wall : plan.walls()) {
            double dx = wall.q()[0] - wall.p()[0], dy = wall.q()[1] - wall.p()[1];
            double px = x - wall.p()[0], py = y - wall.p()[1];
            double t = Math.clamp((px * dx + py * dy) / Math.max(1e-8, dx * dx + dy * dy), 0, 1);
            room = Math.min(room, Math.sqrt((px - t * dx) * (px - t * dx) + (py - t * dy) * (py - t * dy)));
        }
        return room;
    }

    private float height(double x, double y, double room) {
        // Grade down to a thin, exposed slab at the actual wall line, including recessed and square lots.
        double edge = Math.clamp(room / (8 + 2 * Math.cos(pattern + x * .22 - y * .12)), 0, 1);
        return .16f + (float) (edge * Math.max(.08, 1.38 + floors * 1.04
              + 1.93 * Math.sin(.13 * x + .078 * y + pattern) + 1.16 * Math.cos(.24 * y - .11 * x)
              + .61 * Math.sin(.53 * x - .41 * y)));
    }

    private Vector3 surface(GeneratedKit.Footprint plan, double[] p) {
        return new Vector3((float) p[0], (float) p[1], height(p[0], p[1], room(plan, p[0], p[1])));
    }

    private void bed(GeneratedMesh mesh, GeneratedKit.Footprint plan, double[] a, double[] b, double[] c, int detail) {
        if (detail > 0) {
            var ab = KitOutline.lerp(a, b, .5);
            var bc = KitOutline.lerp(b, c, .5);
            var ca = KitOutline.lerp(c, a, .5);
            bed(mesh, plan, a, ab, ca, detail - 1);
            bed(mesh, plan, b, bc, ab, detail - 1);
            bed(mesh, plan, c, ca, bc, detail - 1);
            bed(mesh, plan, ab, bc, ca, detail - 1);
            return;
        }
        face(mesh, debris(construction), surface(plan, a), surface(plan, b), surface(plan, c), null);
    }

    /** Ground-level chips can tumble over the broken sill. Stay inside the lot even if it is rotated. */
    private void spill(GeneratedMesh mesh, GeneratedKit.Footprint plan) {
        var random = new SplittableRandom(0x51DE + pattern);
        for (var wall : plan.walls()) {
            var n = KitOutline.normal(wall.p(), wall.q());
            double centre = random.nextDouble();
            int chips = (int) (wall.length() * random.nextDouble(.3, .95));
            for (int i = 0; i < chips; i++) {
                var p = KitOutline.lerp(wall.p(), wall.q(), Math.clamp(centre + random.nextDouble(-.4, .4), .01, .99));
                double reach = random.nextDouble();
                float r = (float) ((1 - reach) * 2.5 + random.nextDouble(.2, .9));
                float x = (float) (p[0] + n[0] * (reach * 7 - 1));
                float y = (float) (p[1] + n[1] * (reach * 7 - 1));
                float angle = random.nextFloat() * 6.2831855f;
                if (Math.hypot(x, y) + r * 1.2 > KitOutline.H || mesh.lod == 1 && r < 1.65f) { continue; }
                shard(mesh, i % 3 == 0 && construction != BoardScene.Ruin.TIMBER ? SLAB : debris(construction),
                      new Vector3(x, y, .15f), r, .59f * r,
                      .29f * r, angle, .19f, -.15f);
            }
        }
    }

    /** Cut the actual lost storey, including its cladding, piers and window surrounds. No powered panes survive. */
    private RigidGlb.Data facade(GeneratedMesh mesh, GeneratedKit.Footprint plan, SplittableRandom damage) {
        var building = GpuBuilding.kit(kit, scale);
        int lod = Math.min(mesh.lod, building.lods().size() - 1);
        var source = building.lods().get(lod);
        int[] reach = new int[6];
        for (int d = 0; d < 6; d++) { reach[d] = (links >> d) & 1; }
        var selected = List.of(storey, GpuBuilding.select(building.roles(), 1, 0).getLast());
        var shell = new GeneratedMesh(lod);
        for (var part : ConnectedKit.placements(building, lod, selected, reach, 0, false)) {
            if (part.level() == 0) {
                shell.placed(source, building.node(lod, part.node()), part.matrix());
            }
        }
        // Cut different bays of the actual storey. With no perimeter (a surrounded cell) only floors fell.
        List<KitOutline.Wall> walls = new ArrayList<>();
        for (var wall : plan.walls()) {
            if (wall.length() >= 6) { walls.add(wall); }
        }
        if (walls.isEmpty()) { return source; }
        var panels = new ArrayList<Panel>();
        int first = damage.nextInt(walls.size());
        var anchor = walls.get(first);
        var across = walls.get((first + walls.size() / 2) % walls.size());
        var beside = walls.get((first + 1) % walls.size());
        boolean split = anchor != across;
        switch (pattern & 3) {
            case 0 -> { // The whole shell pancaked. No vertical face.
                panels.add(new Panel(anchor, damage, 0, false));
                if (split) { panels.add(new Panel(across, damage, 0, false)); }
            }
            case 1 -> { // Separate posts stand with their infill torn out.
                panels.add(new Panel(anchor, damage, 10 + damage.nextFloat() * 7, true));
                if (split) { panels.add(new Panel(across, damage, 5 + damage.nextFloat() * 8, true)); }
                if (walls.size() >= 3) { panels.add(new Panel(beside, damage, 0, false)); }
            }
            case 2 -> { // Part of one side still stands.
                panels.add(new Panel(anchor, damage, 9 + damage.nextFloat() * 8, false));
                if (split) { panels.add(new Panel(across, damage, 0, false)); }
            }
            default -> { // Opposite bays failed at different heights.
                panels.add(new Panel(anchor, damage, 12 + damage.nextFloat() * 5, false));
                if (split) { panels.add(new Panel(across, damage, 5 + damage.nextFloat() * 5, false)); }
                if (walls.size() >= 3) { panels.add(new Panel(beside, damage, 0, false)); }
            }
        }
        var tint = paint == null ? Color.WHITE : GpuColor.linear(Color.valueOf(paint));
        int stride = RigidGlb.STRIDE;
        for (var entry : shell.parts.entrySet()) {
            String material = entry.getKey();
            if (material.endsWith(GeneratedMesh.BUILDING_FLOOR) || material.contains("glass")
                  || source.emissions.get(material) == RigidGlb.Emission.BLINK) { continue; }
            var part = entry.getValue();
            boolean painted = source.buildingPaint.contains(material);
            for (int i = 0; i < part.size; i += 3 * stride) {
                float[] data = part.items;
                float top = Math.max(data[i + 2], Math.max(data[i + 2 + stride], data[i + 2 + stride * 2]));
                if (top < .75f) { continue; } // The intact sidewalk belongs below, never on the broken roof.
                List<float[]> triangle = null;
                for (var panel : panels) {
                    if (!panel.touches(data, i)) { continue; }
                    if (triangle == null) {
                        triangle = List.of(Arrays.copyOfRange(data, i, i + stride),
                              Arrays.copyOfRange(data, i + stride, i + 2 * stride),
                              Arrays.copyOfRange(data, i + 2 * stride, i + 3 * stride));
                        for (var v : triangle) {
                            float dust = Math.clamp(.48f + v[2] * .048f, .48f, .96f);
                            v[6] *= dust * (painted ? tint.r : 1);
                            v[7] *= dust * (painted ? tint.g : 1);
                            v[8] *= dust * (painted ? tint.b : 1);
                        }
                    }
                    panel.cut(material, triangle);
                }
            }
        }
        for (var panel : panels) { mesh.placed(panel.section, panel.frame); }
        return source;
    }

    /** A clipped stretch of the building, either buckling on its foot or fallen inwards, cladding up. */
    private final class Panel {
        private final GeneratedMesh section = new GeneratedMesh();
        private final Matrix4 frame;
        private final float x, y, nx, ny, peak, slope;
        private final double half;

        Panel(KitOutline.Wall wall, SplittableRandom damage, float standing, boolean post) {
            var normal = KitOutline.normal(wall.p(), wall.q());
            nx = (float) normal[0];
            ny = (float) normal[1];
            half = post ? 1.4 + damage.nextDouble() * 1.5 : wall.length() * (.25 + .21 * damage.nextDouble());
            var start = half / wall.length();
            var centre = KitOutline.lerp(wall.p(), wall.q(), start + (1 - 2 * start) * damage.nextDouble());
            x = (float) centre[0];
            y = (float) centre[1];
            peak = standing > 0 ? standing : 13 + damage.nextFloat() * 4;
            slope = damage.nextFloat() - .5f;
            float inset = standing > 0 ? 0 : 2 + 4 * damage.nextFloat();
            float rise = standing > 0 ? 0 : height(x, y, inset) + damage.nextFloat() * 1.5f;
            float angle = standing > 0 ? damage.nextFloat() * 14 : 57 + damage.nextFloat() * 22;
            frame = new Matrix4().setToTranslation(x - nx * inset, y - ny * inset, rise)
                  .rotate(-ny, nx, 0, -angle).translate(-x, -y, 0);
        }

        double depth(double u, double v) { return (u - x) * nx + (v - y) * ny; }

        boolean touches(float[] data, int start) {
            for (int i = start; i < start + 3 * RigidGlb.STRIDE; i += RigidGlb.STRIDE) {
                if (depth(data[i], data[i + 1]) >= -3.2) { return true; }
            }
            return false;
        }

        void cut(String material, List<float[]> triangle) {
            var piece = GeneratedMesh.clipBy(triangle, v -> depth(v[0], v[1]) + 3.2);
            if (piece.isEmpty()) { return; }
            piece = GeneratedMesh.clipBy(piece, v -> half + (v[0] - x) * ny - (v[1] - y) * nx - .075 * v[2]);
            piece = GeneratedMesh.clipBy(piece, v -> half - (v[0] - x) * ny + (v[1] - y) * nx - .037 * v[2]);
            section.polygon(material, GeneratedMesh.clipBy(piece, v -> peak - v[2]
                  + slope * ((v[0] - x) * ny - (v[1] - y) * nx) + .48 * Math.sin(v[0] + v[1])));
        }
    }

    private void scatter(GeneratedMesh mesh, GeneratedKit.Footprint plan, SplittableRandom random, int index, int size) {
        // Keep every fragment in its floor polygon. This also keeps raised ruins clear of adjacent roofs.
        for (int attempt = 0; attempt < 8; attempt++) {
            float x = (float) ((random.nextFloat() * 2 - 1) * KitOutline.R);
            float y = (float) ((random.nextFloat() * 2 - 1) * KitOutline.H);
            if (!inside(plan.floors(), x, y)) { continue; }
            double room = room(plan, x, y);
            float span = size == 2 ? 7.5f : size == 1 ? 3.7f : 1.65f;
            float radius = (float) Math.min(room * .8, (.65f + random.nextFloat() * .5f) * span);
            if (radius < .45f) { continue; }
            boolean timber = construction == BoardScene.Ruin.TIMBER;
            boolean beam = timber ? index % 3 == 0 : index % 7 == 3;
            float width = radius * (beam ? .07f : .30f + random.nextFloat() * .42f);
            float depth = Math.min(beam ? .4f : .88f, radius * (size > 0 ? .17f : .42f));
            String finish = beam ? (timber ? TIMBER : STEEL) : size == 2 && !timber ? SLAB
                  : construction == BoardScene.Ruin.MASONRY && index % 3 == 0 ? FINISH_PREFIX + "brick"
                  : debris(construction);
            float tilt = random.nextFloat() * 1.2f - .6f;
            var centre = new Vector3(x, y, height(x, y, room) + radius * .07f);
            shard(mesh, finish, centre, radius, width, depth, random.nextFloat() * 6.2831855f, tilt, tilt * .67f);
            return;
        }
    }

    private static boolean inside(List<List<double[]>> floors, float x, float y) {
        for (var polygon : floors) {
            boolean found = false;
            double[] a = polygon.getLast();
            for (double[] b : polygon) {
                if ((a[1] > y) != (b[1] > y) && x < a[0] + (y - a[1]) * (b[0] - a[0]) / (b[1] - a[1])) {
                    found = !found;
                }
                a = b;
            }
            if (found) { return true; }
        }
        return false;
    }

    /** Split one corner from a pitched slab. Cast shadows and lit edges use the same sheared outline. */
    static void shard(GeneratedMesh mesh, String material, Vector3 centre, float rx, float ry,
          float half, float angle, float pitch, float roll) {
        float c = (float) Math.cos(angle), s = (float) Math.sin(angle);
        var right = new Vector3(c, s, pitch).scl(rx);
        var up = new Vector3(-s, c, roll).scl(ry);
        var p = centre.cpy().sub(right).sub(up).add(0, 0, half);
        var q = centre.cpy().add(right).sub(up).add(0, 0, half);
        var r = q.cpy().mulAdd(up, material.equals(STEEL) || material.equals(TIMBER) ? 2 : 1.25f);
        var t = p.cpy().mulAdd(up, 2);
        var cut = t.cpy().mulAdd(right, 1.42f);
        face(mesh, material, p, q, r, cut);
        face(mesh, material, p, cut, t, null);
        String side = material.equals(SLAB) ? CONCRETE : material;
        Vector3 prev = t;
        for (var next : new Vector3[] { p, q, r, cut, t }) {
            face(mesh, side, prev.cpy().sub(0, 0, half * 2), next.cpy().sub(0, 0, half * 2), next, prev);
            prev = next;
        }
    }

    private static void face(GeneratedMesh mesh, String material, Vector3 a, Vector3 b, Vector3 c, Vector3 d) {
        var n = b.cpy().sub(a).crs(c.cpy().sub(a));
        if (n.len2() < 1e-10f) { return; }
        n.nor();
        var target = mesh.triangles(material, d == null ? 1 : 2);
        vertex(target, a, n);
        vertex(target, b, n);
        vertex(target, c, n);
        if (d != null) {
            vertex(target, a, n);
            vertex(target, c, n);
            vertex(target, d, n);
        }
    }

    private static void vertex(FloatArray target, Vector3 p, Vector3 n) {
        vertex(target, p.x, p.y, p.z, n.x, n.y, n.z, .56f + .44f * Math.clamp(p.z / 4, 0, 1));
    }

    /** Slab faces and their broken pieces share the same texture scale and projection. */
    static void vertex(FloatArray target, float x, float y, float z, float nx, float ny, float nz, float shade) {
        boolean floor = Math.abs(nz) > .65f;
        float u = floor ? x : x * ny - y * nx;
        float v = floor ? y : z;
        target.add(x, y, z);
        target.add(nx, ny, nz);
        target.add(shade, shade, shade, 1);
        target.add(u / 18, -v / 18);
    }
}
