/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanTarget;

/** Compare the same stationary lava and cliff with and without the camera halo, leaving depth and picks intact. */
record VulkanHeatCheck(VulkanBoardSession view, VulkanBuffer readback) {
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
        } finally {
            board.fieldOfView(null);
        }
    }

    /** Drive the production grade with known display-encoded pixels and no LOS mask. */
    private int green(VulkanComposite grade, VulkanTarget target, int red, int green, int blue, float exposure) {
        var cmd = view.commands().begin();
        target.begin(cmd, red / 255f, green / 255f, blue / 255f);
        target.end(cmd);
        var parameters = new float[32];
        parameters[15] = GpuAtmosphere.HEAT_GLOW_STRENGTH;
        var field = new float[32];
        field[20] = exposure;
        grade.drawHeat(cmd, target, parameters, field, null, 0);
        copy(cmd, target);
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
