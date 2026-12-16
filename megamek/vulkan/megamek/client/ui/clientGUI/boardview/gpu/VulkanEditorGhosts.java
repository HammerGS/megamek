/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import megamek.logging.MMLogger;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** A brush has one CPU build in flight. Only the current result can reach the command buffer. */
final class VulkanEditorGhosts implements AutoCloseable {
    private static final MMLogger LOGGER = MMLogger.create(VulkanEditorGhosts.class);
    private final VulkanShapes meshes, volumes, outlines;
    private final VulkanEditorPaint paint;
    private GpuEditorPreview.Data brush, built;
    private VulkanScene.Picking picking, installed;
    private CompletableFuture<Set<Coords>> pending;
    private Set<Coords> replacement = Set.of();

    VulkanEditorGhosts(VulkanShapes triangles, VulkanShapes outlines, VulkanDevice gpu, long cache) {
        paint = new VulkanEditorPaint(gpu, cache);
        this.outlines = outlines;
        volumes = triangles;
        // The tactical and battle marks retain streams 0–12, including in games with work under way.
        meshes = triangles.retained(13);
    }

    void update(VulkanScene.Picking board, GpuEditorPreview.Data next) {
        if (brush == next && picking == board) { return; }
        picking = board;
        brush = next;
        volumes.clear();
        if (next.routeBrush()) { return; }
        var tint = new Color(next.tint());
        var centerline = GpuEditorPreview.centerline(next.erase());
        float level = BoardGeometry.level();
        for (var part : next.standIns()) {
            float top = (part.high() + .06f) * level, bottom = part.low() * level;
            var at = part.coords();
            var centre = BoardGeometry.center(at, 0).add(0, 0, top);
            for (int e = 0; e < 6; e++) {
                var a = BoardGeometry.corner(at, 0, e).add(0, 0, top);
                var b = BoardGeometry.corner(at, 0, (e + 1) % 6).add(0, 0, top);
                triangle(volumes, centre, a, b, tint, .38f);
                if (top > bottom) {
                    var c = new Vector3(b.x, b.y, bottom);
                    triangle(volumes, a, b, c, tint, .28f);
                    triangle(volumes, a, c, new Vector3(a.x, a.y, bottom), tint, .28f);
                }
                if ((part.exits() & (1 << BoardGeometry.edgeDirection(e))) != 0) {
                    var edge = a.lerp(b, .5f);
                    var offset = new Vector3(edge).sub(centre).crs(Vector3.Z).nor().scl(.02f * BoardGeometry.width());
                    var u = new Vector3(centre).sub(offset);
                    var v = new Vector3(edge).sub(offset);
                    var w = edge.add(offset);
                    triangle(volumes, u, v, w, centerline, .9f);
                    triangle(volumes, u, w, new Vector3(centre).add(offset), centerline, .9f);
                }
            }
        }
    }

    /** Commit a replacement and suppress the old route in the same frame, never while the worker is busy. */
    Set<Coords> prepare(VulkanTarget target) {
        if (brush == null || brush == GpuEditorPreview.Data.NONE) { return Set.of(); }
        if (pending != null) {
            if (!pending.isDone()) { return Set.of(); }
            try { replacement = pending.join(); }
            catch (CompletionException failure) {
                meshes.clear();
                outlines.clear();
                paint.reset();
                LOGGER.warn(failure, "Could not prepare editor placement");
            }
            pending = null;
            if (built == brush && installed == picking) { paint.install(target); }
        }
        if (built != brush || installed != picking) {
            var data = built = brush;
            var board = installed = picking;
            meshes.clear();
            outlines.clear();
            paint.reset();
            replacement = Set.of();
            if (!data.objects().isEmpty() || !data.routes().isEmpty()) {
                pending = CompletableFuture.supplyAsync(() -> board.settings().call(() ->
                      new Builder(meshes, board, data).build()));
            }
        }
        return replacement;
    }

