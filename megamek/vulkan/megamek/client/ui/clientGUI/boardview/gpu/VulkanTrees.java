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
    private static final class Slot {
        final String species;
        final int level, first, capacity;
        final boolean impostor;
        FloatArray uploaded;

        Slot(String species, int level, int first, int capacity, FloatArray uploaded, boolean impostor) {
            this.species = species;
            this.level = level;
            this.first = first;
            this.capacity = capacity;
            this.uploaded = uploaded;
            this.impostor = impostor;
        }
    }

    final GpuTreeInstances.Stand stand = new GpuTreeInstances.Stand(INSTANCE_FLOATS);
    private final List<Slot> slots = new ArrayList<>();
    private int firstDraw;
    private float scale, clock, settles;

    void prepare(FloatArray instances, int draw) {
        firstDraw = draw;
        int size = 0;
        for (var records : stand.trees.values()) { size = Math.addExact(size, records.size); }
        instances.ensureCapacity(Math.multiplyExact(size, TreeLod.LEVELS - 1));
    }

    /** The static whole-board shadow uses the far mesh, even for a camera initially showing only impostors. */
    int reserve(String name, int level, FloatArray instances, boolean impostor) {
        var all = stand.trees.get(name);
        var caster = level == TreeLod.IMPOSTOR - 1 ? all : null;
        int start = instances.size;
        slots.add(new Slot(name, level, start / INSTANCE_FLOATS, all.size / INSTANCE_FLOATS, caster, impostor));
        instances.setSize(start + all.size);
        if (caster == null) { return 0; }
        System.arraycopy(caster.items, 0, instances.items, start, caster.size);
        return caster.size / INSTANCE_FLOATS;
    }

    /** Only changed levels need a transfer. The GPU advances the dissolve from the original signed start time. */
    void update(VkCommandBuffer cmd, VulkanIndexedBatch batch, float pixelsPerUnit, float now, boolean dissolve) {
        if (slots.isEmpty()) { return; }
        boolean rewind = now < clock || (now == 0 && pixelsPerUnit != scale);
        clock = now;
        if (!rewind && pixelsPerUnit == scale && (settles == 0 || (dissolve && now < settles))) { return; }
        if (rewind) { stand.resetLevels(); }
        scale = pixelsPerUnit;
        int before = stand.runs;
        settles = stand.detail(scale, now, rewind || !dissolve || now <= 0 ? 0 : TreeLod.DISSOLVE);
        if (stand.runs == before) { return; }

        boolean updating = false;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            var run = stand.levels(slot.species)[slot.level];
            var old = slot.uploaded;
            if (run == old) { continue; }
            slot.uploaded = run;
            if (run.size == 0 && (old == null || old.size == 0)) { continue; }
            if (!updating) {
                batch.beginUpdates(cmd);
                updating = true;
            }
            // EID shares one shader across the entire stand. Flag the camera-facing quads in the placement copy.
            if (slot.impostor) {
                for (int at = 14; at < run.size; at += INSTANCE_FLOATS) { run.items[at] = 1; }
            }
            batch.updateRun(cmd, firstDraw + i, slot.first, slot.capacity, run.items, run.size);
        }
        if (updating) { batch.endUpdates(cmd); }
    }

    boolean active(int fromDraw) {
        for (int i = fromDraw - firstDraw; i < slots.size(); i++) {
            if (slots.get(i).uploaded.size > 0) { return true; }
        }
        return false;
    }
}
