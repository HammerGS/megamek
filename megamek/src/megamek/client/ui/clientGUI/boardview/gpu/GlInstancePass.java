/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.FloatBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;
import org.megamek.render.InstancePass;

/**
 * OpenGL 4.3 instance dispatch. Owns the two linked programs supplied by the host program cache.
 * Buffers belong to the caller. The output is ready for vertex fetch and indexed indirect draw.
 */
final class GlInstancePass implements AutoCloseable {
    private final int compact, compactJobs, cull, cullPlanes, cullFirstPart, cullParts, cullMinRadius;
    private final FloatBuffer planes = BufferUtils.createFloatBuffer(InstancePass.PLANE_FLOATS);

    GlInstancePass(int compact, int cull) {
        this.compact = compact;
        this.cull = cull;
        compactJobs = GL20C.glGetUniformLocation(compact, "u_jobs");
        cullPlanes = GL20C.glGetUniformLocation(cull, "u_planes");
        cullFirstPart = GL20C.glGetUniformLocation(cull, "u_firstPart");
        cullParts = GL20C.glGetUniformLocation(cull, "u_parts");
        cullMinRadius = GL20C.glGetUniformLocation(cull, "u_minRadius");
    }

    public void compact(int source, int output, int jobs, int runs) {
        if (runs == 0) { return; }
        GL20C.glUseProgram(compact);
        GL20C.glUniform1i(compactJobs, runs);
        bindRuns(source, output, jobs);
        dispatch(runs);
        GL43C.glMemoryBarrier(GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
        bindRuns(0, 0, 0);
        GL20C.glUseProgram(0);
    }

    /** Each group's buffer starts at command zero. Its parts start at firsts[group] in the shared part table. */
    public void cull(int source, int output, int jobs, int parts, int bounds, float[] sidePlanes, float minRadius,
          int[] firsts, int[] commands, int groups, int commandCount) {
        if (groups == 0) { return; }
        GL20C.glUseProgram(cull);
        planes.put(0, sidePlanes, 0, InstancePass.PLANE_FLOATS);
        GL20C.glUniform4fv(cullPlanes, planes);
        GL20C.glUniform1f(cullMinRadius, minRadius);
        bindRuns(source, output, jobs);
        bind(InstancePass.PARTS, parts);
        bind(InstancePass.BOUNDS, bounds);
        for (int group = 0; group < groups; group++) {
            int first = firsts[group];
            int count = (group + 1 < groups ? firsts[group + 1] : commandCount) - first;
            bind(InstancePass.COMMANDS, commands[group]);
            GL20C.glUniform1i(cullFirstPart, first);
            GL20C.glUniform1i(cullParts, count);
            dispatch(count);
        }
        GL43C.glMemoryBarrier(GL43C.GL_COMMAND_BARRIER_BIT | GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
        bindRuns(0, 0, 0);
        bind(InstancePass.PARTS, 0);
        bind(InstancePass.BOUNDS, 0);
        bind(InstancePass.COMMANDS, 0);
        GL20C.glUseProgram(0);
    }

    private static void bindRuns(int source, int output, int jobs) {
        bind(InstancePass.SOURCE, source);
        bind(InstancePass.TARGET, output);
        bind(InstancePass.JOBS, jobs);
    }

    private static void bind(int slot, int buffer) {
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, slot, buffer);
    }

    private static void dispatch(int count) {
        GL43C.glDispatchCompute(InstancePass.width(count), InstancePass.height(count), 1);
    }

    @Override
    public void close() {
        GL20C.glDeleteProgram(compact);
        GL20C.glDeleteProgram(cull);
    }
}
