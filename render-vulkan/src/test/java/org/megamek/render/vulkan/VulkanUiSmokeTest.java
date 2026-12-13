/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK11.*;

import java.awt.Font;
import java.io.IOException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.megamek.render.GlyphAtlas;

@Tag("vulkan")
class VulkanUiSmokeTest {
    @Test
    void projectedRoutesAndScreenLabelsSurviveResizeWithoutDepth() throws IOException {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu)) {
            var initial = gpu.memoryUsage();
            var atlas = new GlyphAtlas();
            try (var flat = new VulkanTarget(gpu, 1920, 1080, VulkanTarget.Mode.COLOR)) {
                assertThrows(IllegalStateException.class, flat::snapshotLayout);
                long beforeUi = gpu.memoryUsage().imageBytes();
                try (var ui = new VulkanUi(gpu, VK_NULL_HANDLE, flat, atlas)) {
                    long uiBytes = gpu.memoryUsage().imageBytes() - beforeUi;
                    var routes = ui.addLayer();
                    routes.projection(new float[] { .01f, 0, 0, 0, 0, .01f, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 });
                    routes.line(-50, 0, 50, 0, 2, 0xffff0000);
                    routes.rectangle(-3, -3, 6, 6, 0xff00ffff);
                    var labels = ui.addLayer();
                    atlas.layout(new Font(Font.SANS_SERIF, Font.PLAIN, 20), "Aster").draw(8, 30, 1, 0xffffffff, labels);
                    compare(gpu, commands, flat, ui, uiBytes);
                    flat.resize(641, 379);
                    compare(gpu, commands, flat, ui, uiBytes);
                }
            }
            assertEquals(initial, gpu.memoryUsage());
        }
    }

    @Test
    void worldLinesFadeBehindGeometryAcrossResizes() throws IOException {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, 321, 201, VulkanTarget.Mode.DISPLAY);
              var lines = new VulkanLines(gpu, VK_NULL_HANDLE, target)) {
            lines.line(-.9f, 0, .5f, .9f, 0, .5f, 1);
            checkDepth(gpu, commands, target, lines);
            target.resize(467, 127);
            checkDepth(gpu, commands, target, lines);
        }
    }

    private static void checkDepth(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanLines lines) {
        int w = target.width(), h = target.height();
        try (var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var stack = MemoryStack.stackPush()) {
            var cmd = commands.begin();
            target.begin(cmd, 0, 0, 0);
            // A nearer surface covers the left half of the line.
            var depth = VkClearAttachment.calloc(1, stack).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
            depth.clearValue().depthStencil().depth(.75f);
            var area = VkClearRect.calloc(1, stack).layerCount(1);
            area.rect().extent().set(w / 2, h);
            vkCmdClearAttachments(cmd, depth, area);
            target.end(cmd);
            float[] view = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 };
            lines.draw(cmd, target, view, 1, 1, 1, .5f);
            target.copyTo(cmd, buffer.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
            int left = 4 * ((h / 2) * w + w / 4), right = left + 4 * (w / 2);
            var pixels = buffer.mapped();
            assertEquals(188, pixels.get(left) & 255, 2);
            assertEquals(255, pixels.get(right) & 255);
            assertEquals(.75f, pixels.getFloat(4 * w * h + left));
            assertEquals(0f, pixels.getFloat(4 * w * h + right));
        }
    }

    private static void compare(VulkanDevice gpu, VulkanCommands commands, VulkanTarget flat, VulkanUi ui, long uiBytes) {
        int w = flat.width(), h = flat.height();
        assertEquals(w * h * 4, flat.readbackBytes());
        byte[] pixels = render(gpu, commands, flat, ui);
        long before = gpu.memoryUsage().imageBytes();
        try (var display = new VulkanTarget(gpu, w, h, VulkanTarget.Mode.DISPLAY)) {
            var reference = render(gpu, commands, display, ui);
            assertArrayEquals(reference, pixels);
            long colorBytes = before - uiBytes;
            long displayBytes = gpu.memoryUsage().imageBytes() - before;
            assertTrue(displayBytes > colorBytes);
            System.out.printf("%s %dx%d color %d bytes, display %d bytes%n", gpu.name(), w, h, colorBytes, displayBytes);
        }
        int center = (h / 2 * w + w / 2) * 4;
        assertEquals(255, pixels[center + 1] & 255);
        assertEquals(0, pixels[center] & 255);
        assertEquals(255, pixels[center - 4 * (w / 8)] & 255);
        int ink = 0;
        for (int y = 0; y < 40; y++) {
            for (int x = 0; x < 100; x++) {
                if ((pixels[4 * (y * w + x)] & 255) > 100) { ink++; }
            }
        }
        assertTrue(ink > 40, "Expected a visible screen-space label");
    }

    private static byte[] render(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanUi ui) {
        try (var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var cmd = commands.begin();
            target.begin(cmd, 0, 0, 0);
            target.end(cmd);
            ui.draw(cmd, target);
            target.copyTo(cmd, buffer.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
            byte[] pixels = new byte[target.width() * target.height() * 4];
            buffer.mapped().get(0, pixels);
            return pixels;
        }
    }
}
