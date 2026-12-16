/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;

import com.badlogic.gdx.math.Matrix4;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;

/** Grid and label ink over the finished scene, before tactical marks or HUD panels can change the sampled ground. */
final class VulkanHexInk implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanComposite grid;
    private final float[] parameters = new float[32];
    private final Matrix4 inverse = new Matrix4();

    VulkanHexInk(VulkanDevice gpu, long cache, VulkanTarget target, boolean window) throws IOException {
        this.gpu = gpu;
        this.cache = cache;
        grid = window ? new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("hex-grid-overlay.frag")) : null;
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanTarget output, BoardCamera board, float[] projection,
          BoardScene scene, boolean wireframe) {
        if (grid == null || wireframe || board.tactical() || !board.isTopDown() || BoardGeometry.gridShade() >= 1) {
            return 0;
        }
        System.arraycopy(inverse.set(projection).inv().val, 0, parameters, 0, 16);
        parameters[16] = BoardGeometry.width();
        parameters[17] = BoardGeometry.gridShade();
        grid.draw(cmd, target, parameters);
        return 1;
    }

    @Override public void close() { if (grid != null) { grid.close(); } }
}
