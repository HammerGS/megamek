/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.gpu.GpuMaterialMaps.Layout;
import megamek.client.ui.clientGUI.boardview.gpu.GpuTextureCompression.Levels;
import org.megamek.render.vulkan.VulkanMaterials;

/** Full-resolution molten surface. Its world-space current field is independent of the repeating material. */
record VulkanMagma(int size, int levels, ByteBuffer color, ByteBuffer data, float[] parameters,
      VulkanMaterials.Water field) {
    private static final List<Layout> MAPS = List.of(Layout.COLOR, Layout.NORMAL, Layout.RELIEF, Layout.MOLTEN_HEAT);
    private static final String COOKING_CODE = GpuTextureCompression.cookingCode(VulkanMagma.class,
          GpuTextureCompression.class, GpuAssets.class, GpuColorTexture.class, GpuLinearImage.class, GpuColor.class,
          GpuMaterialMaps.class, GodotMaterial.class);

    static VulkanMagma prepare(GpuAssets assets, GpuWaterShader.Field.Prepared atlas) {
        String name = GpuAssets.magmaName(true);
        var material = assets.definition(name);
        float coverage = assets.coverage(name);
        float emission = material.emissionEnergy();
        if (emission < 0) { throw new IllegalArgumentException("Negative lava emission energy in " + material.file); }
        int size = size(material);
        int levels = GpuTextureCompression.levelCount(size, size);
        int close = GpuAssets.closeLevel(size, 24 * coverage);
        var key = GpuTextureCompression.cookKey(COOKING_CODE,
              List.of(material.file.getAbsolutePath(), Integer.toString(size), Integer.toString(close)));
        var cached = key == null ? null : GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8,
              size, size, levels, MAPS.size());

        int bytes = 0;
        for (long w = size; w > 0; w >>= 1) { bytes = Math.toIntExact(bytes + w * w * 4); }
        var color = ByteBuffer.allocateDirect(bytes);
        var data = ByteBuffer.allocateDirect(Math.multiplyExact(bytes, 3));
        if (cached == null) {
            var files = new LinkedHashSet<GpuTextureCompression.Source>();
            var layers = GpuTextureCompression.recording(files, () -> cook(material, size, close, color, data));
            if (key != null) { GpuTextureCompression.writeArray(key, layers, files); }
        } else {
            for (int level = 0; level < levels; level++) {
                color.put(cached[0].data()[level]);
                for (int i = 1; i < cached.length; i++) { data.put(cached[i].data()[level]); }
            }
        }
        var field = new VulkanMaterials.Water(atlas.width(), atlas.height(), ByteBuffer.wrap(atlas.pixels()), 0, null);
        float[] parameters = { 1f / (atlas.spacing() * atlas.width()), 1f / (atlas.spacing() * atlas.height()),
              -atlas.firstX() / (float) atlas.width(), -atlas.firstY() / (float) atlas.height(), coverage, emission };
        return new VulkanMagma(size, levels, color.flip(), data.flip(), parameters, field);
    }

    private static int size(GodotMaterial material) {
        int size = 0;
        for (var layout : MAPS) {
            int[] grid = GpuMaterialMaps.size(GpuMaterialMaps.primary(material, layout));
            size = Math.max(size, Math.max(grid[0], grid[1]));
        }
        return size;
    }

    /** The KTX and Vulkan upload share slices. Each data mip stores normal, relief and linear emission in order. */
    private static Levels[] cook(GodotMaterial material, int size, int close, ByteBuffer color, ByteBuffer data) {
        int count = GpuTextureCompression.levelCount(size, size);
        var layers = new Levels[MAPS.size()];
        for (int i = 0; i < layers.length; i++) {
            layers[i] = new Levels(GpuTextureCompression.RGBA8, size, size, new ByteBuffer[count]);
        }
        for (int level = 0, w = size; level < count; level++, w >>= 1) {
            int length = w * w * 4;
            for (int i = 0; i < layers.length; i++) {
                var plane = i == 0 ? color : data;
                layers[i].data()[level] = plane.slice(plane.position(), length);
                plane.position(plane.position() + length);
            }
        }
        for (int i = 0; i < layers.length; i++) {
            var image = GpuMaterialMaps.pack(material, MAPS.get(i));
            try {
                layers[i].data()[0].put(GpuColorTexture.arrayPixels(image, size, size, i == 0)).flip();
            } finally {
                image.dispose();
            }
        }
        var rgba = new byte[size * size * 4];
        layers[0].data()[0].get(0, rgba);
        var colors = GpuTextureCompression.boxLevels(rgba, size, size, true);
        var numeric = List.of(layers[1].data()[0], layers[2].data()[0], layers[3].data()[0]);
        var mips = GpuAssets.mipmaps(numeric, size, size, new int[] { -1, 1, -1 }, close);
        for (int level = 1; level < colors.length; level++) {
            layers[0].data()[level].put(colors[level]).flip();
            for (int i = 1; i < layers.length; i++) {
                layers[i].data()[level].put(mips.get(i - 1).get(level - 1)).flip();
            }
        }
        return layers;
    }
}
