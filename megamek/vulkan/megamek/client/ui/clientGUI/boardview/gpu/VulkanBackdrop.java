/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

import java.io.IOException;
import java.io.UncheckedIOException;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBackground;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanShared;
import org.megamek.render.vulkan.VulkanTarget;

/** The session keeps only pipelines needed by the boards it has seen. Neither writes depth. */
final class VulkanBackdrop implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache, renderPass;
    private final float[] rays = new float[20];
    private final Vector3 source = new Vector3();
    private VulkanBackground gradient, stars;
    private VulkanComposite panorama;
    private final Matrix4 inverse = new Matrix4();
    private final float[] view = new float[32];
    private GpuLightingEnvironment visible;
    private GpuLightingEnvironment imported;
    private VulkanShared<VulkanBuffer> radiance;
    private int[] pixels;
    private long revision;

    VulkanBackdrop(VulkanDevice gpu, long cache, VulkanTarget target) {
        this.gpu = gpu;
        this.cache = cache;
        renderPass = target.renderPass();
    }

    void prepare(boolean space) {
        try {
            if (space && stars == null) {
                stars = new VulkanBackground(gpu, cache, renderPass, shader("space.vert"), shader("space.frag"),
                      rays.length);
            } else if (!space && gradient == null) {
                gradient = new VulkanBackground(gpu, cache, renderPass, shader("backdrop.vert"),
                      shader("backdrop.frag"), 8);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * @param print the tile's place in a whole print, as {@link VulkanBoardRenderer#printTile} keeps it, so the stars
     *              run on across tiles; null on screen
     */
    void draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera board, float[] palette,
          Vector3 sun, float[] light, float seconds, boolean relative, float[] print) {
        if (palette != null) {
            gradient.draw(cmd, target, 2 * (GpuAtmosphere.BACKDROP_ROWS + 1), palette);
            return;
        }
        var camera = board.camera;
        // A parallel camera uses the same angular field at every zoom. Ignore view translation in both
        // modes. Unprojecting a far and a near position loses precision, especially during long pans.
        float sy = camera.perspective ? 1 / camera.projection.val[Matrix4.M11] : .85f;
        float sx = camera.perspective ? 1 / camera.projection.val[Matrix4.M00]
              : sy * (print == null ? camera.viewportWidth / camera.viewportHeight : print[4]);
        float[] view = camera.view.val;
        source.set(sun);
        if (relative) {
            // The camera rotation cancels its inverse exactly in this mode, including at the poles.
            rays[0] = rays[1] = rays[5] = rays[6] = rays[8] = rays[10] = 0;
            rays[2] = -1;
            rays[4] = sx;
            rays[9] = sy;
            source.rot(camera.view);
        } else {
            for (int i = 0; i < 3; i++) {
                rays[i] = -view[4 * i + 2];
                rays[i + 4] = sx * view[4 * i];
                rays[i + 8] = sy * view[4 * i + 1];
            }
        }
        if (print != null) {
            // The tile spans part of the print's rays: offset the centre ray, then shrink the spans.
            float x = 2 * print[0] - 1 + print[2], y = 2 * print[1] - 1 + print[3];
            for (int i = 0; i < 3; i++) {
                rays[i] += x * rays[i + 4] - y * rays[i + 8];
                rays[i + 4] *= print[2];
                rays[i + 8] *= print[3];
            }
        }
        rays[3] = seconds;
        rays[12] = source.x;
        rays[13] = source.y;
        rays[14] = source.z;
        float peak = Math.max(light[0], Math.max(light[1], light[2]));
        rays[15] = Math.min(1, peak);
        for (int i = 0; i < 3; i++) { rays[16 + i] = light[i] / Math.max(peak, 1e-8f); }
        stars.draw(cmd, target, 3, rays);
    }

    /** The generated sky uses the analytic fit. Only an imported panorama needs directional samples. */
    VulkanShared<VulkanBuffer> radiance(GpuLightingEnvironment image) {
        if (image != null && image.generated) { image = null; }
        if (image == imported) { return radiance; }
        VulkanShared<VulkanBuffer> next = null;
        if (image != null) {
            int stride = GpuLightingEnvironment.FILTER_WIDTH;
            int texels = stride * GpuLightingEnvironment.FILTER_HEIGHT;
            var buffer = new VulkanBuffer(gpu, texels * 4 * Float.BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
            try {
                image.write(buffer.mapped().asFloatBuffer(), stride, 0);
                next = new VulkanShared<>(buffer, VulkanBuffer::close);
            } catch (RuntimeException | Error failure) {
                buffer.close();
                throw failure;
            }
        }
        if (radiance != null) { radiance.close(); }
        imported = image;
        radiance = next;
        return radiance;
    }

    /** Replace only bare sky, before glass, water refraction and weather. */
    void lightingSky(VkCommandBuffer cmd, VulkanTarget target, BoardCamera board, float[] projection,
          BoardAtmosphere.Lighting lighting, float exposure) {
        if (panorama == null) {
            try {
                panorama = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("lighting-sky.frag"));
            } catch (IOException failure) { throw new UncheckedIOException(failure); }
        }
        if (visible != lighting.environmentImage()) {
            visible = lighting.environmentImage();
            pixels = visible.panorama();
            revision++;
        }
        VulkanCamera.pixelToWorld(inverse, projection, target.width(), target.height());
        System.arraycopy(inverse.val, 0, view, 0, 16);
        view[16] = target.width();
        view[17] = target.height();
        view[18] = exposure * lighting.environmentGain();
        view[19] = board.perspective() ? 1 : 0;
        view[20] = GpuLightingEnvironment.WIDTH;
        view[21] = GpuLightingEnvironment.HEIGHT;
        panorama.draw(cmd, target, view, pixels, revision);
    }

    @Override
    public void close() {
        if (radiance != null) { radiance.close(); }
        if (panorama != null) { panorama.close(); }
        if (stars != null) { stars.close(); }
        if (gradient != null) { gradient.close(); }
    }
}
