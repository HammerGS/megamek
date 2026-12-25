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
    void emptyAndOneByteStreamsHaveUsableStorage() {
        int usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var empty = VulkanBuffer.fit(gpu, null, 0, usage);
              var single = VulkanBuffer.fit(gpu, null, 1, usage)) {
            assertSame(empty, VulkanBuffer.fit(gpu, empty, 1, usage));
            single.mapped().put(0, (byte) 7);
            assertEquals(7, single.mapped().get(0));
        }
    }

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
    void incrementalGlyphUploadsMatchFreshImagesAfterGrowthAndReset() throws IOException {
        var atlas = new GlyphAtlas();
        var font = new Font(Font.SANS_SERIF, Font.PLAIN, 56);
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, 420, 180, VulkanTarget.Mode.COLOR);
              var ui = new VulkanUi(gpu, VK_NULL_HANDLE, target, atlas)) {
            var layer = ui.addLayer();
            layer.rectangle(0, 0, 4, 4, 0xffffffff);
            render(gpu, commands, target, ui);
            for (int frame = 0; frame < 3; frame++) {
                layer.clear();
                if (frame == 0) {
                    atlas.layout(font, "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz");
                } else if (frame == 2) {
                    atlas.reset();
                }
                var large = atlas.layout(font, frame == 2 ? "New" : "Ace");
                var small = atlas.layout(font.deriveFont(42f), frame == 0 ? "xyz" : "peak");
                String stage = frame == 0 ? "growth" : frame == 1 ? "append" : "reset";
                try (var fresh = new VulkanUi(gpu, VK_NULL_HANDLE, target, atlas)) {
                    for (var sink : new VulkanUi.Layer[] { layer, fresh.addLayer() }) {
                        float y = 60;
                        for (float scale : new float[] { 1, .5f, .25f, .125f }) {
                            large.draw(5, y, scale, 0xffffffff, sink);
                            small.draw(220, y, scale, 0xff00ffff, sink);
                            y += 60 * scale;
                        }
                    }
                    assertArrayEquals(render(gpu, commands, target, fresh), render(gpu, commands, target, ui), stage);
                }
            }
        }
    }

    @Test
    void worldLinesFadeBehindGeometryAcrossResizes() throws IOException {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, 321, 201, VulkanTarget.Mode.DISPLAY);
              var lines = new VulkanShapes(gpu, VK_NULL_HANDLE, target)) {
            lines.line(-.9f, 0, .5f, .9f, 0, .5f, 1);
            checkDepth(gpu, commands, target, lines);
            target.resize(467, 127);
            checkDepth(gpu, commands, target, lines);
        }
    }

    @Test
    void worldTrianglesRespectDepthAndPreservePicking() throws IOException {
        int w = 96, h = 32;
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, w, h);
              var shapes = VulkanShapes.triangles(gpu, VK_NULL_HANDLE, target);
              var ui = new VulkanUi(gpu, VK_NULL_HANDLE, target, new GlyphAtlas());
              var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var stack = MemoryStack.stackPush()) {
            // Cover all three regions with each color. At equal depth only the visible triangle should survive.
            shapes.triangle(-1, -1, .5f, 3, -1, .5f, -1, 3, .5f, 1, 0, 0, .5f);
            shapes.endHidden();
            shapes.triangle(-1, -1, .5f, 3, -1, .5f, -1, 3, .5f, 0, .5f, 1, .5f);
            var cmd = commands.begin();
            target.begin(cmd, 0, 0, 0);
            var clear = VkClearAttachment.calloc(2, stack);
            clear.get(0).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).clearValue().depthStencil().depth(.75f);
            clear.get(1).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(1).clearValue().color().uint32(0, 42);
            var area = VkClearRect.calloc(1, stack).layerCount(1);
            area.rect().extent().set(w / 3, h);
            vkCmdClearAttachments(cmd, clear, area);
            clear.get(0).clearValue().depthStencil().depth(.5f);
            area.rect().offset().set(w / 3, 0);
            vkCmdClearAttachments(cmd, clear, area);
            target.end(cmd);
            shapes.draw(cmd, target, new float[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 });
            var label = ui.addLayer();
            label.elevation(.5f);
            label.rectangle(0, 0, w, 6, 0xff00ff00);
            ui.addLayer().rectangle(0, h - 6, w, 6, 0xff00ff00);
            ui.draw(cmd, target);
            target.copyTo(cmd, buffer.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();

            var pixels = buffer.mapped();
            for (int i = 0; i < 3; i++) {
                int at = 4 * ((h / 2) * w + w / 6 + i * (w / 3));
                // Linear alpha blending into the sRGB attachment over black.
                assertEquals(i == 0 ? 188 : 0, pixels.get(at) & 255, 2);
                assertEquals(i == 0 ? 0 : 137, pixels.get(at + 1) & 255, 2);
                assertEquals(i == 0 ? 0 : 188, pixels.get(at + 2) & 255, 2);
                int x = w / 6 + i * (w / 3);
                assertEquals(i == 0 ? 0 : 255, pixels.get(4 * (2 * w + x) + 1) & 255);
                assertEquals(255, pixels.get(4 * ((h - 2) * w + x) + 1) & 255);
                assertEquals(i < 2 ? 42 : 0, pixels.getInt(4 * w * h + at));
                assertEquals(i == 0 ? .75f : i == 1 ? .5f : 0f, pixels.getFloat(8 * w * h + at));
            }
        }
    }

    private static void checkDepth(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanShapes lines) {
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
