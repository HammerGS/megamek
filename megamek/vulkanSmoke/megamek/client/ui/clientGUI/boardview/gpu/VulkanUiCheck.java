/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import com.badlogic.gdx.math.Vector3;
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
        view.ui().update(view.board(), false, false, card, 1);
        var first = check.draw();
        VulkanBoardPreview.save(first, output);
        int normal = check.coverage(first, 1);
        var colors = ByteBuffer.allocate(bytes).put(0, first, 0, bytes);
        if (!colors.equals(check.draw().slice(0, bytes))) {
            throw new AssertionError("Unchanged card flickered on redraw");
        }
        view.ui().update(view.board(), false, false, card, 1.5f);
        int large = check.coverage(check.draw(), 1.5f);
        if (large <= normal) { throw new AssertionError("Increasing UI scale did not enlarge the card"); }
        view.ui().update(view.board(), false, false, "", 1);
        if (!clean.equals(check.draw())) { throw new AssertionError("Dismissing the card changed the board"); }
        check.blend();
        System.out.printf("Verified hex card at 1x and 1.5x (%d and %d pixels), stable picks and sRGB blending%n",
              normal, large);
    }

    static void tactical(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path output)
          throws IOException {
        var board = view.board();
        var scene = board.scene();
        for (int turn = 0; turn < 2; turn++) {
            if (turn == 1) { camera.orbit(60, 0); }
            var plain = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            int bytes = plain.remaining();
            var original = ByteBuffer.allocate(bytes).order(plain.order()).put(0, plain, 0, bytes);
            var check = new VulkanUiCheck(view, readback, original);
            view.ui().update(board, false, true, "", 1);
            var pixels = check.draw();
            if (turn == 0) { VulkanBoardPreview.save(pixels, output); }
            int chips = check.depthChips(camera, pixels);
            var outlined = ByteBuffer.allocate(bytes / 3).put(0, pixels, 0, bytes / 3);
            view.ui().update(board, false, false, "", 1);
            if (chips > 0 && outlined.equals(check.draw().slice(0, bytes / 3))) {
                throw new AssertionError("Disabling label outlines left identical pixels");
            }
            view.ui().update(board, false, true, "", 1);
            if (!outlined.equals(check.draw().slice(0, bytes / 3))) {
                throw new AssertionError("Tactical label redraw was not stable");
            }
            System.out.printf("Verified tactical text at %d degrees with %d water labels%n", turn * 60, chips);
        }
        camera.orbit(-60, 0);
        camera.fit(scene);
        view.ui().clear();
    }

    /** A water chip must be centered on the projected hex even when rotated. */
    private int depthChips(BoardCamera camera, ByteBuffer pixels) {
        int width = view.target().width(), height = view.target().height(), count = 0;
        for (var tile : view.board().scene().tiles()) {
            if (!tile.liquid().present() || tile.waterDepth() <= 0 || tile.frozen()) { continue; }
            var center = new Vector3(BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
                  tile.elevation() * BoardGeometry.level()).prj(camera.camera.combined);
            int cx = Math.round((1 + center.x) * width * .5f), cy = Math.round((1 - center.y) * height * .5f);
            int half = Math.round(12 / camera.camera.zoom);
            if (half < 3 || cx < half || cy < half || cx + half >= width || cy + half >= height) { continue; }
            int changed = 0;
            for (int y = cy - half; y <= cy + half; y++) {
                for (int x = cx - half; x <= cx + half; x++) {
                    int p = 4 * (y * width + x);
                    if (pixels.getInt(p) != clean.getInt(p)) { changed++; }
                }
            }
            if (changed < 3) { throw new AssertionError("Missing tactical depth at " + tile.coords()); }
            count++;
        }
        return count;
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
        var batch = view.ui().panel();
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
