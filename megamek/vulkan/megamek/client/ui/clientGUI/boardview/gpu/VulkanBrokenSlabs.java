/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import org.megamek.render.math.Vector3;

/** Visible cross-section of a collapsed wing. The intact slabs still describe where units stand. */
record VulkanBrokenSlabs(List<Opening> openings, int pattern, BoardScene.Ruin construction) {
    /** Only the part of this seam that once joined two rooms can be torn away. */
    record Opening(int direction, int first, int end) { }

    static VulkanBrokenSlabs of(BoardScene scene, BoardScene.Tile tile) {
        var openings = new ArrayList<Opening>();
        var cover = tile.cover();
        for (int d = 0; d < 6; d++) {
            var other = scene.neighbor(tile, d);
            if (other == null) { continue; }
            int first = other.elevation() - tile.elevation();
            int count;
            if (cover.reference() != null) {
                if (!GpuAuthoredBuilding.missing(cover.reference(), other)) { continue; }
                count = other.cover().collapsedHeight();
            } else {
                if ((cover.exits() & 1 << d) == 0) { continue; }
                var lost = ConnectedKit.lostStoreys(other, d);
                if (lost == null) { continue; }
                first += Math.round(lost.elevation());
                count = Math.round(lost.height());
            }
            int end = Math.min(cover.height(), first + count);
            first = Math.max(0, first);
            if (end > first) { openings.add(new Opening(d, first, end)); }
        }
        return openings.isEmpty() ? null : new VulkanBrokenSlabs(List.copyOf(openings),
              BuildingRubble.pattern(tile.coords()), BoardScene.Ruin.building(cover.structure()));
    }

    /** The intact writer already holds the walking surface. Only re-cut levels exposed above the rubble. */
    boolean floor(GeneratedMesh mesh, VulkanMeshWriter writer, List<Vector3> top, List<Vector3> body,
          Area outline, int level, float z) {
        Area plan = null, slab = null;
        boolean cut = false;
        var edges = new ArrayList<Edge>(openings.size());
        for (var opening : openings) {
            if (level < opening.first() || level >= opening.end()) { continue; }
            if (plan == null) {
                slab = new Area(outline);
                plan = top == body ? slab : GpuBuildingInterior.area(top);
            }
            int d = opening.direction();
            var random = new SplittableRandom(0x5A17C0DEL + 119L * pattern + 37L * level + 1013L * d);
            var edge = fracture(plan, slab, d, random, level > opening.first());
            if (edge != null) { edges.add(edge); cut |= edge.cut(); }
        }
        if (edges.isEmpty()) { return false; }
        // Two sides can fail into the same corner. Place all loose parts after both cuts.
        for (var edge : edges) { debris(mesh, plan, edge, z); }
        if (cut) {
            top = GpuBuildingInterior.triangles(plan);
            body = plan == slab ? top : GpuBuildingInterior.triangles(slab);
            writer.clear();
            GpuBuildingInterior.floor(writer, top, body, slab, z);
        }
        String deck = construction == BoardScene.Ruin.TIMBER ? BuildingRubble.TIMBER : BuildingRubble.SLAB;
        String edge = BuildingRubble.debris(construction);
        float[] data = writer.vertices.items;
        for (int i = 0; i < writer.indices.size; i += 3) {
            boolean flat = data[writer.indices.items[i] * writer.stride() + 5] != 0;
            var face = mesh.triangles(flat ? deck : edge, 1);
            for (int k = 0; k < 3; k++) {
                int p = writer.indices.items[i + k] * writer.stride();
                float shade = flat ? (data[p + 5] > 0 ? .96f : .46f) : 1.32f;
                BuildingRubble.vertex(face, data[p], data[p + 1], data[p + 2],
                      data[p + 3], data[p + 4], data[p + 5], shade);
            }
        }
        return true;
    }

    private record Edge(double x, double y, double ux, double uy, double length, double centre,
          SplittableRandom random, boolean cut) { }

    private static Edge fracture(Area plan, Area slab, int d, SplittableRandom random, boolean cutSlab) {
        var a = KitOutline.hexCorner(d - 1);
        var b = KitOutline.hexCorner(d);
        double length = Math.hypot(b[0] - a[0], b[1] - a[1]);
        double ux = (b[0] - a[0]) / length, uy = (b[1] - a[1]) / length;
        // Walk clockwise. The right normal points into the surviving room.
        double centre = length * random.nextDouble(.23, .77);
        double width = random.nextDouble(8, 14);
        double depth = random.nextDouble(5.2, 10.5);
        var cut = new Path2D.Double();
        cut.moveTo(a[0] - uy, a[1] + ux);
        boolean exposed = false;
        for (double s = 1; s < length - 1; s += random.nextDouble(1.1, 3.8)) {
            double x = a[0] + ux * s, y = a[1] + uy * s;
            // A slab below a real wall stops short by CLEARANCE. A shared floor reaches the cut.
            double inset = GpuBuildingInterior.CLEARANCE * .5;
            boolean touches = plan.contains(x + uy * inset, y - ux * inset);
            exposed |= touches;
            double notch = Math.max(0, 1 - Math.abs(s - centre) / width);
            double loss = touches ? random.nextDouble(.15, 2.3) + depth * notch * random.nextDouble(.48, 1.1) : 0;
            cut.lineTo(x + uy * loss, y - ux * loss);
        }
        if (!exposed) { return null; }
        if (cutSlab) {
            cut.lineTo(b[0] - uy, b[1] + ux);
            cut.closePath();
            var lost = new Area(cut);
            plan.subtract(lost);
            if (slab != plan) { slab.subtract(lost); }
        }
        return new Edge(a[0], a[1], ux, uy, length, centre, random, cutSlab);
    }

    private void debris(GeneratedMesh mesh, Area plan, Edge edge, float z) {
        var random = edge.random();
        String beam = construction == BoardScene.Ruin.TIMBER ? BuildingRubble.TIMBER : BuildingRubble.STEEL;
        // A few snapped strips and loose chips collect behind the opening, never hanging over the void.
        for (int i = 0; i < 14; i++) {
            double s = i < 5 ? edge.centre() + random.nextDouble(-6, 6) : random.nextDouble(3, edge.length() - 3);
            double inset = random.nextDouble(2.2, 16);
            double x = edge.x() + edge.ux() * s + edge.uy() * inset;
            double y = edge.y() + edge.uy() * s - edge.ux() * inset;
            boolean strip = i == 0 || i == 5;
            float r = strip ? 3.4f : random.nextFloat(.42f, 2.25f);
            float w = r * (strip ? .09f : random.nextFloat(.27f, .78f));
            float room = (float) Math.hypot(r, w);
            if (!plan.contains(x - room, y - room, 2 * room, 2 * room)) { continue; }
            float half = strip ? .24f : r * random.nextFloat(.17f, .36f);
            String material = strip ? beam : BuildingRubble.debris(construction);
            var p = new Vector3((float) x, (float) y, z + half);
            BuildingRubble.shard(mesh, material, p, r, w, half, random.nextFloat() * 6.2831855f,
                  random.nextFloat(-.10f, .10f), random.nextFloat(-.12f, .12f));
        }
    }
}
