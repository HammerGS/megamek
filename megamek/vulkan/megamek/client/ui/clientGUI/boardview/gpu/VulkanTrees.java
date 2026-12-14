/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanMeshPass;

/** Each populated chunk selects detail independently. Each species still uses one draw per level across the board. */
final class VulkanTrees {
    private static final class Chunk {
        final VulkanLod.Group group;
        final GpuTreeInstances.Stand stand = new GpuTreeInstances.Stand(INSTANCE_FLOATS);
        float scale = Float.NaN, settles;

        Chunk(VulkanLod.Group group) { this.group = group; }

        boolean update(float now, boolean rewind, boolean dissolve) {
            float pixels = group.pixels();
            if (!rewind && pixels == scale && (settles == 0 || (dissolve && now < settles))) { return false; }
            if (rewind || now <= 0) { stand.resetLevels(); }
            scale = pixels;
            int before = stand.runs;
            settles = stand.detail(scale, now, rewind || !dissolve || now <= 0 ? 0 : TreeLod.DISSOLVE);
            return stand.runs != before;
        }
    }

    private static final class Slot {
        final String species;
        final int level, first, capacity;
        final boolean impostor;
        final List<GpuTreeInstances.Stand> stands;
        final FloatArray[] uploaded;
        boolean active;

        Slot(String species, int level, FloatArray instances, boolean impostor, List<GpuTreeInstances.Stand> stands) {
            this.species = species;
            this.level = level;
            this.impostor = impostor;
            this.stands = stands;
            first = instances.size / INSTANCE_FLOATS;
            uploaded = new FloatArray[stands.size()];
            for (var stand : stands) {
                instances.setSize(instances.size + stand.trees.get(species).size);
            }
            capacity = instances.size / INSTANCE_FLOATS - first;
        }

        /** Stand reuses unchanged runs. Only repack a draw when a contributing chunk changed this level. */
        boolean collect(FloatArray records) {
            boolean changed = false;
            for (int i = 0; i < uploaded.length; i++) {
                var stand = stands.get(i);
                var run = stand.levels(species)[level];
                var old = uploaded[i];
                if (run == old) { continue; }
                uploaded[i] = run;
                changed |= run.size > 0 || (old != null && old.size > 0);
            }
            if (!changed) { return false; }
            records.clear();
            for (var run : uploaded) { records.addAll(run); }
            active = records.size > 0;
            // Flag camera-facing EID quads in the placement copy, leaving the shared stand records intact.
            if (impostor) {
                for (int at = 14; at < records.size; at += INSTANCE_FLOATS) { records.items[at] = 1; }
            }
            return true;
        }
    }

    private final List<Chunk> chunks = new ArrayList<>();
    private final Map<String, List<GpuTreeInstances.Stand>> species = new HashMap<>();
    private final List<Slot> slots = new ArrayList<>();
    private final FloatArray records = new FloatArray();
    private int firstDraw;
    private float clock;
    private boolean initial = true;
    private int firstCaster, end;
    private final Map<String, Crowns> crowns = new HashMap<>();
    private final BoundingBox crown = new BoundingBox();
    private final List<Crowns> casters = new ArrayList<>();
    private final float[] sample = new float[InstancePass.WIND_FLOATS];
    private boolean blowing;
    private VulkanIndexedBatch batch;
    private VulkanMeshPass depth;
    final Layer wide = new Layer(), near = new Layer();

    /** Placements arrive in prepared chunk order and are consumed before the caller reuses the array. */
    void add(VulkanLod.Group group, String name, float diameter, float[] placement) {
        if (chunks.isEmpty() || chunks.getLast().group != group) { chunks.add(new Chunk(group)); }
        chunks.getLast().stand.add(name, diameter, placement, 0);
    }

