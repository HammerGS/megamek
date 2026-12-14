/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.ByteBuffer;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanBillboards;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;

/** The weather pool lives for the session. Only the volume, lighting and active counts change between frames. */
final class VulkanPrecipitation implements AutoCloseable {
    private static final GpuWeatherParticles.Kind[] KINDS = GpuWeatherParticles.Kind.values();
    private final GpuWeatherParticles.Volume volume = new GpuWeatherParticles.Volume();
    private final int[] counts = new int[KINDS.length];
    private final float[] parameters = new float[32];
    private final VulkanBillboards particles;

    VulkanPrecipitation(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        var vertices = new ByteBuffer[KINDS.length];
        var fragments = new ByteBuffer[KINDS.length];
        for (int i = 0; i < KINDS.length; i++) {
            vertices[i] = shader(KINDS[i].source.replace(".glsl", ".vert"));
            fragments[i] = shader(KINDS[i].source.replace(".glsl", ".frag"));
        }
        particles = new VulkanBillboards(gpu, cache, target, GpuWeatherParticles.seeds(), parameters.length,
              vertices, fragments);
    }

    void configure(BoardAtmosphere.Effects effects, BoardAtmosphere.Lighting lighting, float gain) {
        var light = GpuAtmosphere.sceneParticleLight(lighting);
        // The final vec3 in the push block starts at a 16-byte boundary after the wind vector.
        parameters[28] = light.r * gain;
        parameters[29] = light.g * gain;
        parameters[30] = light.b * gain;
        for (int i = 0; i < counts.length; i++) { counts[i] = KINDS[i].count(effects); }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection, BoardScene scene,
          BoardAtmosphere.Effects effects, float seconds) {
        if (!volume.update(camera.camera, scene, effects, seconds)) { return 0; }
        System.arraycopy(projection, 0, parameters, 0, 16);
        parameters[16] = volume.origin.x;
        parameters[17] = volume.origin.y;
        parameters[18] = volume.origin.z;
        parameters[19] = seconds;
        parameters[20] = volume.extent.x;
        parameters[21] = volume.extent.y;
        parameters[22] = volume.extent.z;
        parameters[23] = BoardGeometry.level();
        parameters[24] = volume.velocity.x;
        parameters[25] = volume.velocity.y;
        parameters[26] = 2f / target.height();
        // Pack travel into the spare floats on either side of the aligned light vector.
        parameters[27] = volume.travel.x;
        parameters[31] = volume.travel.y;
        return particles.draw(cmd, target, parameters, counts);
    }

    @Override
    public void close() { particles.close(); }
}