    void draw(VkCommandBuffer cmd, VulkanTarget target, float[] projection) {
        if (brush == null || brush == GpuEditorPreview.Data.NONE) { return; }
        volumes.ghost(cmd, target, projection, .4f);
        if (pending == null && built == brush && installed == picking) {
            meshes.ghost(cmd, target, projection, .22f);
            paint.draw(cmd, target, projection);
            outlines.draw(cmd, target, projection, 1, .33f, .3f, GpuBattleView.HOVER_OCCLUDED_ALPHA);
        }
    }

    @Override public void close() { paint.close(); }

    void clear() {
        brush = built = null;
        picking = installed = null;
    }

    private static void triangle(VulkanShapes target, Vector3 a, Vector3 b, Vector3 c, Color colour, float alpha) {
        target.triangle(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, colour.r, colour.g, colour.b, alpha);
    }

    /** Reuse the actual model, receiver, road and junction builders. No materials or device objects on the worker. */
    private final class Builder implements VulkanProps.Sink {
        private static final Color PAINT = new Color(.22f, .94f, .76f, 1), ERASE = new Color(1, .09f, .055f, 1);
        private final VulkanShapes target;
        private final VulkanScene.Picking board;
        private final GpuEditorPreview.Data brush;
        private final Map<RigidGlb.Data, VulkanModel> models = new IdentityHashMap<>();
        private final Set<Coords> emitted = new HashSet<>();
        private final Vector3 a = new Vector3(), b = new Vector3(), c = new Vector3(), normal = new Vector3();
        private final Color tint = new Color();
        private boolean erase;

        Builder(VulkanShapes target, VulkanScene.Picking board, GpuEditorPreview.Data brush) {
            this.target = target;
            this.board = board;
            this.brush = brush;
        }

        Set<Coords> build() {
            var scene = board.scene();
            var props = new VulkanProps(this, null);
            erase = brush.erase();
            int count = 0;
            for (var entry : brush.objects().entrySet()) {
                var at = entry.getKey();
                var tile = scene.tile(at);
                if (tile == null) { continue; }
                for (var feature : entry.getValue()) {
                    if (!GpuEditorPreview.objectGhost(tile, feature, erase)) { continue; }
                    if (++count > GpuEditorPreview.GHOSTS) {
                        target.clear();
                        outlines.clear();
                        paint.reset();
                        return Set.of();
                    }
                    if (feature.decoration() != null && feature.decoration().kind().equals("decal")) {
                        paint.add(board, at, feature.decoration(), colour(at));
                    } else { props.preview(at, feature); }
                }
            }
            if (count > 0) { props.decorations(scene, board.surfaces(), board.bridges(), board.buildings()); }
            if (brush.routes().isEmpty()) { return Set.of(); }
            var tiles = new ArrayList<>(scene.tiles());
            brush.routes().forEach((at, tile) -> tiles.set(at.getX() * scene.height() + at.getY(), tile));
            var change = GpuTerrain.compare(scene, scene.withTiles(tiles), List.copyOf(brush.routes().keySet()),
                  TerrainLod.FULL, board.settings(), false);
            emitted.clear();
            erase = false;
            routes(change.shown(), change.changed());
            erase = true;
            routes(change.was(), change.changed().stream().filter(at -> !emitted.contains(at)).toList());
            return Set.copyOf(emitted);
        }

        private Color colour(Coords at) { return erase || brush.stubs().contains(at) ? ERASE : PAINT; }