    /** Read only the overlapping stands at installation. Keep no per-tree collision data outside a flag's reach. */
    void obstacles(BoundingBox reach, Map<String, VulkanModel[]> models, List<BoundingBox> output) {
        var pose = new Matrix4();
        var box = new BoundingBox();
        for (var chunk : chunks) {
            if (!chunk.group.box.intersects(reach)) { continue; }
            for (var entry : chunk.stand.trees.entrySet()) {
                var local = models.get(entry.getKey())[0].box();
                var run = entry.getValue();
                float[] data = run.items;
                for (int i = 0; i < run.size; i += INSTANCE_FLOATS) {
                    // GpuTreeInstances.append stores the rotated X basis and signed horizontal scale.
                    float x = data[i + 4], y = data[i + 5], scale = data[i + 3];
                    pose.setToTranslation(data[i], data[i + 1], data[i + 2]);
                    pose.val[Matrix4.M00] = x * Math.abs(scale);
                    pose.val[Matrix4.M10] = y * Math.abs(scale);
                    pose.val[Matrix4.M01] = -y * scale;
                    pose.val[Matrix4.M11] = x * scale;
                    pose.val[Matrix4.M22] = data[i + 6];
                    box.set(local).mul(pose);
                    if (box.intersects(reach)) { output.add(new BoundingBox(box)); }
                }
            }
        }
    }

    /** Per-species light bounds. Account for the maximum shear even at the extreme of a gust. */
    private static final class Crowns {
        final FloatArray boxes = new FloatArray();
        float reach;
    }

    void crown(String name, BoundingBox local, Matrix4 transform) {
        var box = crown.set(local).mul(transform);
        float root = transform.val[Matrix4.M23];
        var group = crowns.computeIfAbsent(name, key -> new Crowns());
        float reach = .03f * Math.max(0, box.max.z - root);
        group.reach = Math.max(group.reach, reach);
        group.boxes.add(box.min.x - reach, box.min.y - reach, box.min.z);
        group.boxes.add(box.max.x + reach, box.max.y + reach, box.max.z);
    }

    void prepare(FloatArray instances, int draw) {
        firstDraw = draw;
        int size = 0;
        for (var chunk : chunks) {
            for (var entry : chunk.stand.trees.entrySet()) {
                species.computeIfAbsent(entry.getKey(), key -> new ArrayList<>()).add(chunk.stand);
                int levels = TreeLod.pixels(entry.getKey()).length + 1;
                size = Math.addExact(size, Math.multiplyExact(entry.getValue().size, levels));
            }
        }
        instances.ensureCapacity(size);
    }

    /** End of the stationary prop draws, before the first tree or shrub. */
    int firstDraw() { return firstDraw; }

    void reserve(String name, int level, FloatArray instances, boolean impostor) {
        var slot = new Slot(name, level, instances, impostor, species.get(name));
        slots.add(slot);
        records.ensureCapacity(slot.capacity * INSTANCE_FLOATS);
    }

    /** One fixed far mesh per species for shadow casting, independent of the camera's zoom or dissolve. */
    int casterCount() { return species.size(); }
    int firstCaster() { return firstCaster; }
    boolean sways() { return !crowns.isEmpty(); }

