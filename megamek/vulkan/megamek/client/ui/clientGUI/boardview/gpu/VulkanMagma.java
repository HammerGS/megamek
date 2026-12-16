/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;

import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import megamek.client.ui.clientGUI.boardview.gpu.GpuMaterialMaps.Layout;
import megamek.client.ui.clientGUI.boardview.gpu.VulkanSurfaceMaps.Surface;
import org.megamek.render.vulkan.VulkanMaterials;

/** Full-resolution repeating volcanic materials. When both are present, molten precedes crust in every mip. */
record VulkanMagma(int size, int levels, int layers, ByteBuffer color, ByteBuffer data, float[] parameters,
      VulkanMaterials.Water field, boolean crust, Heat heat, GpuLavaMotion motion) {
    /** Populated with the board lights. The projected bounds limit the scene colour copy. */
    static final class Heat {
        final FloatArray plumes = new FloatArray();
        final BoundingBox bounds = new BoundingBox().inf();

        void add(float x, float y, float z, float radius, float height) {
            plumes.add(x, y, z, radius);
            plumes.add(height);
            bounds.ext(x - radius, y - radius, z - height);
            bounds.ext(x + radius, y + radius, z + height);
        }
    }

    private static Surface load(GpuAssets assets, boolean molten) {
        String name = GpuAssets.magmaName(molten);
        return new Surface(assets.definition(name), assets.coverage(name), molten ? 24 : 12, Layout.RELIEF,
              molten ? Layout.MOLTEN_HEAT : Layout.CRUST_HEAT);
    }

    static VulkanMagma prepare(GpuAssets assets, GpuWaterShader.Field.Prepared atlas, boolean crust,
          GpuLavaMotion motion) {
        if (atlas == null && !crust) { return null; }
        var surfaces = new ArrayList<Surface>(2);
        var parameters = new float[8];
        VulkanMaterials.Water field = null;
        if (atlas != null) {
            var lava = load(assets, true);
            surfaces.add(lava);
            field = new VulkanMaterials.Water(atlas.width(), atlas.height(), ByteBuffer.wrap(atlas.pixels()),
                  0, null, null);
            parameters[0] = 1f / (atlas.spacing() * atlas.width());
            parameters[1] = 1f / (atlas.spacing() * atlas.height());
            parameters[2] = -atlas.firstX() / (float) atlas.width();
            parameters[3] = -atlas.firstY() / (float) atlas.height();
            parameters[4] = lava.coverage();
            parameters[5] = lava.material().emissionEnergy();
            if (parameters[5] < 0) {
                throw new IllegalArgumentException("Negative lava emission energy in " + lava.material().file);
            }
        }
        // Molten surfaces also use the basalt maps for their moving skin, even on a board without solid banks.
        var solid = load(assets, false);
        parameters[6] = solid.coverage();
        parameters[7] = surfaces.size();
        surfaces.add(solid);

        var maps = VulkanSurfaceMaps.prepare(surfaces);
        return new VulkanMagma(maps.size(), maps.levels(), maps.layers(), maps.color(), maps.data(), parameters, field,
              crust, new Heat(), motion);
    }
}
