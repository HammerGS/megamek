/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanLayerAtlas;
import org.megamek.render.vulkan.VulkanMaterials;

/** Ground marks survive a terrain rebuild, but never a new board generation. Owned by one render session. */
final class VulkanDamage implements AutoCloseable {
    final GpuGroundDamage ground = new GpuGroundDamage();
    final Consumer<GpuGroundDamage.Impact> impacts = this::impact;
    final Consumer<GpuGroundDamage.Scorch> scorches = this::scorch;
    private final GpuScarPainter surfaces = new GpuScarPainter(ground);
    private static final int ENTRY = 5;
    private static final int[] EMPTY = new int[0];
    private int[] directory = EMPTY;
    private final VulkanDevice gpu;
    private VulkanLayerAtlas atlas;
    private final float[] parameters = new float[24];
    private VulkanScene.Picking picking;

    VulkanDamage(VulkanDevice gpu) {
        this.gpu = gpu;
    }

    void install(VulkanScene.Picking picking) {
        this.picking = picking;
        ground.update(picking.scene(), gpu.maxImageArrayLayers());
        if (ground.tileCount() == 0) {
            surfaces.clear();
            directory = EMPTY;
        }
    }

    /** Board changes are applied after the previous installation's submissions retire. */
    void reset() {
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
        surfaces.clear();
        directory = EMPTY;
        ground.dispose();
        picking = null;
    }

    void detach() { picking = null; }

    boolean painting() { return ground.pending() || surfaces.pending(); }

    void advance(float seconds) { ground.advance(seconds); }

    boolean acceptsImpacts() { return picking != null && !picking.classic(); }

    void impact(GpuGroundDamage.Impact impact) {
        ground.impact(picking.scene(), impact, picking.surfaces()::get, surfaces::add);
    }

    void scorch(GpuGroundDamage.Scorch scorch) { ground.scorch(scorch); }

    private record Wall(GpuSurfaceScars.Receiver receiver, List<BoardSurface.Face> faces)
          implements GpuScarPainter.Triangles {
        @Override public int size() { return faces.size() * 3; }
        @Override public Vector3 point(int index, Vector3 out) {
            var face = faces.get(index / 3);
            return out.set(index % 3 == 0 ? face.a() : index % 3 == 1 ? face.b() : face.c());
        }
    }

    private record Model(GpuSurfaceScars.Receiver receiver, VulkanBuildingPick part, VulkanBuildingPick.Faces faces)
          implements GpuScarPainter.Triangles {
        @Override public int size() { return faces.indices().length; }
        @Override public Vector3 point(int index, Vector3 out) {
            return faces.vertex(index, out).mul(part.transform());
        }
    }

    /** Borrow installed triangles only for the duration of painting. The contact footprint may belong to the
     * neighbour below a cliff or to an adjacent bridge hex. The mask belongs to the rendered owner instead. */
    private List<GpuScarPainter.Triangles> nearby(Vector3 point, float radius) {
        var result = new ArrayList<GpuScarPainter.Triangles>();
        var area = new BoundingBox().inf().ext(point, radius);
        for (var tile : picking.nearby(area)) {
            var at = tile.coords();
            var surface = picking.surfaces().get(at);
            if (surface == null) { continue; }
            var owner = new GpuSurfaceScars.Receiver(at, -1, -1, -1);
            if (!surface.walls().isEmpty()) { result.add(new Wall(owner, surface.walls())); }
            if (!surface.faces().isEmpty()) { result.add(new Wall(owner, surface.faces())); }
        }
        for (var entry : picking.bridges().entrySet()) {
            var span = entry.getValue();
            if (area.intersects(span.bounds())) {
                var owner = new GpuSurfaceScars.Receiver(entry.getKey(), -1, -1, -1);
                result.add(new Wall(owner, span.facets().stream()
                      .map(f -> new BoardSurface.Face(f.a(), f.b(), f.c(), BoardSurface.Finish.WALL)).toList()));
            }
        }
        for (var group : picking.structures()) {
            if (!area.intersects(group.bounds())) { continue; }
            for (int i = group.first(); i < group.end(); i++) {
                var part = picking.buildings().get(i);
                if (!area.intersects(part.bounds())) { continue; }
                var owner = new GpuSurfaceScars.Receiver(part.owner(), -1, 0, -1);
                result.add(new Model(owner, part, part.shell()));
                if (part.floors() != null) { result.add(new Model(owner, part, part.floors())); }
            }
        }
        return result;
    }

    /** A new, half-full table only when a fresh page is occupied. Match surfaceDamage in mesh.frag.
     * Positive owners are ground and bridges, negative owners are structure instances in the same hex. */
    private void indexSurfaces() {
        int size = Integer.highestOneBit(surfaces.tiles().size() * 2 - 1) << 1;
        directory = new int[size * ENTRY];
        surfaces.tiles().forEach((key, tile) -> {
            int id = VulkanScene.id(picking.scene(), key.receiver().coords());
            int owner = key.receiver().prop() < 0 ? id : -id;
            int hash = owner * 31 ^ key.x() * 73856093 ^ key.y() * 19349663 ^ key.z() * 83492791 ^ key.axis();
            int slot = hash & (size - 1);
            while (directory[slot * ENTRY] != 0) { slot = (slot + 1) & (size - 1); }
            int offset = slot * ENTRY;
            directory[offset] = owner;
            directory[offset + 1] = key.x();
            directory[offset + 2] = key.y();
            directory[offset + 3] = key.z();
            directory[offset + 4] = tile.layer() * 8 + key.axis();
        });
    }

    void bind(VkCommandBuffer cmd, VulkanMaterials materials, float[] fronts, int shocks) {
        if (surfaces.pending()) {
            int before = surfaces.tiles().size();
            surfaces.prepare(this::nearby);
            if (before != surfaces.tiles().size()) { indexSurfaces(); }
        }
        ground.paint();
        boolean marked = ground.tileCount() != 0;
        boolean scorched = ground.scorchShown();
        if (shocks > 0) { System.arraycopy(fronts, 0, parameters, 0, shocks * 4); }
        // Leave a clean board on its static bindings. An untouched directory needs no GPU image.
        if (!marked && !scorched && shocks == 0) {
            if (atlas != null) { atlas.retire(cmd); }
            return;
        }
        if (atlas == null) { atlas = new VulkanLayerAtlas(gpu, GpuGroundDamage.TILE_SIZE); }
        int updates = ground.dirtyLayers();
        if (updates == 0) {
            atlas.retire(cmd);
        } else {
            atlas.begin(cmd, ground.capacityFor(atlas.capacity()), ground.directoryLayers(), updates);
            ground.write(false, atlas::put);
            atlas.end();
        }
        parameters[16] = ground.tileWorldSize();
        parameters[17] = ground.tileColumns();
        parameters[18] = ground.tileRows();
        parameters[19] = shocks;
        parameters[20] = ground.tileCount() > surfaces.tiles().size() ? ground.width() : 0;
        parameters[21] = directory.length == 0 ? 0 : directory.length / ENTRY - 1;
        parameters[22] = scorched ? 1 : 0;
        parameters[23] = ground.scorchHeat();
        materials.overlay(cmd, atlas, parameters, directory);
    }

    @Override
    public void close() { reset(); }
}
