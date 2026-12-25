/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("vulkan")
class VulkanSpritesSmokeTest {
    private static final int SIZE = 8;
    private static final int RED = 0xFF0000FF, GREEN = 0x00FF00FF, BLUE = 0x0000FFFF;

    private static void fill(ByteBuffer page, int row, int rgba) {
        for (int x = 0; x < SIZE; x++) { page.putInt((row * SIZE + x) * 4, rgba); }
    }

    /** Draws the page over the whole target, texel for pixel, and returns the colour of each of its rows. */
    private static int[] rows(VulkanCommands commands, VulkanTarget target, VulkanSprites sprites, VulkanBuffer buffer,
          int id) {
        sprites.clear();
        quad(sprites, id, 0xfeffffff, false);
        return read(commands, target, sprites, buffer);
    }

    private static void quad(VulkanSprites sprites, int id, int abgr, boolean additive) {
        float tint = Float.intBitsToFloat(abgr);
        sprites.quads(id, new float[] { 0, 0, tint, 0, 1, 0, SIZE, tint, 0, 0, SIZE, SIZE, tint, 1, 0,
              SIZE, 0, tint, 1, 1 }, 0, 20, 0, 0, SIZE, SIZE, additive);
    }

    private static int[] read(VulkanCommands commands, VulkanTarget target, VulkanSprites sprites, VulkanBuffer buffer) {
        var cmd = commands.begin();
        target.begin(cmd, 0, 0, 0);
        target.end(cmd);
        sprites.draw(cmd, target);
        target.copyTo(cmd, buffer.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        var pixels = buffer.mapped();
        int[] rows = new int[SIZE];
        for (int row = 0; row < SIZE; row++) {
            int at = (row * SIZE + SIZE / 2) * 4;
            rows[row] = (pixels.get(at) & 255) << 24 | (pixels.get(at + 1) & 255) << 16
                  | (pixels.get(at + 2) & 255) << 8 | pixels.get(at + 3) & 255;
        }
        return rows;
    }

    @Test
    void lightAndNormalQuadsCanShareOneTextureAndClip() throws IOException {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, SIZE, SIZE);
              var sprites = new VulkanSprites(gpu, VK_NULL_HANDLE, target);
              var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var page = ByteBuffer.allocate(4).putInt(0, 0xFFFFFFFF);
            sprites.upload(1, 1, 1, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1);
            sprites.clear();
            quad(sprites, 1, 0xfe0000ff, false);
            quad(sprites, 1, 0xfe00ff00, true);
            assertEquals(0xffff00ff, read(commands, target, sprites, buffer)[0]);
            quad(sprites, 1, 0xfeff0000, false);
            assertEquals(BLUE, read(commands, target, sprites, buffer)[0]);
        }
    }

    @Test
    void changedRowsReplaceTheirBandAndTheRestOfThePageStays() throws IOException {
        try (var gpu = VulkanDevice.open(System.getProperty("vulkanDevice", ""));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, SIZE, SIZE);
              var sprites = new VulkanSprites(gpu, VK_NULL_HANDLE, target);
              var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            ByteBuffer page = ByteBuffer.allocate(SIZE * SIZE * 4);
            for (int row = 0; row < SIZE; row++) { fill(page, row, RED); }
            sprites.upload(1, SIZE, SIZE, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1);
            for (int colour : rows(commands, target, sprites, buffer, 1)) { assertEquals(RED, colour); }

            // Row 6 changes too, but only rows 2 and 3 are given: the device must keep its own row 6.
            fill(page, 2, GREEN);
            fill(page, 3, GREEN);
            fill(page, 6, BLUE);
            sprites.upload(1, SIZE, SIZE, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1, 2, 2);
            int[] shown = rows(commands, target, sprites, buffer, 1);
            for (int row = 0; row < SIZE; row++) {
                assertEquals(row == 2 || row == 3 ? GREEN : RED, shown[row], "row " + row);
            }

            // Two bands given before the next draw are both sent.
            fill(page, 0, BLUE);
            sprites.upload(1, SIZE, SIZE, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1, 0, 1);
            sprites.upload(1, SIZE, SIZE, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1, 6, 1);
            shown = rows(commands, target, sprites, buffer, 1);
            assertEquals(BLUE, shown[0]);
            assertEquals(BLUE, shown[6]);
            assertEquals(RED, shown[7]);

            // A page the device does not hold yet goes whole, whatever rows are named.
            sprites.upload(2, SIZE, SIZE, VulkanSprites.Format.RGBA8, page, 0, false, false, false, 1, 2, 2);
            shown = rows(commands, target, sprites, buffer, 2);
            assertEquals(BLUE, shown[0]);
            assertEquals(RED, shown[1]);
            assertEquals(GREEN, shown[2]);
        }
    }
}
