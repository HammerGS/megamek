/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

/**
 * Instance layout and dispatch sizes. Instance records are four vec4s (placement, rotation and scale,
 * slot colors, motion record). Jobs are ivec4(source, destination, length, level mask), parts are
 * ivec4(firstJob, jobs, sphereIndex, firstInstance). Commands are five words in indexed indirect order.
 * Offsets count records. Only the instance count in each command changes during culling.
 */
public final class InstancePass {
    public static final int INSTANCE_FLOATS = 16;
    public static final int JOB_WORDS = 4;
    public static final int PART_WORDS = 4;
    public static final int COMMAND_WORDS = 5;
    public static final int SOURCE = 0, TARGET = 1, JOBS = 2, COMMANDS = 3, PARTS = 5, BOUNDS = 6;
    public static final int PLANE_FLOATS = 16;
    /** Phase, four wind coefficients and the number of active fronts at the end of the bounds table. */
    public static final int WIND_FLOATS = 6;
    public static final int CULL_BYTES = (PLANE_FLOATS + 2 + WIND_FLOATS) * Float.BYTES + 7 * Integer.BYTES;
    private static final int MAX_GROUPS = 65535;

    private InstancePass() { }

    /** One contiguous run in the compacted instance stream. Indices and counts are in records. */
    public static void writeJob(int[] jobs, int job, int source, int destination, int count) {
        writeJob(jobs, job, source, destination, count, 0);
    }

    /** Vulkan selects runs by level mask. Zero keeps a run at every level without applying a dissolve. */
    public static void writeJob(int[] jobs, int job, int source, int destination, int count, int mask) {
        int at = job * JOB_WORDS;
        jobs[at] = source;
        jobs[at + 1] = destination;
        jobs[at + 2] = count;
        jobs[at + 3] = mask;
    }

    /** Culling inputs for the indexed command at the same position in the pass. */
    public static void writePart(int[] parts, int command, int firstJob, int jobCount, int sphere, int firstInstance) {
        int at = command * PART_WORDS;
        parts[at] = firstJob;
        parts[at + 1] = jobCount;
        parts[at + 2] = sphere;
        parts[at + 3] = firstInstance;
    }

    /** Vulkan indexed indirect layout. The first index counts elements of the bound index type. */
    public static void writeCommand(int[] commands, int command, int indexCount, int instanceCount,
          int firstIndex, int baseVertex, int firstInstance) {
        int at = command * COMMAND_WORDS;
        commands[at] = indexCount;
        commands[at + 1] = instanceCount;
        commands[at + 2] = firstIndex;
        commands[at + 3] = baseVertex;
        commands[at + 4] = firstInstance;
    }

    /** Vulkan supports at least 65,535 groups in either dimension. Zero work is skipped by the caller. */
    public static int width(int count) {
        // Balance rows so 65,536 jobs issue 32,768 x 2 groups instead of 65,535 x 2.
        return count <= MAX_GROUPS ? count : Math.ceilDiv(count, height(count));
    }

    public static int height(int count) { return Math.ceilDiv(count, MAX_GROUPS); }
}
