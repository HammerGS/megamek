/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.Arrays;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** One indexed indirect draw with its current and last submitted instance records. */
final class VulkanUnitRun {
    final VulkanUnitPage page;
    boolean symbol;
    final int draw, first, vertex, start, length, capacity;
    final float radius;
    final float[] records;
    private final float[] uploaded;
    int used;
    private int submitted;

    VulkanUnitRun(VulkanUnitPage page, int count, int vertex, int start, int length, float radius) {
        this.page = page;
        var runs = page.runs;
        this.vertex = vertex;
        this.start = start;
        this.length = length;
        this.radius = radius;
        draw = runs.size();
        first = runs.isEmpty() ? 0 : runs.getLast().end();
        capacity = count;
        records = new float[count * INSTANCE_FLOATS];
        uploaded = new float[records.length];
        runs.add(this);
    }

    int end() { return first + capacity; }

    void transform(int slot, Matrix4 world, int mode, float tintOrHeat) {
        int at = slot * INSTANCE_FLOATS;
        var v = world.val;
        System.arraycopy(v, Matrix4.M03, records, at, 3);
        // The columns are the rotated axes of a non-uniformly scaled token. Row lengths can under-bound it.
        float max = Math.max(Vector3.len2(v[0], v[1], v[2]), Vector3.len2(v[4], v[5], v[6]));
        records[at + 3] = (float) Math.sqrt(Math.max(max, Vector3.len2(v[8], v[9], v[10])));
        // Stop before the object ID. A marker can rotate without a new presentation.
        System.arraycopy(v, 0, records, at + 4, 11);
        records[at + 7] = mode;
        records[at + 11] = tintOrHeat;
    }

    /** First changed instance, or -1 for a clean run. Resize always publishes the complete live prefix. */
    int firstChange() {
        if (used != submitted) { return 0; }
        int floats = used * INSTANCE_FLOATS;
        int mismatch = Arrays.mismatch(records, 0, floats, uploaded, 0, floats);
        return mismatch < 0 ? -1 : mismatch / INSTANCE_FLOATS;
    }

    /** Only pose and participation affect a caster. Color, heat and picking IDs never reach the shadow shader. */
    boolean shadowChanged(int change) {
        if (used != submitted) { return true; }
        for (int i = change * INSTANCE_FLOATS; i < used * INSTANCE_FLOATS; i += INSTANCE_FLOATS) {
            if (poseChanged(i)) { return true; }
        }
        return false;
    }

    private boolean poseChanged(int at) {
        // Negative modes select pattern layers on the same solid caster as mode zero.
        return !Arrays.equals(records, at, at + 7, uploaded, at, at + 7)
              || Math.max(0, records[at + 7]) != Math.max(0, uploaded[at + 7])
              || (records[at + 15] < 0) != (uploaded[at + 15] < 0)
              || !Arrays.equals(records, at + 8, at + 11, uploaded, at + 8, at + 11)
              || !Arrays.equals(records, at + 12, at + 15, uploaded, at + 12, at + 15);
    }

    /** Ignore motion on land. A part can enter or leave the run when the camera changes detail levels. */
    boolean sliceChanged(int[] owners, int count) {
        for (int slot = 0; slot < Math.max(used, submitted); slot++) {
            int at = slot * INSTANCE_FLOATS;
            if (slot < used && slot < submitted && records[at + 15] == uploaded[at + 15] && !poseChanged(at)) {
                continue;
            }
            if ((slot < used && Arrays.binarySearch(owners, 0, count, (int) records[at + 15]) >= 0)
                  || (slot < submitted && Arrays.binarySearch(owners, 0, count, (int) uploaded[at + 15]) >= 0)) {
                return true;
            }
        }
        return false;
    }

    void write(VkCommandBuffer cmd, int change) {
        int start = change * INSTANCE_FLOATS;
        int end = used * INSTANCE_FLOATS;
        if (used != submitted) {
            page.batch.patchRun(cmd, draw, 0, used, records, end);
            submitted = used;
        } else {
            // Pose changes leave the job count intact. Keep the update contiguous even for scattered movers.
            while (end - start > INSTANCE_FLOATS
                  && Arrays.equals(records, end - INSTANCE_FLOATS, end, uploaded, end - INSTANCE_FLOATS, end)) {
                end -= INSTANCE_FLOATS;
            }
            page.batch.updateInstances(cmd, first + change, records, change, (end - start) / INSTANCE_FLOATS);
        }
        System.arraycopy(records, start, uploaded, start, end - start);
    }
}
