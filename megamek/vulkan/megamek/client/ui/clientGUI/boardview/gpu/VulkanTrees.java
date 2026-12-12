/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;


import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.utils.FloatArray;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** The render thread owns the stand after installation. Its draws have fixed, disjoint slots in the board batch. */
final class VulkanTrees {
    private record Species(String name, int draw, int first, int capacity, FloatArray[] uploaded) { }

    final GpuTreeInstances.Stand stand = new GpuTreeInstances.Stand(INSTANCE_FLOATS);
    private final List<Species> species = new ArrayList<>();
    private float scale, clock, settles;

    void prepare(float pixelsPerUnit) {
        scale = pixelsPerUnit;
        stand.detail(scale, 0, 0);
    }

    int reserve(String name, int draw, int first) {
        int capacity = stand.trees.get(name).size / INSTANCE_FLOATS;
        species.add(new Species(name, draw, first, capacity, stand.levels(name).clone()));
        return capacity;
    }

    /** Only changed levels need a transfer. The GPU advances the dissolve from the original signed start time. */
    void update(VkCommandBuffer cmd, VulkanIndexedBatch batch, float pixelsPerUnit, float now) {
        if (species.isEmpty()) { return; }
        boolean rewind = now < clock || (now == 0 && pixelsPerUnit != scale);
        clock = now;
        if (!rewind && pixelsPerUnit == scale && (settles == 0 || now < settles)) { return; }
        if (rewind) { stand.resetLevels(); }
        scale = pixelsPerUnit;
        int before = stand.runs;
        settles = stand.detail(scale, now, rewind || now <= 0 ? 0 : TreeLod.DISSOLVE);
        if (stand.runs == before) { return; }

        boolean updating = false;
        for (int i = 0; i < species.size(); i++) {
            var group = species.get(i);
            var levels = stand.levels(group.name());
            for (int level = 0; level < TreeLod.LEVELS - 1; level++) {
                var run = levels[level];
                var old = group.uploaded()[level];
                if (run == old) { continue; }
                group.uploaded()[level] = run;
                if (run.size == 0 && old.size == 0) { continue; }
                if (!updating) {
                    batch.beginUpdates(cmd);
                    updating = true;
                }
                batch.updateRun(cmd, group.draw() + level, group.first() + group.capacity() * level,
                      group.capacity(), run.items, run.size);
            }
        }
        if (updating) { batch.endUpdates(cmd); }
    }
}
