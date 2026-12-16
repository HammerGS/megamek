/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUploads;

/** Ice shares the board colour pass. Only free-standing sheets write new support depth and picking IDs. */
final class VulkanIcePass implements AutoCloseable {
    final VulkanMaterials materials;
    final int first;
    private final int end;
    private final int[] ranges;
    private VulkanMeshPass sheets, coats;

    VulkanIcePass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanScene.Revision revision, VulkanShadow shadow,
          float anisotropy, VulkanMaterials.Sky sky, VulkanMaterials.TextureCache textures) throws IOException {
        var plan = revision.ice();
        first = plan.firstSheet();
        end = revision.opaqueDraws();
        ranges = plan.coats();
        var maps = plan.maps();
        var layout = VulkanMaterials.Layers.triplets(maps.size(), maps.levels(), 1);
        if (textures != null) {
            textures.prepare(gpu, layout, maps.color(), maps.data(), null, null, null, null, plan.grid());
        }
        materials = new VulkanMaterials(gpu, layout, shadow, sky, anisotropy, textures, null, plan.grid(),
              VulkanMaterials.Terrain.NONE);
        try {
            var vertex = shader("ice.vert");
            long renderPass = target.renderPass();
            if (first < end) {
                sheets = VulkanMeshPass.coverage(gpu, cache, renderPass, materials, vertex, shader("ice.frag"),
                      target.snapshotLayout());
            }
            if (ranges.length > 0) {
                coats = VulkanMeshPass.coat(gpu, cache, renderPass, materials, vertex, shader("ice-coat.frag"));
            }
        } catch (IOException | RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    void upload(VulkanUploads uploads, VulkanIce.Plan plan) {
        materials.upload(uploads, plan.maps().color(), plan.maps().data(), null, null, null, null, null, plan.grid());
    }

    int coat(VkCommandBuffer cmd, VulkanIndexedBatch batch, int width, int height, float[] camera, VulkanSection cut) {
        int calls = 0;
        if (coats != null) {
            coats.bind(cmd, width, height, camera);
            for (int i = 0; i < ranges.length; i += 2) {
                if (cut == null) { calls += batch.draw(cmd, coats, ranges[i], ranges[i + 1] - ranges[i]); }
                else { cut.draw(cmd, batch, ranges[i], ranges[i + 1]); }
            }
        }
        return calls;
    }

    int sheets(VkCommandBuffer cmd, VulkanIndexedBatch batch, int width, int height, float[] camera,
          long snapshot, VulkanSection cut) {
        sheets.bind(cmd, width, height, camera, snapshot);
        if (cut == null) { return batch.draw(cmd, sheets, first, end - first); }
        cut.draw(cmd, batch, first, end);
        return 0;
    }

    @Override public void close() {
        if (coats != null) { coats.close(); }
        if (sheets != null) { sheets.close(); }
        materials.close();
    }
}
