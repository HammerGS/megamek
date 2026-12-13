/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanLayerAtlas;
import org.megamek.render.vulkan.VulkanMaterials;

/** Ground marks survive a terrain rebuild, but never a new board generation. Owned by one render session. */
final class VulkanDamage implements AutoCloseable {
    private final GpuGroundDamage ground = new GpuGroundDamage();
    private final VulkanDevice gpu;
    private VulkanLayerAtlas atlas;
    private final float[] parameters = new float[24];
    private VulkanScene.Picking picking;

    VulkanDamage(VulkanDevice gpu) {
        this.gpu = gpu;
    }

    void install(VulkanScene.Picking picking) {
        this.picking = picking;
        ground.update(picking.scene(), gpu.maxImageArrayLayers());
    }

    /** Board changes are applied after the previous installation's submissions retire. */
    void reset() {
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
        ground.dispose();
        picking = null;
    }

    void detach() { picking = null; }

    boolean painting() { return ground.pending(); }

    void advance(float seconds) { ground.advance(seconds); }

    void impact(GpuGroundDamage.Impact impact) {
        ground.impact(picking.scene(), impact, picking.surfaces()::get);
    }

    void scorch(GpuGroundDamage.Scorch scorch) { ground.scorch(scorch); }

    void bind(VkCommandBuffer cmd, VulkanMaterials materials, VulkanCombat combat) {
        ground.paint();
        boolean marked = ground.tileCount() != 0;
        boolean scorched = ground.scorchShown();
        int shocks = combat == null ? 0 : combat.shocks(parameters);
        // Leave a clean board on its static bindings. An untouched directory needs no GPU image.
        if (!marked && !scorched && shocks == 0) {
            if (atlas != null) { atlas.retire(cmd); }
            return;
        }
        if (atlas == null) { atlas = new VulkanLayerAtlas(gpu, GpuGroundDamage.TILE_SIZE); }
        int updates = ground.dirtyLayers();
        if (updates == 0) {
            atlas.retire(cmd);
        } else {
            atlas.begin(cmd, ground.capacityFor(atlas.capacity()), ground.directoryLayers(), updates);
            ground.write(false, atlas::put);
            atlas.end();
        }
        parameters[16] = ground.tileWorldSize();
        parameters[17] = ground.tileColumns();
        parameters[18] = ground.tileRows();
        parameters[19] = shocks;
        parameters[20] = marked ? ground.width() : 0;
        parameters[21] = marked ? ground.height() : 0;
        parameters[22] = scorched ? 1 : 0;
        parameters[23] = ground.scorchHeat();
        materials.overlay(cmd, atlas, parameters);
    }

    @Override
    public void close() { reset(); }
}
