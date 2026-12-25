/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.gpu.GpuMaterialMaps.Layout;
import megamek.common.board.Coords;
import org.megamek.render.FloatArray;
import org.megamek.render.InstancePass;
import org.megamek.render.IntArray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanMaterials;

/** Solid sheets use the shared broken shoreline. Ground and road coats replay their original depth-tested draws. */
final class VulkanIce {
    record Plan(VulkanSurfaceMaps maps, VulkanMaterials.Cover grid, float[] parameters, int firstSheet, int[] coats) { }
    record Patch(Coords at, float[] vertices, int[] indices) {
        long bytes() { return 4L * (vertices.length + indices.length); }
    }

    private final List<Patch> patches = new ArrayList<>();

    List<Patch> collect(PreparedTerrain prepared, List<Coords> owners) {
        int first = patches.size();
        for (var at : owners) {
            var surface = prepared.surfaces().get(at);
            if (surface == null || !surface.tile.frozen() || !surface.tile.water()) {
                continue;
            }
            patches.add(new Sheet().build(surface));
        }
        return first == patches.size() ? List.of() : List.copyOf(patches.subList(first, patches.size()));
    }

    void append(List<Patch> saved) { patches.addAll(saved); }

    int vertexFloats() { return patches.stream().mapToInt(p -> p.vertices.length).reduce(0, Math::addExact); }
    int indexCount() { return patches.stream().mapToInt(p -> p.indices.length).reduce(0, Math::addExact); }

    void emit(VulkanWater.Sink sink) {
        for (var patch : patches) { sink.water(patch.at, patch.vertices, patch.indices, null); }
    }

    /** Once the plain tops are sorted, adjacent coats can share a single indexed indirect command range. */
    Plan prepare(BoardScene scene, GpuAssets assets, VulkanMaterials.Cover ground, int firstSheet,
          int firstRoad, int afterRoad, float[] instances, int[] commands, int[] jobs,
          VulkanSurfaceMaps.Palette previous) {
        var ranges = new IntArray();
        int run = -1;
        for (int draw = 0; draw < afterRoad; draw++) {
            int record = commands[draw * InstancePass.COMMAND_WORDS + 4] * InstancePass.INSTANCE_FLOATS;
            int id = (int) instances[record + 13] - 1;
            int mode = 0;
            // Masked draws are scatter. Their fourth lane belongs to the LOD selector.
            if (id >= 0 && jobs[draw * InstancePass.JOB_WORDS + 3] == 0) {
                var tile = scene.tiles().get(id);
                mode = coat(scene, tile, draw >= firstRoad);
            }
            if (mode != 0) {
                instances[record + 15] = mode;
                if (run < 0) { run = draw; }
            } else if (run >= 0) {
                ranges.add(run, draw);
                run = -1;
            }
        }
        if (run >= 0) { ranges.add(run, afterRoad); }
        if (ranges.isEmpty() && patches.isEmpty()) { return null; }

        var surface = new VulkanSurfaceMaps.Surface(assets.definition(GpuAssets.ICE), assets.iceCoverage(), 24,
              Layout.ICE, Layout.FLOES);
        var maps = VulkanSurfaceMaps.prepare(List.of(surface), previous);
        var noise = ground.noise().duplicate();
        ByteBuffer cells = null;
        if (!ranges.isEmpty()) {
            int length = 4 * scene.width() * scene.height();
            if (ground.hexes() != null) {
                cells = ground.hexes().slice(0, length);
            } else {
                cells = ByteBuffer.allocateDirect(length);
                cells.asIntBuffer().put(GpuBiomeSurface.table(scene).pixels());
            }
        }
        var grid = new VulkanMaterials.Cover(ground.size(), noise, scene.width(), scene.height(), cells, new float[0]);
        return new Plan(maps, grid, new float[] { surface.coverage(), BoardGeometry.hexScale() }, firstSheet,
              ranges.toArray());
    }