        private void routes(GpuTerrain.RouteSide side, List<Coords> cells) {
            if (cells.isEmpty()) { return; }
            var prepared = side.prepared();
            var props = new VulkanProps(this, null);
            props.preview(side.scene(), prepared, cells);
            props.decorations(side.scene(), board.surfaces(), prepared.bridgeShapes(), board.buildings());
            for (var at : cells) {
                var bounds = brush.erase() && erase ? new BoundingBox().inf() : null;
                var bridge = prepared.bridgeShapes().get(at);
                if (bridge != null) {
                    for (var face : bridge.facets()) {
                        triangle(target, face.a(), face.b(), face.c(), colour(at), .55f);
                        if (bounds != null) { bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
                    }
                    emitted.add(at);
                }
                for (var coat : GpuTerrain.coats(side, at)) {
                    for (var face : coat.triangles()) {
                        triangle(target, face.a(), face.b(), face.c(), colour(at), .55f);
                        if (bounds != null) { bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
                        emitted.add(at);
                    }
                }
                if (bounds != null && bounds.isValid()) { outline(bounds); }
            }
        }

        private void outline(BoundingBox box) {
            for (int i = 0; i < 8; i++) {
                float x = (i & 1) == 0 ? box.min.x : box.max.x;
                float y = (i & 2) == 0 ? box.min.y : box.max.y;
                float z = (i & 4) == 0 ? box.min.z : box.max.z;
                if ((i & 1) == 0) { outlines.line(x, y, z, box.max.x, y, z, 1); }
                if ((i & 2) == 0) { outlines.line(x, y, z, x, box.max.y, z, 1); }
                if ((i & 4) == 0) { outlines.line(x, y, z, x, y, box.max.z, 1); }
            }
        }

        private Vector3 point(Vector3 p, VulkanModel mesh, int i, Matrix4 pose) {
            int j = mesh.indices()[i] * RigidGlb.STRIDE;
            var xyz = mesh.vertices();
            return p.set(xyz[j], xyz[j + 1], xyz[j + 2]).mul(pose);
        }

        private void emit(Coords at, VulkanModel mesh, Matrix4 pose) {
            emitted.add(at);
            if (brush.erase() && erase) { outline(new BoundingBox(mesh.box()).mul(pose)); }
            var colour = colour(at);
            for (int i = 0; i < mesh.indices().length; i += 3) {
                point(a, mesh, i, pose);
                point(b, mesh, i + 1, pose);
                point(c, mesh, i + 2, pose);
                normal.set(b).sub(a).crs(c.x - a.x, c.y - a.y, c.z - a.z).nor();
                float light = .48f + .52f * Math.max(0, normal.dot(-.4f, .3f, .84f));
                triangle(target, a, b, c, tint.set(colour).mul(light), .4f);
            }
        }

        @Override public void add(Coords at, RigidGlb.Data data, Matrix4 pose, boolean baked, int mask) {
            if (mask != 0 && (mask & VulkanLod.display(VulkanLod.NEAR)) == 0) { return; }
            emit(at, models.computeIfAbsent(data, key -> baked ? VulkanModel.baked(key) : VulkanModel.from(key)), pose);
        }
        @Override public void add(Coords at, VulkanModel.Parts parts, Matrix4 pose, int mask) {
            if (mask != 0 && (mask & VulkanLod.display(VulkanLod.NEAR)) == 0) { return; }
            if (parts.solid() != null) { emit(at, parts.solid(), pose); }
            if (parts.glass() != null) { emit(at, parts.glass(), pose); }
        }
        @Override public BoundingBox localBounds(RigidGlb.Data data) {
            return models.computeIfAbsent(data, VulkanModel::from).box();
        }
        @Override public VulkanModel unique(Coords at, RigidGlb.Data data, Matrix4 pose, int mask) {
            if ((mask & VulkanLod.display(VulkanLod.NEAR)) == 0) { return null; }
            var mesh = VulkanModel.baked(data);
            emit(at, mesh, pose);
            return mesh;
        }
        @Override public void flag(Coords at, BoardDecoration object, Matrix4 pose,
              Map<Coords, BoardTacticalGeometry.Surface> terrain) {
            add(at, VulkanEditorPreviews.flag(), pose, false, 0);
        }
        @Override public void tree(Coords at, String species, VulkanModel[] levels, Matrix4 pose, BoundingBox bounds) {
            emit(at, levels[0], pose);
        }
        @Override public void glass(Coords at, RigidGlb.Data data, Matrix4 pose) { add(at, data, pose, true, 0); }
        @Override public void authored(GpuAuthoredBuilding.Layout layout, Matrix4 pose, VulkanModel shell,
              List<Vector3> roof, VulkanModel floors) { }
        @Override public void beginObjects() { }
        @Override public void object(Coords at, BoardDecoration object, Matrix4 pose) { }
        @Override public void endObjects() { }
        @Override public void beginStructure(BoardScene.Feature feature) { }
        @Override public void endStructure(Coords owner) { }
    }
}
