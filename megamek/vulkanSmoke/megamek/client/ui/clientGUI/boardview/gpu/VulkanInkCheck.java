/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;

import java.awt.Font;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.clientGUI.boardview.BoardHexText;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.common.board.Coords;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanShapes;

/** Give a roof label a known front surface and illumination, keeping the editor's actual camera and render passes. */
record VulkanInkCheck(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, BoardCamera camera, Coords at) throws IOException {
        var board = view.board();
        var scene = board.scene();
        var label = new BoardHexText("88", 42, new Font(Font.SANS_SERIF, Font.PLAIN, 24), 0xff333333, false, 1);
        var marked = scene.withTiles(scene.tiles().stream().map(tile ->
              tile.withText(at.equals(tile.coords()) ? List.of(label) : List.of())).toList());
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var grid = new VulkanHexInk(view.gpu(), view.filters().cache(), view.target(), true)) {
            var check = new VulkanInkCheck(view, camera, readback);
            for (boolean top : new boolean[] { false, true }) {
                camera.setIsometric(!top);
                board.camera().update(camera);
                if (!top) { check.ruler(at); }
                view.ui().update(board, marked, false, false, "", 1, RulerModel.Snapshot.NONE);
                var matrix = new Matrix4(board.projection());
                float own = BoardGeometry.center(at, 1.25f).prj(matrix).z;
                float front = BoardGeometry.center(at, 25).prj(matrix).z;
                int throughRoof = check.lighter(board.ink(), 0, own);
                int throughFront = check.lighter(board.ink(), 0, front);
                if (throughRoof < 8 || (throughFront > 0) != top) {
                    throw new AssertionError("Roof visibility " + throughRoof + ", foreground " + throughFront + ", top " + top);
                }
                check.hysteresis(board.ink(), own);
                view.ui().update(board, false, false, "", 1, RulerModel.Snapshot.NONE);
                if (top) {
                    // Clipped cells intentionally retain their learned ink. Fit every grid cell before changing light.
                    var focus = camera.focus.cpy();
                    float zoom = camera.camera.zoom;
                    camera.fit(scene);
                    board.camera().update(camera);
                    check.hysteresis(grid, BoardGeometry.center(at, 0).prj(new Matrix4(board.projection())).z);
                    camera.look(focus, zoom);
                    board.camera().update(camera);
                }
            }
        }
        System.out.println("Verified roof labels through their own hex, foreground occlusion and stable grid and label ink");
    }

    /** The ruler's crosshair stays over a foreground obstruction. Only a raised end's stem goes behind it. */
    private void ruler(Coords at) throws IOException {
        int ground = view.board().scene().tile(at).elevation();
        for (int height : new int[] { 0, 3 }) {
            var end = new RulerModel.Endpoint(at, -1, "", height, ground, ground + height, "", "", false, List.of());
            var ruler = new BoardTactical.Ruler(at, null, end.absoluteHeight(), 0, null, null, 0xffffffff, 0);
            var los = new RulerModel.Snapshot(true, 0, end, null, 0, "", "", "", "", true, false, ruler, List.of());
            view.ui().update(view.board(), false, false, "", 1, los);
            int exposed = rulerBrightness(0), behind = rulerBrightness(1);
            if (behind <= 0 || (height == 0 ? exposed != behind : exposed <= behind)) {
                throw new AssertionError("Ruler height " + height + ", exposed " + exposed + ", hidden " + behind);
            }
        }
        System.out.println("Verified raised ruler stem, depth occlusion and ground-level crosshair");
    }

    private int rulerBrightness(float depth) {
        var cmd = clear(0, depth);
        view.ui().draw(cmd, view, null);
        copy(cmd);
        return green();
    }

    private void hysteresis(VulkanHexInk ink, float depth) {
        float threshold = GpuAtmosphere.OVERLAY_BRIGHTNESS_THRESHOLD;
        int dark = lighter(ink, 0, depth);
        int dim = lighter(ink, threshold, depth);
        int bright = lighter(ink, .2f, depth);
        int shade = lighter(ink, threshold, depth);
        if (dark < 8 || dim < 8 || bright != 0 || shade != 0) {
            throw new AssertionError("Unstable ink at the brightness threshold " + List.of(dark, dim, bright, shade));
        }
    }

    static void selection(VulkanBoardSession view, BoardCamera camera, BoardEditorSession.Snapshot hex,
          BoardEditorSession.Snapshot object) throws IOException {
        var target = view.target();
        var board = view.board();
        try (var readback = new VulkanBuffer(view.gpu(), target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var lines = new VulkanShapes(view.gpu(), view.filters().cache(), target)) {
            var check = new VulkanInkCheck(view, camera, readback);
            var marks = new VulkanEditorMarks(lines);
            var stems = lines.retained(0);
            marks.prepare(board.picking(), hex, null);
            if (lines.lineCount() != 6) { throw new AssertionError("Expected one selected hex"); }
            int exposed = check.selection(marks, stems, 0);
            int hidden = check.selection(marks, stems, 1);
            if (!(exposed > hidden && hidden > 0)) {
                throw new AssertionError("Selection brightness exposed " + exposed + " hidden " + hidden);
            }
            marks.prepare(board.picking(), object, null);
            check.selection(marks, stems, 0);
            if (stems.lineCount() != 1) { throw new AssertionError("Missing floating object stem"); }
            var at = hex.selection().getFirst().coords();
            lines.clear();
            GpuHexHover.projection(board.scene(), at, BoardGeometry.level() * 4, lines::line);
            if (lines.lineCount() != 18) { throw new AssertionError("Missing drop column"); }
        }
    }

    private int selection(VulkanEditorMarks marks, VulkanShapes stems, float depth) {
        var cmd = clear(0, depth);
        stems.clear();
        marks.draw(cmd, view.target(), view.board().projection(), stems);
        copy(cmd);
        return green();
    }

    private int green() {
        var pixels = readback.mapped();
        int green = 0;
        for (int i = 0; i < view.target().width() * view.target().height(); i++) {
            green += pixels.get(4 * i + 1) & 255;
        }
        return green;
    }

    private VkCommandBuffer clear(float level, float depth) {
        var target = view.target();
        var commands = view.commands();
        var cmd = commands.begin();
        target.begin(cmd, level, level, level);
        int width = target.width(), height = target.height();
        try (var stack = MemoryStack.stackPush()) {
            var surface = VkClearAttachment.calloc(1, stack).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
            surface.clearValue().depthStencil().depth(depth);
            var rect = VkClearRect.calloc(1, stack).layerCount(1);
            rect.rect().extent().set(width, height);
            vkCmdClearAttachments(cmd, surface, rect);
        }
        target.end(cmd);
        return cmd;
    }

    private void copy(VkCommandBuffer cmd) {
        view.target().copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        view.commands().submit();
        view.commands().await();
    }

    ByteBuffer grid(VulkanHexInk grid) {
        var board = view.board();
        var target = view.target();
        var cmd = view.commands().begin();
        board.render(cmd, target, 0, null);
        grid.draw(cmd, target, target, camera, board.projection(), board.picking().scene(), false);
        copy(cmd);
        return readback.mapped();
    }

    private int lighter(VulkanHexInk ink, float level, float depth) {
        var cmd = clear(level, depth);
        var target = view.target();
        var board = view.board();
        ink.draw(cmd, target, target, camera, board.projection(), board.picking().scene(), false);
        if (ink == board.ink()) { view.ui().draw(cmd, view, null); }
        copy(cmd);
        var pixels = readback.mapped();
        int count = 0, bytes = target.width() * target.height() * 4;
        for (int i = 0; i < bytes; i += 4) {
            if ((pixels.get(i) & 255) > Math.round(level * 255) + 1) { count++; }
            if (pixels.getInt(bytes + i) != 0 || pixels.getFloat(2 * bytes + i) != depth) {
                throw new AssertionError("Ink changed object IDs or depth");
            }
        }
        return count;
    }
}
