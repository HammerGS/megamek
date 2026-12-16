/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("vulkan")
class VulkanGeometrySmokeTest {
    private static final int BLOCK = VulkanGeometry.BLOCK_WORDS;

    @Test
    void growthMovesUnchangedSpansAndNeverPublishesAnAbandonedDestination() {
        var small = mesh(4 * BLOCK, null);
        var large = mesh(24 * BLOCK, small.geometry);
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu)) {
            var initial = gpu.memoryUsage();
            try (var cache = new VulkanGeometry.Cache()) {
                small.install(gpu, commands, cache, 0);
                large.install(gpu, commands, cache, small.rawBytes() - BLOCK * 4);
                small.install(gpu, commands, cache, 0);

                // Descriptor allocation can fail after acquiring the new arena but before recording uploads.
                cache.prepare(large.geometry, false);
                assertEquals(small.rawBytes() - BLOCK * 4, cache.reserve(gpu, large.bytes(), large.geometry));
                cache.acquire(gpu, large.bytes(), large.geometry);
                cache.release();
                large.install(gpu, commands, cache, 0);
            }
            assertEquals(initial, gpu.memoryUsage());
        }
    }

    private static Mesh mesh(int prefix, VulkanGeometry previous) {
        var geometry = new VulkanGeometry();
        var vertices = new float[prefix + 2 * BLOCK];
        for (int i = 0; i < vertices.length; i++) { vertices[i] = i < prefix ? i + 1 : prefix - i - 1; }
        if (previous != null) { vertices[BLOCK] = -123; }
        int[] indices = { 0, 1, 2, 0, 2, 1 };
        int[] draws = { 3, 1, 0, 0, 0, 3, 1, 3, prefix / 16, 1 };
        geometry.section(prefix / 16, 3, 1, previous);
        geometry.prepare(indices, draws, vertices.length / 16, 0);
        geometry.seal(vertices, indices);
        return new Mesh(geometry, prefix, vertices, indices);
    }

    private record Mesh(VulkanGeometry geometry, int prefix, float[] vertices, int[] indices) {
        int bytes() { return geometry.indexOffset() + geometry.indices() * 4; }
        int rawBytes() { return (vertices.length + indices.length) * 4; }

        void install(VulkanDevice gpu, VulkanCommands commands, VulkanGeometry.Cache cache, int expected) {
            cache.prepare(geometry, false);
            assertEquals(expected, cache.reserve(gpu, bytes(), geometry));
            var mesh = cache.acquire(gpu, bytes(), geometry);
            try (var uploads = VulkanUploads.streaming(gpu, commands, rawBytes() - expected, cache.relocating());
                  var output = new VulkanBuffer(gpu, bytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                uploads.begin();
                cache.upload(geometry, uploads, vertices, indices);
                uploads.readTransfers(mesh);
                uploads.copy(mesh, output, 0, 0, bytes() / 4);
                VulkanCommands.beforeHostRead(uploads.finish(), VK_PIPELINE_STAGE_TRANSFER_BIT,
                      VK_ACCESS_TRANSFER_WRITE_BIT);
                uploads.submit();
                uploads.await();
                cache.commit();

                var data = output.mapped().order(ByteOrder.nativeOrder());
                assertEquals(FloatBuffer.wrap(vertices, 0, prefix), data.asFloatBuffer().slice(0, prefix));
                int tail = prefix + geometry.tailVertexShift() * 16;
                assertEquals(FloatBuffer.wrap(vertices, prefix, 2 * BLOCK), data.asFloatBuffer().slice(tail, 2 * BLOCK));
                var order = data.position(geometry.indexOffset()).asIntBuffer();
                assertEquals(IntBuffer.wrap(indices, 0, 3), order.slice(0, 3));
                assertEquals(IntBuffer.wrap(indices, 3, 3), order.slice(3 + geometry.tailIndexShift(), 3));
            } finally {
                cache.release();
            }
        }
    }
}
