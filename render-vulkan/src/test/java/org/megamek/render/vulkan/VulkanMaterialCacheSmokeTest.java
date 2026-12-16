/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("vulkan")
class VulkanMaterialCacheSmokeTest {
    private static final int LAYER_BYTES = 4 * (16 + 4 + 1);

    @Test
    void reuseLayersBetweenEditsWithoutChangingSnapshotsOrKeepingAbortedWrites() {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var shadow = new VulkanShadow(gpu, 64);
              var sky = new VulkanSkyVisibility(gpu)) {
            var initial = gpu.memoryUsage();
            try (var cache = new VulkanMaterials.TextureCache()) {
                var board = new Board(gpu, commands, shadow, new VulkanMaterials.Sky(sky, new float[8]));
                var clear = board.maps(1, 2, 3, 4, 5, 6, 7, 8);
                var rubble = board.maps(1, 2, 3, 4, 9, 5, 6, 7, 8);
                assertEquals(16 * LAYER_BYTES, board.install(cache, clear, true));
                long original = gpu.memoryUsage().imageBytes();
                var added = board.maps(9);
                assertEquals(9, cache.paletteCapacity());
                assertEquals(2 * LAYER_BYTES, board.insert(cache, added));
                assertEquals(original, gpu.memoryUsage().imageBytes());
                assertEquals(0, board.install(cache, rubble, true));
                assertEquals(0, board.install(cache, clear, true));
                // Reuse the old last layer after it moves, keeping the colour independent of the finish.
                var alias = board.maps(8);
                alias.color().put(0, (byte) 71);
                assertEquals(LAYER_BYTES, board.insert(cache, alias));
                assertEquals(0, board.install(cache, clear, true));
                assertEquals(2 * LAYER_BYTES, board.install(cache, rubble, true));
                assertEquals(original, gpu.memoryUsage().imageBytes());
                assertEquals(0, board.install(cache, clear, true));
                try (var print = cache.fork()) {
                    assertTrue(print.sharedBytes() > 0);
                    assertEquals(0, cache.paletteCapacity());
                    assertThrows(IllegalStateException.class, () -> board.insert(cache, added));
                    assertEquals(18 * LAYER_BYTES, board.install(cache, rubble, true));
                    assertEquals(0, print.sharedBytes());
                    assertEquals(0, board.install(print, clear, true));
                }
                // Edit just the last texel in the final finish mip. The abandoned load must not publish its hash.
                var edited = board.maps(1, 2, 3, 4, 9, 5, 6, 7, 8);
                edited.shape().put(edited.shape().limit() - 1, (byte) 99);
                assertEquals(LAYER_BYTES, board.install(cache, edited, false));
                assertEquals(9 * LAYER_BYTES, board.install(cache, rubble, true));
                assertEquals(LAYER_BYTES, board.install(cache, edited, true));
                assertEquals(0, board.install(cache, edited, true));
            }
            assertEquals(initial, gpu.memoryUsage());
        }
    }

    private record Board(VulkanDevice gpu, VulkanCommands commands, VulkanShadow shadow, VulkanMaterials.Sky sky) {
        VulkanMaterials.Atlas maps(int... ids) {
            var color = ByteBuffer.allocateDirect(ids.length * LAYER_BYTES);
            var shape = ByteBuffer.allocateDirect(color.capacity());
            for (int side = 4; side > 0; side >>= 1) {
                for (int id : ids) {
                    for (int pixel = 0; pixel < side * side; pixel++) {
                        color.putInt(id);
                        shape.putInt(2 * id);
                    }
                }
            }
            return new VulkanMaterials.Atlas(4, 4, 3, ids.length, color.flip(), shape.flip());
        }

        int install(VulkanMaterials.TextureCache cache, VulkanMaterials.Atlas maps, boolean publish) {
            var layout = VulkanMaterials.Layers.paired(maps.width(), maps.levels(), maps.layers(), 0);
            cache.prepare(gpu, layout, maps.color(), maps.shape(), null, null, null, null, null);
            return upload(cache, maps, layout, publish);
        }

        int insert(VulkanMaterials.TextureCache cache, VulkanMaterials.Atlas added) {
            var layout = VulkanMaterials.Layers.paired(added.width(), added.levels(), 9, 0);
            cache.insertPalette(gpu, layout, 4, added.color(), added.shape(), null, null, null);
            return upload(cache, added, layout, true);
        }

        int upload(VulkanMaterials.TextureCache cache, VulkanMaterials.Atlas maps,
              VulkanMaterials.Layers layout, boolean publish) {
            try (var materials = new VulkanMaterials(gpu, layout, shadow, sky, 1, cache, null, null,
                  VulkanMaterials.Terrain.NONE);
                  var uploads = new VulkanUploads(gpu, commands, Math.max(4, materials.uploadBytes()))) {
                uploads.begin();
                materials.upload(uploads, maps.color(), maps.shape(), null);
                uploads.finish();
                uploads.submit();
                uploads.await();
                if (publish) { cache.commit(); }
                return materials.uploadBytes();
            }
        }
    }
}
