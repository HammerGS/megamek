/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK11.vkCmdClearAttachments;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import megamek.common.board.Coords;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanTarget;

/** Compare the same stationary lava and cliff with and without the camera halo, leaving depth and picks intact. */
record VulkanHeatCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int SIGHT = 0, SENSORS = 1, BEYOND = 2;

    void verify() throws IOException {
        var board = view.board();
        var grade = board.weather().molten(view.gpu(), view.filters().cache(), view.target(), true);
        // Probe the partial downsample blocks at odd viewport sizes before drawing the full board.
        try (var sample = new VulkanTarget(view.gpu(), 31, 23)) {
            int hot = green(grade, sample, 255, 122, 5, 1);
            sample.resize(43, 29);
            int white = green(grade, sample, 255, 251, 251, 1);
            int ochre = green(grade, sample, 222, 122, 5, 1);
            int night = green(grade, sample, 255, 122, 5, 8);
            if (hot <= 125 || white != 251 || ochre != 122 || night != hot) {
                throw new AssertionError("Glow selection " + hot + "/" + night
                      + ", white " + white + ", ochre " + ochre);
            }
        }
        var scene = board.scene();
        int centre = VulkanScene.id(scene, new Coords(3, 3));
        var cells = new ArrayList<>(Collections.nCopies(scene.tiles().size(), BoardFieldOfView.Hex.VISIBLE));
        var sand = new BoardAtmosphere.Effects(0, 0, 0, 1, 0, 1, 0);
        try (var visibility = new VulkanFieldOfView(view.gpu(), view.filters().cache(), view.target())) {
            visibility.mask(new BoardFieldOfView(scene.width(), scene.height(), cells, 255, 0, true, false, false));
            visibility.configure(GpuFieldOfView.Style.DIMMED, 1, GpuFieldOfView.Style.FOG_OF_WAR, 1, 0);
            board.fieldOfView(visibility);
            int mist = halo(new BoardAtmosphere.Settings(13, 0, 1, 6, 0, 0));
            int dust = halo(new BoardAtmosphere.Settings(13, 0, 0, 6, 0, 0, sand));
            int clear = halo(BoardAtmosphere.DEFAULTS);
            cells.set(centre - 1, new BoardFieldOfView.Hex(BoardFieldOfView.Visibility.BLOCKED, 0));
            visibility.mask(new BoardFieldOfView(scene.width(), scene.height(), cells, 255, 0, true, false, false));
            int blocked = blocked(visibility);
            System.out.printf("Heat on dark rock: %d clear, %d fog, %d sand, %d hidden pixels%n",
                  clear, mist, dust, blocked);
            if (clear < 100 || mist == 0 || dust == 0 || mist >= clear || dust >= clear || blocked != 0) {
                throw new AssertionError("Expected visible heat with weather and line-of-sight attenuation");
            }
            shading(visibility);
        } finally {
            board.fieldOfView(null);
        }
    }

    /**
     * The pool stays in sight. LOS misses the high ground and the upper half of the bank, which sensors still cover; the
     * rest of the low ground lies beyond sensors too. Each darkness shades exactly the surfaces inside its own hexes.
     */
    private void shading(VulkanFieldOfView visibility) throws IOException {
        var board = view.board();
        var scene = board.scene();
        board.weather().molten(view.gpu(), view.filters().cache(), view.target(), false);
        board.fieldOfView(null);
        var bare = frame();
        var cells = new ArrayList<BoardFieldOfView.Hex>();
        for (var tile : scene.tiles()) {
            int kind = kind(tile.coords());
            cells.add(kind == SIGHT ? BoardFieldOfView.Hex.VISIBLE : kind == SENSORS
                  ? new BoardFieldOfView.Hex(BoardFieldOfView.Visibility.SENSOR, 0)
                  : new BoardFieldOfView.Hex(BoardFieldOfView.Visibility.BLOCKED, 0, true));
        }
        visibility.mask(new BoardFieldOfView(scene.width(), scene.height(), cells, 255, 0, true, false, false));
        board.fieldOfView(visibility);
        visibility.configure(GpuFieldOfView.Style.DIMMED, 0, GpuFieldOfView.Style.FOG_OF_WAR, 0, 0);
        var clear = frame();
        var owners = owners(clear);
        visibility.configure(GpuFieldOfView.Style.DIMMED, 1, GpuFieldOfView.Style.FOG_OF_WAR, 0, 0);
        int outOfSight = shaded(clear, frame(), owners, SENSORS);
        visibility.configure(GpuFieldOfView.Style.DIMMED, 0, GpuFieldOfView.Style.FOG_OF_WAR, 1, 0);
        int outOfRange = shaded(clear, frame(), owners, BEYOND);
        board.fieldOfView(null);
        if (!bare.equals(frame())) { throw new AssertionError("LOS shading outlived its mask"); }
        System.out.printf("Verified LOS darkness on %d and sensor darkness on %d pixels of their own "
              + "hexes, an untouched pool and a clean frame without the mask%n", outOfSight, outOfRange);
    }

    private static int kind(Coords at) {
        return at.equals(new Coords(3, 3)) ? SIGHT : at.getY() < 3 ? SENSORS : BEYOND;
    }

    /** The class of the hex whose footprint holds each pixel's surface, or -1 near a hex edge, which carries the contour. */
    private int[] owners(ByteBuffer frame) {
        var board = view.board();
        var scene = board.scene();
        int w = view.target().width(), h = view.target().height(), plane = w * h * Integer.BYTES;
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), w, h);
        float margin = .03f * BoardGeometry.width();
        var point = new Vector3();
        var owners = new int[w * h];
        for (int i = 0; i < owners.length; i++) {
            owners[i] = -1;
            if (frame.getInt(plane + i * Integer.BYTES) == 0) { continue; }
            point.set(i % w + .5f, i / w + .5f, frame.getFloat(2 * plane + i * Float.BYTES)).prj(inverse);
            var tile = BoardGeometry.tile(scene, point.x, point.y);
            if (tile != null && tile == BoardGeometry.tile(scene, point.x - margin, point.y)
                  && tile == BoardGeometry.tile(scene, point.x + margin, point.y)
                  && tile == BoardGeometry.tile(scene, point.x, point.y - margin)
                  && tile == BoardGeometry.tile(scene, point.x, point.y + margin)) {
                owners[i] = kind(tile.coords());
            }
        }
        return owners;
    }

    /**
     * The pixels of the shaded class change and no others, but for one in a hundred a GPU may round alike. Depth and
     * ownership never change.
     */
    private static int shaded(ByteBuffer clear, ByteBuffer frame, int[] owners, int target) {
        int plane = owners.length * Integer.BYTES;
        if (!clear.slice(plane, 2 * plane).equals(frame.slice(plane, 2 * plane))) {
            throw new AssertionError("LOS shading changed depth or ownership");
        }
        int[] seen = new int[3], wrong = new int[3];
        for (int i = 0; i < owners.length; i++) {
            int kind = owners[i];
            if (kind < 0) { continue; }
            seen[kind]++;
            if ((clear.getInt(i * Integer.BYTES) != frame.getInt(i * Integer.BYTES)) != (kind == target)) { wrong[kind]++; }
        }
        boolean stray = false;
        for (int kind = 0; kind < 3; kind++) { stray |= wrong[kind] * 100 > seen[kind]; }
        if (Arrays.stream(seen).min().orElseThrow() < 1000 || stray) {
            throw new AssertionError("Shading class " + target + " got wrong pixels " + Arrays.toString(wrong)
                  + " of " + Arrays.toString(seen));
        }
        return seen[target];
    }

    private ByteBuffer frame() {
        VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 1, 0);
        return reference().order(readback.mapped().order());
    }

    /** Drive the production grade with known display-encoded pixels and no LOS mask. */
    private int green(VulkanComposite grade, VulkanTarget target, int red, int green, int blue, float exposure) {
        var cmd = view.commands().begin();
        target.begin(cmd, red / 255f, green / 255f, blue / 255f);
        // A hot surface reaches the last partial block. Leave the first column at sky depth so that
        // identical input colour checks both sides of an exposed board edge.
        try (var stack = MemoryStack.stackPush()) {
            var surface = VkClearAttachment.calloc(1, stack).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
            surface.clearValue().depthStencil().depth(.5f);
            var rect = VkClearRect.calloc(1, stack).layerCount(1);
            rect.rect().offset().set(1, 0);
            rect.rect().extent().set(target.width() - 1, target.height());
            vkCmdClearAttachments(cmd, surface, rect);
        }
        target.end(cmd);
        var parameters = new float[32];
        parameters[15] = GpuAtmosphere.HEAT_GLOW_STRENGTH;
        var field = new float[32];
        field[20] = exposure;
        grade.drawHeat(cmd, target, parameters, field, null, 0);
        copy(cmd, target);
        if ((readback.mapped().get(1) & 255) != green) { throw new AssertionError("Heat tinted the backdrop"); }
        return readback.mapped().get((target.width() * target.height() - 1) * 4 + 1) & 255;
    }

    private void copy(VkCommandBuffer cmd, VulkanTarget target) {
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        view.commands().submit();
        view.commands().await();
    }

    /** Re-grade the unchanged bright scene with a blocked source, before any LOS tint can hide leaked light. */
    private int blocked(VulkanFieldOfView visibility) throws IOException {
        var target = view.target();
        var grade = view.board().weather().molten(view.gpu(), view.filters().cache(), target, true);
        var base = reference();
        var parameters = new float[32];
        parameters[15] = GpuAtmosphere.HEAT_GLOW_STRENGTH;
        var field = new float[32];
        var cells = visibility.heat(field);
        field[20] = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS).exposure(0);
        var cmd = view.commands().begin();
        grade.drawHeat(cmd, target, parameters, field, cells, visibility.revision());
        copy(cmd, target);
        return warmed(base);
    }

    private int halo(BoardAtmosphere.Settings sky) throws IOException {
        var board = view.board();
        var target = view.target();
        board.atmosphere(sky);
        board.weather().molten(view.gpu(), view.filters().cache(), target, false);
        VulkanBoardPreview.render(board, target, view.commands(), readback, 1, 0);
        var base = reference();
        board.weather().molten(view.gpu(), view.filters().cache(), target, true);
        VulkanBoardPreview.render(board, target, view.commands(), readback, 1, 0);
        return warmed(base);
    }

    private ByteBuffer reference() {
        var frame = readback.mapped();
        return ByteBuffer.allocate(frame.remaining()).put(frame.duplicate()).flip();
    }

    private int warmed(ByteBuffer base) {
        var warm = readback.mapped();
        int plane = view.target().width() * view.target().height() * Integer.BYTES;
        if (!base.slice(plane, 2 * plane).equals(warm.slice(plane, 2 * plane))) {
            throw new AssertionError("Heat glow changed ownership or depth");
        }
        int halo = 0;
        for (int i = 0; i < plane; i += Integer.BYTES) {
            // The pool and its dark rim share a hex. Count only cool pixels away from the orange source.
            if ((base.get(i) & 255) >= 175) { continue; }
            int red = (warm.get(i) & 255) - (base.get(i) & 255);
            int blue = (warm.get(i + 2) & 255) - (base.get(i + 2) & 255);
            if (red > 3 && red > blue + 2) { halo++; }
        }
        return halo;
    }
}
