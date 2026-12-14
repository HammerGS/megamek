/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.BoardDecalArt;
import megamek.common.board.Coords;

/** Project board paint once on the loading thread. Every receiving hex keeps its existing colour order. */
final class VulkanDecals {
    /** Weld only a recipient's own vertices. The board can reserve the final arena exactly, before packing roads. */
    record Mesh(Coords at, float[] vertices, int[] indices, BoundingBox box) { }
    private record Layer(int slot, VulkanModel.Material material) { }

    final List<Mesh> meshes = new ArrayList<>();
    private final Map<String, Layer> layers = new LinkedHashMap<>();
    int vertexFloats;
    int indexCount;

    void materials(List<VulkanModel.Material> destination) {
        for (var layer : layers.values()) { destination.add(layer.material()); }
    }

    int[] slots(VulkanTextures textures) {
        var result = new int[layers.size()];
        for (var layer : layers.values()) { result[layer.slot()] = textures.layer(layer.material()); }
        return result;
    }

    private static final class Writer {
        private final FloatArray vertices = new FloatArray();
        private final IntArray indices = new IntArray();
        private final GeneratedMesh.Welder welded = new GeneratedMesh.Welder(vertices, 16);
        private final BoundingBox box = new BoundingBox().inf();
        private final Vector3 normal = new Vector3(), edge = new Vector3();
        private final float lift = BoardDecals.paintLift();
        private int raised;

        void draw(BoardDecals.Stamp stamp, List<BoardSurface.Face> faces, Layer layer, Color tint, float repeat) {
            var object = stamp.object();
            raised = "ground".equals(object.placement().receiver().terrain()) ? 0 : 1;
            var uv = repeat > 0 ? null : BoardDecals.paintUv(object);
            double x = BoardGeometry.centerX(stamp.owner()) + object.x() * BoardGeometry.width();
            double y = BoardGeometry.centerY(stamp.owner()) + object.y() * BoardGeometry.height();
            for (var face : faces) {
                normal.set(face.b()).sub(face.a()).crs(edge.set(face.c()).sub(face.a())).nor();
                point(face.a(), x, y, uv, layer, tint, repeat);
                point(face.b(), x, y, uv, layer, tint, repeat);
                point(face.c(), x, y, uv, layer, tint, repeat);
            }
        }

        private void point(Vector3 p, double x, double y, BoardDecals.PaintUv uv, Layer layer, Color tint, float repeat) {
            float u = uv == null ? p.x / repeat : uv.u(p.x - x, p.y - y);
            float v = uv == null ? -p.y / repeat : uv.v(p.x - x, p.y - y);
            vertices.add(p.x, p.y, p.z + lift);
            vertices.add(normal.x, normal.y, normal.z);
            vertices.add(u, v);
            vertices.add(tint.r, tint.g, tint.b, tint.a);
            vertices.add(layer.material().roughness(), raised, uv == null ? -2 : -1, layer.slot());
            indices.add(welded.weldLast());
            box.ext(p.x, p.y, p.z + lift);
        }

        void finish(Coords at, VulkanDecals target) {
            if (indices.isEmpty()) { return; }
            target.meshes.add(new Mesh(at, vertices.toArray(), indices.toArray(), new BoundingBox(box)));
            target.vertexFloats = Math.addExact(target.vertexFloats, vertices.size);
            target.indexCount = Math.addExact(target.indexCount, indices.size);
            vertices.clear();
            indices.clear();
            welded.clear();
            box.inf();
        }
    }

    void collect(GpuAssets assets, Map<Coords, List<BoardDecals.Stamp>> paint,
          Map<Coords, BoardTacticalGeometry.Surface> terrain, Map<Coords, BoardBridge.Shape> bridges,
          List<VulkanBuildingPick> buildings, VulkanEditorObjects.Builder editor) {
        if (paint.isEmpty()) { return; }
        var supports = new HashMap<Coords, List<VulkanBuildingPick>>();
        for (var part : buildings) {
            if (paint.containsKey(part.owner()) && !"ground".equals(part.receiver())) {
                supports.computeIfAbsent(part.owner(), ignored -> new ArrayList<>()).add(part);
            }
        }
        // Stable texture slots, vertex offsets and indirect commands across editor rebuilds.
        var recipients = new ArrayList<>(paint.keySet());
        recipients.sort(java.util.Comparator.comparingInt(Coords::getX).thenComparingInt(Coords::getY));
        var writer = new Writer();
        for (var at : recipients) {
            var surface = terrain.get(at);
            if (surface == null) { continue; }
            var receivers = new HashMap<String, List<BoardSurface.Face>>();
            for (var stamp : paint.get(at)) {
                var object = stamp.object();
                var raised = receivers.computeIfAbsent(object.placement().receiver().terrain(),
                      name -> BoardDecals.receivers(name, surface.faces(), bridges.get(at),
                            out -> addFaces(name, supports.get(at), out)));
                if (raised.isEmpty()) { continue; }
                var projected = BoardDecals.project(stamp.owner(), at, raised, object);
                if (projected.isEmpty()) { continue; }
                var image = layers.computeIfAbsent(object.asset(), this::image);
                if (image == null) { continue; }
                String base = BoardDecalArt.footprint(object.asset()).fill();
                if (base != null) {
                    var fill = layers.computeIfAbsent(base, key -> new Layer(layers.size(), VulkanScene.boardMaterial(key)));
                    writer.draw(stamp, projected, fill, Color.WHITE, BoardRelief.detailMetres(1) * assets.roadCoverage(base));
                }
                String color = object.colours().slot(0);
                writer.draw(stamp, projected, image, color == null ? Color.WHITE : Color.valueOf(color), 0);
                if (editor != null && !BoardFeatures.terrainOwned(object)) { editor.paint(stamp, projected); }
            }
            writer.finish(at, this);
        }
    }

    private Layer image(String id) {
        var file = BoardDecalArt.image(id);
        if (!file.isFile()) { return null; }
        String path = file.toPath().toAbsolutePath().normalize().toString();
        var picture = new RigidGlb.Image(path, null, path, GL20.GL_LINEAR_MIPMAP_LINEAR, GL20.GL_LINEAR,
              GL20.GL_CLAMP_TO_EDGE, GL20.GL_CLAMP_TO_EDGE);
        var material = new VulkanModel.Material(id, new float[] { 1, 1, 1, 1 }, .86f, 0, 0, picture, null, null, null,
              0, true, false);
        return new Layer(layers.size(), material);
    }

    private static void addFaces(String receiver, List<VulkanBuildingPick> parts, List<BoardSurface.Face> result) {
        if (parts == null) { return; }
        var a = new Vector3();
        var b = new Vector3();
        var c = new Vector3();
        for (var part : parts) {
            if (!receiver.equals(part.receiver())) { continue; }
            var mesh = part.shell();
            for (int i = 0; i < mesh.indices().length; i += 3) {
                mesh.vertex(i, a).mul(part.transform());
                mesh.vertex(i + 1, b).mul(part.transform());
                mesh.vertex(i + 2, c).mul(part.transform());
                if (BoardDecals.upward(a, b, c)) {
                    result.add(new BoardSurface.Face(a.cpy(), b.cpy(), c.cpy(), BoardSurface.Finish.TOP));
                }
            }
        }
    }
}