    private static int coat(BoardScene scene, BoardScene.Tile tile, boolean road) {
        if (tile.liquid().present() && !road && BoardBridge.feature(tile) == null) {
            if (tile.frozen()) {
                for (int d = 0; d < 6; d++) {
                    var land = scene.neighbor(tile, d);
                    if (land != null && land.frozen() && !land.liquid().present()
                          && land.elevation() == tile.elevation()) { return 1; }
                }
            }
            return 0;
        }
        return BoardIce.coat(scene, tile, road || tile.surface() == BoardScene.Surface.CONCRETE
              || BoardBridge.feature(tile) != null);
    }

    // The back edge shares positions and normals with the caps but has a separate material chart.
    private record Corner(Vector3 p, float u, float v) { }

    private static final class Sheet {
        private final FloatArray vertices = new FloatArray();
        private final IntArray order = new IntArray();
        private final Map<Vector3, Integer> slab = new IdentityHashMap<>();
        private final Vector3 normal = new Vector3(), edge = new Vector3();
        private Map<Vector3, BoardSurface.FrozenStream> stream;
        private boolean vacuum;
        private float bottom, palette;

        Patch build(BoardSurface surface) {
            stream = surface.frozenStream();
            vacuum = surface.tile.vacuumIce();
            bottom = surface.iceBottom();
            palette = WaterField.palette(surface.tile.liquid());
            if (surface.farHex() || surface.columns()) {
                // The distant fan is also the support plane. Classic keeps its own liquid artwork just below it.
                for (var f : surface.faces) {
                    if (f.finish() == BoardSurface.Finish.ICE) { triangle(f, 1, 1, surface.columns()); }
                }
            } else {
                for (var f : surface.iceSlab) { triangle(f, 1, 1, false); }
                for (var f : surface.iceBroken) { triangle(f, 1, 0, false); }
                for (var f : surface.iceLeads) { triangle(f, 0, 0, false); }
                for (var fall : surface.frozenFalls()) {
                    var fallNormals = BoardSurface.vertexNormals(fall.faces());
                    var corners = new HashMap<Corner, Integer>();
                    int offset = 0;
                    for (var f : fall.faces()) {
                        for (var point : List.of(f.a(), f.b(), f.c())) {
                            var corner = new Corner(point, fall.uv()[offset++], fall.uv()[offset++]);
                            var index = corners.putIfAbsent(corner, vertices.size / 16);
                            if (index != null) { order.add(index); }
                            else { vertex(point, fallNormals.get(point), corner.u, corner.v, 1, 1, 6, 0, 0); }
                        }
                    }
                }
            }
            return new Patch(surface.tile.coords(), vertices.toArray(), order.toArray());
        }

        private void triangle(BoardSurface.Face f, float solid, float interior, boolean lift) {
            normal.set(f.b()).sub(f.a()).crs(edge.set(f.c()).sub(f.a())).nor();
            float offset = lift ? GpuTilesetTerrain.LIQUID_LIFT * BoardGeometry.hexScale() : 0;
            for (var point : List.of(f.a(), f.b(), f.c())) {
                Integer previous = solid == 0 ? null : slab.get(point);
                if (previous != null && (normal.z > .9999f || interior == 1 && !stream.isEmpty())) {
                    order.add(previous);
                    continue;
                }
                if (interior == 1) { slab.put(point, vertices.size / 16); }
                var current = interior == 1 ? stream.get(point) : null;
                if (current != null) {
                    vertex(point, current.normal(), current.across(), current.along(), 1, 1, 3, offset, current.flow());
                } else {
                    // Only exposed sides of a lake can extend below the floating slab. A frozen stream is solid.
                    float depth = !vacuum && interior == 0 ? bottom - point.z : 0;
                    vertex(point, normal, depth, palette, solid, previous == null ? interior : 1, 3, offset, 0);
                }
            }
        }

        private void vertex(Vector3 p, Vector3 n, float u, float v, float solid, float weight, float mode, float lift,
              float flow) {
            order.add(vertices.size / 16);
            vertices.add(p.x, p.y, p.z + lift);
            vertices.add(n.x, n.y, n.z);
            vertices.add(u, v);
            vertices.add(solid, vacuum ? 0 : 1, 1 - flow, weight);
            vertices.add(mode, 0, 0, 0);
        }
    }
}
