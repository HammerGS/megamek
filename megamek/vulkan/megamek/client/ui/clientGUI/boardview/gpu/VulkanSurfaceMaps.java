/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.gpu.GpuMaterialMaps.Layout;
import megamek.client.ui.clientGUI.boardview.gpu.GpuTextureCompression.Levels;

/** A full-resolution colour layer and three linear maps per surface, interleaved by mip for one upload. */
record VulkanSurfaceMaps(int size, int levels, int layers, ByteBuffer color, ByteBuffer data) {
    private static final int MAPS = 4;

    record Surface(GodotMaterial material, float coverage, float metres, Layout properties, Layout detail) {
        private static final String COOKING_CODE = GpuTextureCompression.cookingCode(VulkanSurfaceMaps.class,
              GpuTextureCompression.class, GpuAssets.class, GpuColorTexture.class, GpuLinearImage.class, GpuColor.class,
              GpuMaterialMaps.class, GodotMaterial.class);

        List<Layout> maps() { return List.of(Layout.COLOR, Layout.NORMAL, properties, detail); }

        int size() {
            int size = 0;
            for (var layout : maps()) {
                int[] grid = GpuMaterialMaps.size(GpuMaterialMaps.primary(material, layout));
                size = Math.max(size, Math.max(grid[0], grid[1]));
            }
            return size;
        }

        int close(int size) { return GpuAssets.closeLevel(size, coverage * metres); }
    }

    static VulkanSurfaceMaps prepare(List<Surface> surfaces) {
        int size = surfaces.stream().mapToInt(Surface::size).max().orElseThrow();
        int levels = GpuTextureCompression.levelCount(size, size);
        int bytes = 0;
        for (long w = size; w > 0; w >>= 1) { bytes = Math.toIntExact(bytes + w * w * 4 * surfaces.size()); }
        var color = ByteBuffer.allocateDirect(bytes);
        var data = ByteBuffer.allocateDirect(Math.multiplyExact(bytes, 3));
        pack(surfaces, size, levels, color, data);
        return new VulkanSurfaceMaps(size, levels, surfaces.size(), color.flip(), data.flip());
    }

    /** A KTX group contributes one color and three data layers. On a miss, cook directly into the upload slices. */
    private static void pack(List<Surface> surfaces, int size, int levels, ByteBuffer color, ByteBuffer data) {
        var parts = new ArrayList<String>();
        parts.add(Integer.toString(size));
        for (var surface : surfaces) {
            parts.add(surface.material.file.getAbsolutePath());
            parts.add(surface.properties.name());
            parts.add(surface.detail.name());
            parts.add(Integer.toString(surface.close(size)));
        }
        var key = GpuTextureCompression.cookKey(Surface.COOKING_CODE, parts);
        var cached = key == null ? null : GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8,
              size, size, levels, MAPS * surfaces.size());
        var maps = cached == null ? new Levels[MAPS * surfaces.size()] : cached;
        for (int level = 0, w = size; level < levels; level++, w >>= 1) {
            for (int i = 0; i < maps.length; i++) {
                var plane = i % MAPS == 0 ? color : data;
                if (cached != null) {
                    plane.put(cached[i].data()[level]);
                    continue;
                }
                if (level == 0) {
                    maps[i] = new Levels(GpuTextureCompression.RGBA8, size, size, new ByteBuffer[levels]);
                }
                int length = w * w * 4;
                maps[i].data()[level] = plane.slice(plane.position(), length);
                plane.position(plane.position() + length);
            }
        }
        if (cached == null) {
            var files = new LinkedHashSet<GpuTextureCompression.Source>();
            GpuTextureCompression.recording(files, () -> {
                for (int i = 0; i < surfaces.size(); i++) { cook(surfaces.get(i), size, maps, i * MAPS); }
                return maps;
            });
            if (key != null) { GpuTextureCompression.writeArray(key, maps, files); }
        }
    }

    private static void cook(Surface surface, int size, Levels[] maps, int first) {
        var layouts = surface.maps();
        for (int i = 0; i < MAPS; i++) {
            var image = GpuMaterialMaps.pack(surface.material, layouts.get(i));
            try {
                maps[first + i].data()[0].put(GpuColorTexture.arrayPixels(image, size, size, i == 0)).flip();
            } finally {
                image.dispose();
            }
        }
        var rgba = new byte[size * size * 4];
        maps[first].data()[0].get(0, rgba);
        var colors = GpuTextureCompression.boxLevels(rgba, size, size, true);
        var numeric = List.of(maps[first + 1].data()[0], maps[first + 2].data()[0], maps[first + 3].data()[0]);
        var mips = GpuAssets.mipmaps(numeric, size, size, new int[] { -1, 1, -1 }, surface.close(size));
        for (int level = 1; level < colors.length; level++) {
            maps[first].data()[level].put(colors[level]).flip();
            for (int i = 1; i < MAPS; i++) {
                maps[first + i].data()[level].put(mips.get(i - 1).get(level - 1)).flip();
            }
        }
    }
}
