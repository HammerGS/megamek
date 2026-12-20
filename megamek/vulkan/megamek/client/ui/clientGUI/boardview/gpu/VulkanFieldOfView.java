/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;

/** The current client's LOS and sensor mask, independent of terrain revisions and unit poses. */
final class VulkanFieldOfView implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanTarget target;
    private final float[] parameters = new float[32];
    private final Matrix4 inverse = new Matrix4();
    private VulkanComposite composite;
    private BoardFieldOfView previous = BoardFieldOfView.EMPTY;
    private int[] mask;
    private long revision;

    VulkanFieldOfView(VulkanDevice gpu, long cache, VulkanTarget target) {
        this.gpu = gpu;
        this.cache = cache;
        this.target = target;
    }

    boolean prepare(BoardFieldOfView field, GpuBoardTuning tuning, GpuHud hud) throws IOException {
        if (!mask(field)) { return false; }
        configure(tuning.fovStyle(), tuning.fovDarkness(), tuning.sensorStyle(), tuning.sensorDarkness(),
              GpuFieldOfView.emphasis(hud));
        return true;
    }

    /** Pack the client's column-major snapshot only when the actual hex classifications or tints change. */
    boolean mask(BoardFieldOfView field) throws IOException {
        if (previous != field) {
            if (!GpuFieldOfView.sameMask(previous, field)) {
                if (!field.active()) {
                    mask = null;
                } else {
                    var cells = field.hexes();
                    if (mask == null || mask.length != cells.size()) { mask = new int[cells.size()]; }
                    for (int i = 0; i < mask.length; i++) { mask[i] = GpuFieldOfView.rgba(cells.get(i)); }
                    revision++;
                }
            }
            previous = field;
        }
        if (mask == null) { return false; }
        if (composite == null) {
            composite = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("fov.frag"));
        }
        parameters[16] = field.width();
        parameters[17] = field.height();
        parameters[18] = BoardGeometry.width();
        parameters[19] = BoardGeometry.height();
        parameters[20] = field.highlightAlpha() / 255f;
        parameters[21] = field.spotting() ? 1 : 0;
        parameters[23] = GpuFieldOfView.DIMMED_DESATURATION;
        return true;
    }

    void configure(GpuFieldOfView.Style normal, float darkness, GpuFieldOfView.Style sensor,
          float sensorDarkness, float emphasis) {
        GpuFieldOfView.effect(parameters, 24, previous, normal, darkness, emphasis);
        GpuFieldOfView.effect(parameters, 28, previous, sensor, sensorDarkness, 0);
    }

    long revision() { return revision; }

    int[] heat(float[] field) {
        System.arraycopy(parameters, 0, field, 0, parameters.length);
        return mask;
    }

    void project(BoardCamera board, VulkanCamera camera) {
        // Invert the projection that wrote D32, including its native reversed near/far mapping in free flight.
        System.arraycopy(inverse.set(camera.camera).inv().val, 0, parameters, 0, 16);
        parameters[22] = GpuFieldOfView.edge(board.camera);
    }

    void draw(VkCommandBuffer cmd, VulkanTarget scene) {
        composite.draw(cmd, scene, parameters, mask, revision);
    }

    @Override
    public void close() {
        if (composite != null) { composite.close(); }
    }
}
