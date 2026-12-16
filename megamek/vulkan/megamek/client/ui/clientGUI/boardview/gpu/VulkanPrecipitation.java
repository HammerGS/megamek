/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.ByteBuffer;

import com.badlogic.gdx.graphics.Color;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanBillboards;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanVolumes;

/** The weather pool lives for the session. Only the volume, lighting and active counts change between frames. */
final class VulkanPrecipitation implements AutoCloseable {
    private static final GpuWeatherParticles.Kind[] KINDS = GpuWeatherParticles.Kind.values();
    private final GpuWeatherParticles.Volume volume = new GpuWeatherParticles.Volume();
    private final int[] counts = new int[KINDS.length];
    private final float[] parameters = new float[32];
    private final VulkanBillboards particles;

    VulkanPrecipitation(VulkanDevice gpu, long cache, VulkanTarget target, VulkanVolumes volumes) throws IOException {
        var vertices = new ByteBuffer[KINDS.length];
        var fragments = new ByteBuffer[KINDS.length];
        for (int i = 0; i < KINDS.length; i++) {
            vertices[i] = shader(KINDS[i].source.replace(".glsl", ".vert"));
            fragments[i] = shader(KINDS[i].source.replace(".glsl", ".frag"));
        }
        particles = new VulkanBillboards(gpu, cache, target, volumes, GpuWeatherParticles.seeds(), parameters.length,
              vertices, fragments);
    }

    void configure(BoardAtmosphere.Effects effects, BoardAtmosphere.Lighting lighting, float gain) {
        var light = GpuAtmosphere.sceneParticleLight(lighting);
        // Keep the light direction and its direct fraction in one word of the 128-byte push block.
        var ray = lighting.direction();
        parameters[25] = Color.toFloatBits(.5f - .5f * ray.x, .5f - .5f * ray.y, .5f - .5f * ray.z,
              lighting.directShare());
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
        parameters[24] = Float.intBitsToFloat(Short.toUnsignedInt(Float.floatToFloat16(volume.velocity.x))
              | (Float.floatToFloat16(volume.velocity.y) << 16));
        parameters[26] = 2f / target.height();
        // Pack travel into the spare floats on either side of the aligned light vector.
        parameters[27] = volume.travel.x;
        parameters[31] = volume.travel.y;
        return particles.draw(cmd, target, parameters, counts);
    }

    @Override
    public void close() { particles.close(); }
}
