/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCrossSection;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanDynamicImage;
import org.megamek.render.vulkan.VulkanMaterials;

/** A drifting board-wide trail and the sharper intersection of each posed model with the local surface. */
final class VulkanWake implements AutoCloseable {
    private record Key(int id, int part) { }
    private static final class Pose {
        Key key;
        int owner;
        boolean multiHex;
        GpuUnitInstance instance;
        BoundingBox bounds;
    }

    private final VulkanDevice gpu;
    private final long cache;
    private final BoardScene scene;
    private final Map<Coords, BoardFlow.Current> currents;
    private final List<Pose> poses = new ArrayList<>();
    private final GpuWaders waders = new GpuWaders();
    private final BoardWaterWake field;
    private final int[] owners = new int[GpuWaders.MAX];
    private final IntArray[] parts = new IntArray[GpuWaders.MAX];
    private int poseCount;
    private boolean redraw;
    final VulkanSplashes splashes;
    // World mapping, counts, then three vec4s per cross-section followed by the active impact rings.
    private final float[] parameters = new float[8 + (GpuWaders.MAX + VulkanSplashes.MAX) * 12];
    private VulkanDynamicImage trail;
    private VulkanCrossSection cuts;
    private boolean changed;
    private float previous = Float.NaN, observed = Float.NaN;

    VulkanWake(VulkanDevice gpu, long cache, VulkanScene.Revision revision, BoardWaterWake field) {
        this.gpu = gpu;
        this.cache = cache;
        this.field = field;
        field.invalidateUpload();
        scene = revision.picking().scene();
        currents = revision.currents();
        splashes = new VulkanSplashes(currents);
    }

    void reset() {
        poseCount = 0;
        changed = true;
    }

    void pose(BoardScene.Unit unit, int owner, GpuUnitInstance instance, BoundingBox bounds) {
        // WaterField already follows the connected hull. Turrets and casemates are not separate hulls.
        if (unit.armedBuilding()) { return; }
        if (poseCount == poses.size()) { poses.add(new Pose()); }
        var pose = poses.get(poseCount++);
        if (pose.key == null || pose.key.id != unit.id() || pose.key.part != unit.part()) {
            pose.key = new Key(unit.id(), unit.part());
        }
        pose.owner = owner;
        pose.multiHex = unit.part() >= 0 || unit.footprint().size() > 1;
        pose.instance = instance;
        pose.bounds = bounds;
    }

    /** A fresh presentation can leave all transforms unchanged. Only actual mesh uploads invalidate a slice. */
    void invalidate(VulkanUnitRun run) {
        if (!redraw && waders.count > 0) { redraw = run.sliceChanged(owners, waders.count); }
    }

    void update(VkCommandBuffer cmd, VulkanMaterials materials, Vector3 wind, float time,
          List<VulkanUnitRun> runs) {
        if (time < previous) {
            changed = true;
            waders.begin();
            waders.end();
            field.clearOnNextUpdate();
        }
        float delta = time > previous ? time - previous : 0;
        previous = time;
        if (changed || waders.count > 0) {
            if (poseCount < poses.size()) { poses.subList(poseCount, poses.size()).clear(); }
            // Dry, stationary frames skip pose tracking. Account for that rest when measuring the next step.
            float elapsed = time > observed ? time - observed : 0;
            observed = time;
            int previousCount = waders.count;
            waders.begin();
            for (int i = 0; i < poseCount; i++) {
                var pose = poses.get(i);
                int slot = waders.add(scene, currents, pose.key, pose.instance, pose.bounds, elapsed);
                if (slot >= 0) {
                    if (pose.multiHex) { waders.multiHex |= 1 << slot; }
                    redraw |= owners[slot] != pose.owner;
                    owners[slot] = pose.owner;
                }
            }
            waders.end();
            redraw |= previousCount != waders.count;
            changed = false;
        }
        if (waders.count == 0 && !field.active()) {
            if (splashes.count() > 0) { contacts(materials, wind, time); }
            return;
        }
        field.update(scene, currents, waders, wind.z, wind.x, wind.y, time, delta);
        if (!field.dirty.isEmpty()) {
            if (trail == null) { trail = new VulkanDynamicImage(gpu, field.width(), field.height()); }
            trail.upload(cmd, field.dirty, field.pixels());
        }
        if (redraw && waders.count > 0) {
            intersect(cmd, runs);
            redraw = false;
        }
        if (field.active() || splashes.count() > 0) { contacts(materials, wind, time); }
    }

    private void contacts(VulkanMaterials materials, Vector3 wind, float time) {
        System.arraycopy(field.mapping, 0, parameters, 0, 4);
        if (!field.active()) { parameters[0] = 0; }
        parameters[4] = waders.count;
        parameters[5] = splashes.count();
        parameters[6] = waders.multiHex;
        for (int i = 0; i < waders.count; i++) {
            int at = 8 + 12 * i;
            waders.cutParameters(i, wind.z, wind.x, wind.y, time, parameters, at, parameters, at + 4);
            System.arraycopy(waders.flows, i * 4, parameters, at + 8, 4);
        }
        splashes.pack(parameters, 8 + waders.count * 12);
        materials.waterContacts(trail, cuts, parameters);
    }

    private void intersect(VkCommandBuffer cmd, List<VulkanUnitRun> runs) {
        if (cuts == null) {
            try {
                cuts = new VulkanCrossSection(gpu, cache, shader("unit-shadow.vert"), shader("fov.vert"),
                      shader("cut-mask.frag"), GpuWaders.TILE, GpuWaders.TILES);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        // Gather only participating joints once. Each occupied run is ordered by owner because
        // VulkanUnits emits every pose in scene order, including deferred poses after aiming.
        for (int i = 0; i < waders.count; i++) {
            if (parts[i] == null) { parts[i] = new IntArray(); }
            parts[i].clear();
        }
        for (int r = 0; r < runs.size(); r++) {
            var run = runs.get(r);
            int i = 0;
            for (int slot = 0; slot < run.used; slot++) {
                int at = slot * INSTANCE_FLOATS;
                if (run.records[at + 7] > 0) { continue; }
                int owner = (int) run.records[at + 15];
                while (i < waders.count && owners[i] < owner) { i++; }
                if (i == waders.count) { break; }
                if (owners[i] == owner) { parts[i].add(r, slot); }
            }
        }
        cuts.begin(cmd);
        float[] bodies = waders.bodies;
        for (int i = 0; i < waders.count; i++) {
            float cx = bodies[4 * i], cy = bodies[4 * i + 1], half = waders.cutHalf(i);
            cuts.tile(cmd, i, cx, cy, half, bodies[4 * i + 3], 4 * BoardGeometry.level());
            // Stacked units can share a cell. Trace every overlapping hull into the tile.
            for (int j = 0; j < waders.count; j++) {
                float reach = half + waders.cutHalf(j);
                if (Math.abs(bodies[4 * j] - cx) >= reach || Math.abs(bodies[4 * j + 1] - cy) >= reach) { continue; }
                var group = parts[j];
                for (int part = 0; part < group.size; part += 2) {
                    var run = runs.get(group.get(part));
                    run.page.batch.drawSource(cmd, run.start, run.length, run.first + group.get(part + 1), run.vertex);
                }
            }
        }
        cuts.end(cmd);
    }

    @Override
    public void close() {
        if (cuts != null) { cuts.close(); }
        if (trail != null) { trail.close(); }
    }
}