    int[] appendCasters(int[] jobs, int[] parts, int[] camera, FloatArray instances) {
        firstCaster = camera.length / InstancePass.COMMAND_WORDS;
        end = firstCaster + casterCount();
        if (firstCaster == end) { return camera; }
        // Wireframe preparation has already rebased the camera indices. Share those ranges verbatim.
        int[] commands = Arrays.copyOf(camera, end * InstancePass.COMMAND_WORDS);
        // Sort by maximum sway once. Each shadow map can keep a different prefix of sub-texel
        // motion in its static cache, leaving one indirect range to refresh per gust.
        var ordered = new ArrayList<Integer>();
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).level == TreeLod.IMPOSTOR - 1) { ordered.add(i); }
        }
        var rigid = new Crowns();
        ordered.sort(Comparator.comparingDouble(i -> crowns.getOrDefault(slots.get(i).species, rigid).reach));
        int draw = firstCaster;
        for (int i : ordered) {
            var slot = slots.get(i);
            casters.add(crowns.getOrDefault(slot.species, rigid));
            int mesh = firstDraw + i;
            int from = mesh * InstancePass.COMMAND_WORDS;
            int first = instances.size / INSTANCE_FLOATS;
            for (var stand : slot.stands) { instances.addAll(stand.trees.get(slot.species)); }
            int mask = jobs[mesh * InstancePass.JOB_WORDS + 3];
            InstancePass.writeJob(jobs, draw, first, first, slot.capacity, mask);
            InstancePass.writePart(parts, draw, draw, 1, mesh, first);
            InstancePass.writeCommand(commands, draw, camera[from], slot.capacity, camera[from + 2],
                  camera[from + 3], first);
            draw++;
        }
        if (draw != end) { throw new IllegalStateException("Missing vegetation shadow level"); }
        return commands;
    }

    void install(VulkanIndexedBatch batch, VulkanMeshPass depth) {
        this.batch = batch;
        this.depth = depth;
    }

    void wind(float[] wind) {
        boolean changed = wind != null && (!blowing || !Arrays.equals(wind, sample));
        blowing = wind != null;
        if (changed) { System.arraycopy(wind, 0, sample, 0, sample.length); }
        wide.changed = changed && wide.active;
        near.changed = changed && near.active;
    }

    /** A stationary layer holds unresolved motion. A close layer draws its moving crowns with units and cloth. */
    final class Layer {
        final Rectangle area = new Rectangle();
        private final Rectangle projected = new Rectangle();
        private final BoundingBox box = new BoundingBox();
        boolean active, changed;
        private int mask, firstMoving;
        private float texels;

        private int split(float strength) {
            float scale = texels * BoardWind.peak(strength);
            int i = 0;
            while (i < casters.size() && casters.get(i).reach * scale < 1) { i++; }
            return firstCaster + i;
        }

        boolean refit(float strength) {
            return texels > 0 && firstMoving != split(strength);
        }

        void prepare(VkCommandBuffer cmd, VulkanCamera light, int size, int mask, float strength) {
            this.mask = mask;
            texels = size / light.lightSpan();
            firstMoving = split(strength);
            // Project individual crowns only on a refit. A world-space union can span the whole near map
            // even when only a handful of trees project into its corner.
            area.setBounds(0, 0, 0, 0);
            for (int i = firstMoving; i < end; i++) {
                var run = casters.get(i - firstCaster).boxes;
                for (int at = 0; at < run.size; at += 6) {
                    box.min.set(run.items[at], run.items[at + 1], run.items[at + 2]);
                    box.max.set(run.items[at + 3], run.items[at + 4], run.items[at + 5]);
                    light.shadowArea(box, size, projected);
                    if (!projected.isEmpty()) {
                        if (area.isEmpty()) { area.setBounds(projected); }
                        else { area.add(projected); }
                    }
                }
            }
            active = !area.isEmpty();
            batch.cullRange(cmd, light.lightPlanes, firstCaster, firstMoving - firstCaster, mask, 0, 0, null);
        }

        void drawStatic(VkCommandBuffer cmd) {
            if (firstMoving > firstCaster) { batch.draw(cmd, depth, firstCaster, firstMoving - firstCaster); }
        }

        void cull(VkCommandBuffer cmd, VulkanCamera light) {
            batch.cullRange(cmd, light.lightPlanes, firstMoving, end - firstMoving, mask, 0, 0, sample);
        }

        void draw(VkCommandBuffer cmd, VulkanCamera light, int size) {
            depth.bind(cmd, size, size, light.camera);
            batch.draw(cmd, depth, firstMoving, end - firstMoving);
        }
    }

    /** Only changed levels need a transfer. The GPU advances the dissolve from the original signed start time. */
    void update(VkCommandBuffer cmd, VulkanIndexedBatch batch, float now, boolean dissolve) {
        boolean changed = initial;
        for (int i = 0; i < chunks.size(); i++) { changed |= chunks.get(i).update(now, now < clock, dissolve); }
        clock = now;
        initial = false;
        if (!changed) { return; }
        boolean updating = false;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (!slot.collect(records)) { continue; }
            if (!updating) {
                batch.beginUpdates(cmd);
                updating = true;
            }
            batch.updateRun(cmd, firstDraw + i, slot.first, slot.capacity, records.items, records.size);
        }
        if (updating) { batch.endUpdates(cmd); }
    }

    boolean active(int fromDraw) {
        for (int i = fromDraw - firstDraw; i < slots.size(); i++) {
            if (slots.get(i).active) { return true; }
        }
        return false;
    }
}
