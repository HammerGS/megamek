/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;

/** Compare the live corner card against the identical board at a fixed clock, including both picking planes. */
record VulkanUiCheck(VulkanBoardSession view, VulkanBuffer readback, ByteBuffer clean) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, Path output, String card) throws IOException {
        int width = view.target().width(), height = view.target().height();
        int bytes = width * height * 4;
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        // Every submission reuses the mapped buffer.
        var clean = ByteBuffer.allocate(3 * bytes).order(pixels.order()).put(0, pixels, 0, 3 * bytes);
        var check = new VulkanUiCheck(view, readback, clean);
        view.ui().updateCard(card, width, height, 1);
        var first = check.draw();
        VulkanBoardPreview.save(first, output);
        int normal = check.coverage(first, 1);
        var colors = ByteBuffer.allocate(bytes).put(0, first, 0, bytes);
        if (!colors.equals(check.draw().slice(0, bytes))) {
            throw new AssertionError("Unchanged card flickered on redraw");
        }
        view.ui().updateCard(card, width, height, 1.5f);
        int large = check.coverage(check.draw(), 1.5f);
        if (large <= normal) { throw new AssertionError("Increasing UI scale did not enlarge the card"); }
        view.ui().updateCard("", width, height, 1);
        if (!clean.equals(check.draw())) { throw new AssertionError("Dismissing the card changed the board"); }
        check.blend();
        System.out.printf("Verified hex card at 1x and 1.5x (%d and %d pixels), stable picks and sRGB blending%n",
              normal, large);
    }

    private ByteBuffer draw() {
        var commands = view.commands();
        var target = view.target();
        var cmd = commands.begin();
        view.board().render(cmd, target, 0, null);
        view.ui().draw(cmd);
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        var pixels = readback.mapped();
        int bytes = target.width() * target.height() * 4;
        if (!clean.slice(bytes, bytes * 2).equals(pixels.slice(bytes, bytes * 2))) {
            throw new AssertionError("UI changed object IDs or depth");
        }
        return pixels;
    }

    private int coverage(ByteBuffer pixels, float scale) {
        int width = view.target().width(), height = view.target().height();
        int bytes = width * height * 4;
        int gap = Math.round(GpuBoardHud.GAP * scale);
        int right = width - gap, left = right - Math.round(GpuMapHexCard.WIDTH * scale);
        int changed = 0, text = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (pixels.getInt(i) == clean.getInt(i)) { continue; }
            int x = i / 4 % width, y = i / 4 / width;
            if (x < left || x >= right || y >= height - gap) {
                throw new AssertionError("Card changed board outside its bounds at " + x + "," + y);
            }
            changed++;
            // The panel and rule are dark. Require actual bright glyphs clear of its edges.
            if (x > left + gap && x < right - gap && (pixels.get(i + 1) & 255) > 180) { text++; }
        }
        if (changed < 1000 || text < 16) {
            throw new AssertionError("Missing card or text at scale " + scale + " (" + changed
                  + " pixels, " + text + " bright)");
        }
        return changed;
    }

    private void blend() throws IOException {
        var batch = view.ui().batch();
        try {
            batch.rectangle(0, 0, 4, 4, 0xff000000);
            batch.rectangle(0, 0, 4, 4, 0x80ffffff);
            var pixels = draw();
            for (int i = 0; i < 3; i++) {
                int value = pixels.get(i) & 255;
                if (Math.abs(value - 188) > 2) {
                    throw new AssertionError("Expected half-white over black near sRGB 188, got " + value);
                }
            }
        } finally {
            batch.clear();
        }
    }
}
