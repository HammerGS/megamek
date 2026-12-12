/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector3;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanUploads;

/** Deterministic board-camera views of the same meshes and placement records on both APIs. */
final class KitView {
    final float[] vertices, direct;
    final int[] indices;
    final int objects;
    final float minRadius;
    // View, eye, LOD clock and three light rows fit in 128 push-constant bytes.
    final float[] camera = new float[32];
    final float[] planes = new float[InstancePass.PLANE_FLOATS], lightPlanes = new float[InstancePass.PLANE_FLOATS];
    private final float spanX, spanY;
    private int width, height;
    private final BoardCamera board = new BoardCamera();
    private final float[] source, sphere;
    private final int[] jobs, parts, commands;

    KitView(VulkanModel frame, VulkanTextures textures, float[] reference, boolean forest, int width, int height) {
        indices = frame.indices();
        vertices = frame.pack(textures);
        int columns = forest ? 8 : 2;
        int rows = forest ? 8 : 1;
        objects = columns * rows;
        sphere = frame.bounds();
        float radius = reference[3];
        minRadius = sphere[3] * .5f;
        board.setIsometric(true);
        board.center(Vector3.Zero);
        spanX = 2.1f * radius * columns;
        spanY = 2.1f * radius * rows;
        resize(width, height);
        // Fit the whole placement grid, including the corners, independently of the viewing angle.
        float span = 2.1f * radius * (1 + (float) Math.hypot(columns - 1, 1.7 * (rows - 1)));
        light(span);

        // A spatial group per row. Each has a rejected record in front, then the known visible records.
        // The last group has only a small, in-view instance that must be dropped by the radius cutoff.
        int groups = rows + 1;
        int stride = InstancePass.INSTANCE_FLOATS;
        direct = new float[objects * stride];
        source = new float[(objects + groups) * stride];
        jobs = new int[groups * InstancePass.JOB_WORDS];
        parts = new int[groups * InstancePass.PART_WORDS];
        commands = new int[groups * InstancePass.COMMAND_WORDS];
        for (int row = 0; row < groups; row++) {
            int first = row * (columns + 1);
            int count = row < rows ? columns + 1 : 1;
            InstancePass.writeJob(jobs, row, first, first, count);
            InstancePass.writePart(parts, row, row, 1, 0, first);
            InstancePass.writeCommand(commands, row, indices.length, count, 0, 0, first);
            place(source, first, reference, row < rows ? 1000 * radius : 0, 0, row < rows ? 1 : .35f, objects + 1);
            if (row == rows) { break; }
            for (int column = 0; column < columns; column++) {
                int i = row * columns + column;
                float right = (column - (columns - 1) * .5f) * 2 * radius;
                float forward = (row - (rows - 1) * .5f) * 3.4f * radius;
                place(direct, i, reference, (right - forward) * .70710678f, (right + forward) * .70710678f,
                      (column & 1) == 0 ? 1 : -1, i + 1);
                System.arraycopy(direct, i * stride, source, (first + column + 1) * stride, stride);
            }
        }
    }

    private static void place(float[] stream, int index, float[] center, float x, float y, float scale, int id) {
        int at = index * InstancePass.INSTANCE_FLOATS;
        stream[at] = x - center[0] * Math.abs(scale);
        stream[at + 1] = y - center[1] * scale;
        stream[at + 2] = -center[2] * Math.abs(scale);
        stream[at + 3] = scale;
        stream[at + 4] = 1;
        stream[at + 6] = Math.abs(scale);
        stream[at + 13] = id;
    }

    private void light(float span) {
        var sun = new OrthographicCamera();
        sun.viewportWidth = sun.viewportHeight = span;
        sun.position.set(-.46f, -.53f, .78f).nor().scl(span);
        sun.direction.set(sun.position).nor().scl(-1);
        sun.up.set(Vector3.Z);
        sun.normalizeUp();
        sun.near = 0;
        sun.far = 2 * span;
        sun.update();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 4; col++) {
                camera[20 + row * 4 + col] = sun.combined.val[col * 4 + row];
            }
        }
        GpuIndirectInstances.sidePlanes(sun, lightPlanes);
    }

    void resize(int width, int height) {
        if (this.width == width && this.height == height) { return; }
        this.width = width;
        this.height = height;
        board.resize(width, height);
        board.camera.zoom = Math.max(spanX / width, spanY / height);
        board.update();
        update(0);
    }

    void update(float rotation) {
        if (rotation != 0) { board.orbit(rotation, 0); }
        System.arraycopy(board.camera.combined.val, 0, camera, 0, 16);
        camera[16] = board.camera.position.x;
        camera[17] = board.camera.position.y;
        camera[18] = board.camera.position.z;
        GpuIndirectInstances.sidePlanes(board.camera, planes);
    }

    /** Signed start in turn.w, matching GpuTreeInstances. Zero denotes a stable placement. */
    void transition(float start) {
        for (int i = 7; i < source.length; i += InstancePass.INSTANCE_FLOATS) { source[i] = start; }
        for (int i = 7; i < direct.length; i += InstancePass.INSTANCE_FLOATS) { direct[i] = start; }
    }

    int uploadBytes(VulkanDevice gpu) {
        return VulkanIndexedBatch.uploadBytes(gpu, vertices, indices, source, jobs, parts, sphere, commands);
    }

    VulkanIndexedBatch upload(VulkanDevice gpu, VulkanInstancePass compute, VulkanUploads uploads, boolean offsets) {
        return new VulkanIndexedBatch(gpu, compute, uploads, vertices, indices, source, jobs, parts, sphere, commands, offsets);
    }
}
