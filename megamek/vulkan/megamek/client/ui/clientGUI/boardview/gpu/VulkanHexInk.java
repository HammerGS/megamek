/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.io.UncheckedIOException;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSceneSamples;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUi;

/** Grid and label ink over the finished scene, before tactical marks or HUD panels can change the sampled ground. */
final class VulkanHexInk implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanComposite grid;
    private final float[] parameters = new float[32];
    private final Matrix4 inverse = new Matrix4();
    private VulkanSceneSamples samples;
    private BoardScene installed;
    private boolean surface, labels, projected;

    VulkanHexInk(VulkanDevice gpu, long cache, VulkanTarget target, boolean window) throws IOException {
        this.gpu = gpu;
        this.cache = cache;
        grid = window ? new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("hex-grid-overlay.frag")) : null;
    }

    private VulkanSceneSamples samples() throws IOException {
        if (samples == null) { samples = new VulkanSceneSamples(gpu, cache, shader("hex-ink")); }
        return samples;
    }

    void labels(VulkanUi batch, VulkanTarget output, boolean shown) throws IOException {
        labels = shown;
        if (shown && !surface) {
            batch.surface(cache, output, samples(), shader("hex-label.vert"), shader("hex-label.frag"));
            surface = true;
        }
    }

    float[] inverse() { return projected ? inverse.val : null; }

    /** The immutable installed terrain changes only after the previous board's last submission has retired. */
    private void install(BoardScene scene) {
        var cells = samples.reset((8 + 2 * scene.width() * scene.height()) * Float.BYTES).asFloatBuffer();
        float threshold = GpuAtmosphere.OVERLAY_BRIGHTNESS_THRESHOLD;
        float band = GpuAtmosphere.OVERLAY_BRIGHTNESS_HYSTERESIS;
        cells.put(scene.width()).put(scene.height()).put(BoardGeometry.width()).put(BoardGeometry.height())
              .put(GpuColor.linear(threshold)).put(GpuColor.linear(threshold - band))
              .put(GpuColor.linear(threshold + band)).put(.6f * BoardGeometry.hexScale());
        for (var tile : scene.tiles()) {
            int index = 8 + 2 * (tile.coords().getY() * scene.width() + tile.coords().getX());
            cells.put(index, tile.elevation() * BoardGeometry.level());
            cells.put(index + 1, tile.backdrop() == BoardBackdrop.SPACE ? 2 : -1);
        }
        installed = scene;
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanTarget output, BoardCamera board, float[] projection,
          BoardScene scene, boolean wireframe) {
        boolean lines = grid != null && !wireframe && board.isTopDown() && BoardGeometry.gridShade() < 1;
        projected = labels && !board.tactical();
        if (board.tactical() || !lines && !projected) { return 0; }
        if (installed != scene) {
            try {
                samples();
            } catch (IOException failed) {
                throw new UncheckedIOException(failed);
            }
            install(scene);
        }
        inverse.set(projection).inv();
        if (wireframe) {
            // Keep depth occlusion, but leave the ground's learned ink untouched by the bright green edges.
            samples.bind(target, output);
            return 0;
        }
        // Clamp the visible region, including a margin for glyphs or a roof near a clipped edge.
        var visible = board.visibleArea(scene);
        int x = Math.max(0, visible.x - 1), y = Math.max(0, visible.y - 1);
        int width = Math.max(0, Math.min(scene.width(), visible.x + visible.width + 1) - x);
        int height = Math.max(0, Math.min(scene.height(), visible.y + visible.height + 1) - y);
        System.arraycopy(projection, 0, parameters, 0, 16);
        parameters[16] = x;
        parameters[17] = y;
        parameters[18] = width;
        parameters[19] = height;
        samples.sample(cmd, target, output, parameters, Math.ceilDiv(width, 8), Math.ceilDiv(height, 8));
        if (!lines) { return 1; }
        System.arraycopy(inverse.val, 0, parameters, 0, 16);
        parameters[16] = BoardGeometry.width();
        parameters[17] = BoardGeometry.gridShade();
        grid.draw(cmd, target, parameters, samples);
        return 2;
    }

    @Override public void close() {
        if (grid != null) { grid.close(); }
        if (samples != null) { samples.close(); }
    }
}
