/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;

import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanSkyVisibility;

/** Compare the computed horizon in each compass quadrant with the board's CPU search before interpolation. */
final class VulkanSkyCheck {
    private VulkanSkyCheck() { }

    static void verify(VulkanBoardSession view, VulkanBuffer readback) throws IOException {
        float cell = BoardRelief.metres(BoardSkyVisibility.CELL_METRES);
        float layer = cell * .5f;
        var flat = new BoardSkyVisibility.Field(1, 1, 1, 0, 0, 0, cell, layer, new float[1], new float[1]);
        compare(view, readback, flat, 0);

        // Odd extents exercise partial workgroups. Two unequal walls hide different quarters of the sky.
        int width = 19, height = 13;
        float[] heights = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int at = y * width + x;
                if (x + y < 4 || (x == 8 && y == 6)) { heights[at] = Float.NaN; }
                else if (x >= 12 && y >= 2) { heights[at] = 5 * layer; }
                else if (x < 7 && y >= 9) { heights[at] = 3 * layer; }
            }
        }
        // A narrow alley remains at ground level even where the structure's half-cell reach spans it.
        float[] floors = heights.clone();
        for (int y = 3; y < height; y++) { floors[y * width + 15] = 0; }
        var relief = new BoardSkyVisibility.Field(width, height, 9, 0, 0, -2 * layer, cell, layer, heights, floors);
        // An abandoned terrain replacement can release its volume before the first binding or readback.
        var before = view.gpu().memoryUsage();
        trace(view, relief).close();
        if (!view.gpu().memoryUsage().equals(before)) { throw new AssertionError("Abandoned sky search leaked"); }
        // Allow one byte step for the final normalized image conversion.
        compare(view, readback, relief, 1);
    }

    private static VulkanSkyVisibility trace(VulkanBoardSession view, BoardSkyVisibility.Field field) throws IOException {
        return new VulkanSkyVisibility(view.gpu(), VK_NULL_HANDLE, VulkanSpirv.shader("sky-volume"),
              field.width(), field.height(), field.layers(), field.z(), field.layer(), field.heights(), field.floors(),
              field.rays());
    }

    private static void compare(VulkanBoardSession view, VulkanBuffer readback, BoardSkyVisibility.Field field,
          int tolerance) throws IOException {
        var commands = view.commands();
        try (var sky = trace(view, field)) {
            var cmd = commands.begin();
            sky.readback(cmd, readback);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
        }
        var expected = BoardSkyVisibility.reference(field);
        var actual = readback.mapped();
        for (int i = 0; i < expected.length; i++) {
            int ref = expected[i] & 255;
            int value = actual.get(i) & 255;
            if (Math.abs(value - ref) > tolerance) {
                int row = i / 4 / field.width();
                throw new AssertionError("Sky visibility at (" + i / 4 % field.width() + ", " + row % field.height()
                      + ", " + row / field.height() + "), quadrant " + i % 4 + " expected " + ref + ", got " + value);
            }
        }
        System.out.printf("Verified %d sky visibility texels against the CPU horizon search%n", expected.length / 4);
    }
}
