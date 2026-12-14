/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanIndexedBatch;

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
        private static final FloatArray EMPTY = new FloatArray(0);

        final String species;
        final int level, first, capacity;
        final boolean impostor, castsShadow;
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
            // The static whole-board shadow uses every far mesh, even for a view showing only impostors.
            castsShadow = level == TreeLod.IMPOSTOR - 1;
            active = castsShadow;
            for (int i = 0; i < stands.size(); i++) {
                var all = stands.get(i).trees.get(species);
                if (active) {
                    uploaded[i] = all;
                    instances.addAll(all);
                } else {
                    instances.setSize(instances.size + all.size);
                }
            }
            capacity = instances.size / INSTANCE_FLOATS - first;
        }

        /** Stand reuses unchanged runs. Only repack a draw when a contributing chunk changed this level. */
        boolean collect(FloatArray records, boolean shadow) {
            boolean changed = false;
            for (int i = 0; i < uploaded.length; i++) {
                var stand = stands.get(i);
                var run = !shadow ? stand.levels(species)[level]
                      : castsShadow ? stand.trees.get(species) : EMPTY;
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
    private boolean shadowRuns = true;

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

    void prepare(FloatArray instances, int draw) {
        firstDraw = draw;
        int size = 0;
        for (var chunk : chunks) {
            for (var entry : chunk.stand.trees.entrySet()) {
                species.computeIfAbsent(entry.getKey(), key -> new ArrayList<>()).add(chunk.stand);
                int levels = TreeLod.pixels(entry.getKey()).length;
                size = Math.addExact(size, Math.multiplyExact(entry.getValue().size, levels));
            }
        }
        instances.ensureCapacity(size);
    }

    /** End of the stationary prop draws, before the first tree or shrub. */
    int firstDraw() { return firstDraw; }

    int reserve(String name, int level, FloatArray instances, boolean impostor) {
        var slot = new Slot(name, level, instances, impostor, species.get(name));
        slots.add(slot);
        records.ensureCapacity(slot.capacity * INSTANCE_FLOATS);
        return slot.active ? slot.capacity : 0;
    }

    /** Reuse the colour ranges when refitting the whole-board shadow on a tactical switch. */
    void shadow(VkCommandBuffer cmd, VulkanIndexedBatch batch) {
        if (!shadowRuns) { upload(cmd, batch, true); }
    }

    /** Only changed levels need a transfer. The GPU advances the dissolve from the original signed start time. */
    void update(VkCommandBuffer cmd, VulkanIndexedBatch batch, float now, boolean dissolve) {
        boolean changed = false;
        for (int i = 0; i < chunks.size(); i++) { changed |= chunks.get(i).update(now, now < clock, dissolve); }
        clock = now;
        if (changed || shadowRuns) { upload(cmd, batch, false); }
    }

    private void upload(VkCommandBuffer cmd, VulkanIndexedBatch batch, boolean shadow) {
        shadowRuns = shadow;
        boolean updating = false;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (!slot.collect(records, shadow)) { continue; }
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
