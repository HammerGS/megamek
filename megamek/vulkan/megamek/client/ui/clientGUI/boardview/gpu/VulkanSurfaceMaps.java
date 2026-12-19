/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.gpu.GpuMaterialMaps.Layout;
import megamek.client.ui.clientGUI.boardview.gpu.GpuTextureCompression.Levels;
import org.megamek.render.vulkan.VulkanMaterials;

/** A full-resolution colour layer and three linear maps per surface, interleaved by mip for one upload. */
record VulkanSurfaceMaps(int size, int levels, int layers, ByteBuffer color, ByteBuffer data, Palette palette) {
    private static final int MAPS = 4;

    record Palette(String key, List<GpuTextureCompression.Source> sources) { }

    VulkanMaterials.Layers layout() { return VulkanMaterials.Layers.triplets(size, levels, layers); }
    boolean resident() { return color == null; }

    record Surface(GodotMaterial material, float coverage, float metres, Layout properties, Layout detail) {
        private static final String COOKING_CODE = GpuTextureCompression.cookingCode(VulkanSurfaceMaps.class,
              GpuTextureCompression.class, GpuAssets.class, GpuLinearImage.class, GpuColor.class,
              GpuMaterialMaps.class, GodotMaterial.class, ColorMipmaps.class, MaterialPixels.class);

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

    static VulkanSurfaceMaps prepare(List<Surface> surfaces, Palette previous) {
        int size = surfaces.stream().mapToInt(Surface::size).max().orElseThrow();
        int levels = GpuTextureCompression.levelCount(size, size);
        var parts = new ArrayList<String>();
        parts.add(Integer.toString(size));
        for (var surface : surfaces) {
            parts.add(surface.material.file.getAbsolutePath());
            parts.add(surface.properties.name());
            parts.add(surface.detail.name());
            parts.add(Integer.toString(surface.close(size)));
        }
        var key = GpuTextureCompression.cookKey(Surface.COOKING_CODE, parts);
        if (previous != null && previous.key.equals(key)
              && previous.sources.stream().allMatch(GpuTextureCompression.Source::unchanged)) {
            return new VulkanSurfaceMaps(size, levels, surfaces.size(), null, null, previous);
        }
        int bytes = 0;
        for (long w = size; w > 0; w >>= 1) { bytes = Math.toIntExact(bytes + w * w * 4 * surfaces.size()); }
        var color = ByteBuffer.allocateDirect(bytes);
        var data = ByteBuffer.allocateDirect(Math.multiplyExact(bytes, 3));
        var palette = pack(surfaces, size, levels, color, data, key);
        return new VulkanSurfaceMaps(size, levels, surfaces.size(), color.flip(), data.flip(), palette);
    }

    /** A KTX group contributes one color and three data layers. On a miss, cook directly into the upload slices. */
    private static Palette pack(List<Surface> surfaces, int size, int levels, ByteBuffer color, ByteBuffer data,
          String key) {
        var maps = new Levels[MAPS * surfaces.size()];
        for (int level = 0, w = size; level < levels; level++, w >>= 1) {
            for (int i = 0; i < maps.length; i++) {
                var plane = i % MAPS == 0 ? color : data;
                if (level == 0) {
                    maps[i] = new Levels(GpuTextureCompression.RGBA8, size, size, new ByteBuffer[levels]);
                }
                int length = w * w * 4;
                maps[i].data()[level] = plane.slice(plane.position(), length);
                plane.position(plane.position() + length);
            }
        }
        var files = new LinkedHashSet<GpuTextureCompression.Source>();
        var kept = GpuTextureCompression.recording(files, () -> {
            if (key != null && GpuTextureCompression.readInto(key, maps)) { return true; }
            files.clear();
            for (int i = 0; i < surfaces.size(); i++) { cook(surfaces.get(i), size, maps, i * MAPS); }
            return false;
        });
        if (key == null) { return null; }
        if (!kept) { GpuTextureCompression.writeArray(key, maps, files); }
        return new Palette(key, List.copyOf(files));
    }

    private static void cook(Surface surface, int size, Levels[] maps, int first) {
        var layouts = surface.maps();
        var image = GpuMaterialMaps.packPixels(surface.material, layouts.getFirst());
        byte[] rgba = GpuLinearImage.resize(image, size, size, true, false);
        maps[first].data()[0].put(0, rgba);
        for (int i = 1; i < MAPS; i++) {
            var layer = GpuMaterialMaps.packPixels(surface.material, layouts.get(i));
            maps[first + i].data()[0].put(0, GpuLinearImage.resize(layer, size, size, false, false));
        }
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
