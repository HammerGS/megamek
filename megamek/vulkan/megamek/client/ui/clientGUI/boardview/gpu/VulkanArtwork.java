/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

import org.megamek.render.vulkan.VulkanMaterials;

/** Token sprites and projected model artwork have independent resolutions and mip chains. */
final class VulkanArtwork {
    private VulkanArtwork() { }

    static VulkanMaterials.Artwork pack(List<BoardScene.Pixels> tokens, List<BoardScene.Pixels> patterns,
          VulkanMaterials.UnitSurfaces surfaces, int firstId, int slots, float[] resident) {
        var icons = packLayers(tokens, null);
        if (surfaces == null) {
            if (slots == 0) { return new VulkanMaterials.Artwork(icons, null, null); }
            var table = new float[4 + 4 * slots];
            table[1] = 1;
            table[2] = firstId;
            table[3] = slots;
            return new VulkanMaterials.Artwork(icons, null, new VulkanMaterials.UnitSurfaces(null, 0, null, table));
        }
        List<BoardScene.Pixels> images = resident == null ? withDamage(patterns) : List.of();
        int start = surfaces.parameters().length;
        int effects = start + (resident == null ? 4 * images.size() : resident.length);
        float[] parameters = Arrays.copyOf(surfaces.parameters(), effects + 4 * slots);
        parameters[0] = start / 4;
        parameters[1] = effects / 4;
        parameters[2] = firstId;
        parameters[3] = slots;
        VulkanMaterials.Images paint = null;
        if (resident == null) { paint = packLayers(images, parameters); }
        else { System.arraycopy(resident, 0, parameters, start, resident.length); }
        return new VulkanMaterials.Artwork(icons, paint, new VulkanMaterials.UnitSurfaces(surfaces.maps(),
              surfaces.metalLayers(), surfaces.metal(), parameters));
    }

    /** The shader counts back from destroyed armor in the last layer through the ordinary damage stages. */
    private static List<BoardScene.Pixels> withDamage(List<BoardScene.Pixels> patterns) {
        var images = new ArrayList<>(patterns);
        var stages = UnitDamageDisplay.Stage.values();
        for (int i = stages.length - 1; i >= -1; i--) {
            var file = UnitDamageDisplay.artwork(i < 0 ? null : stages[i]);
            try {
                var image = ImageIO.read(file);
                if (image == null) { throw new IOException("Unsupported image format"); }
                images.add(new BoardScene.Pixels(image));
            } catch (IOException failure) {
                throw new UncheckedIOException("Cannot read damage artwork " + file, failure);
            }
        }
        return images;
    }

    private static VulkanMaterials.Images packLayers(List<BoardScene.Pixels> images, float[] parameters) {
        // Only the first batch needs a sensor tile. Keep its padding on subsequent token images too,
        // so the same token always samples identical mip levels and stays unchanged on a display switch.
        int width = parameters == null ? GpuMarkers.ART_SIZE : 0;
        int height = width;
        for (var image : images) {
            width = Math.max(width, image.width());
            height = Math.max(height, image.height());
        }
        int layers = images.size();
        int levels = GpuTextureCompression.levelCount(width, height);
        int[] offsets = new int[levels];
        int size = 0;
        for (int level = 0; level < levels; level++) {
            offsets[level] = size;
            long pixels = (long) Math.max(1, width >> level) * Math.max(1, height >> level);
            size = Math.toIntExact(size + pixels * layers * 4);
        }
        var packed = ByteBuffer.allocateDirect(size);
        for (int i = 0; i < layers; i++) {
            boolean icon = parameters == null;
            var source = images.get(i);
            int w = icon ? width : source.width(), h = icon ? height : source.height();
            if (!icon) {
                int at = 4 * ((int) parameters[0] + i);
                parameters[at] = w;
                parameters[at + 1] = h;
            }
            // Pad tokens before filtering as their mesh UVs include the inset. Model images are filtered
            // at native resolution, then each mip occupies the upper left of its own array layer.
            byte[] rgba = new byte[w * h * 4];
            var pixels = ByteBuffer.wrap(rgba).asIntBuffer();
            if (w == source.width()) {
                source.writeRgba(pixels, 0, w * source.height());
            } else {
                for (int y = 0; y < source.height(); y++) {
                    source.writeRgba(pixels.position(y * w), y * source.width(), source.width());
                }
            }
            var mips = ColorMipmaps.levels(rgba, w, h, GpuTextureCompression.Kind.COLOR);
            for (int level = 0; level < levels; level++) {
                int stride = 4 * Math.max(1, width >> level);
                if (level < mips.length) {
                    int row = 4 * Math.max(1, w >> level);
                    if (row == stride) {
                        packed.put(offsets[level], mips[level]);
                    } else {
                        for (int y = 0; y < Math.max(1, h >> level); y++) {
                            packed.put(offsets[level] + y * stride, mips[level], y * row, row);
                        }
                    }
                }
                offsets[level] += stride * Math.max(1, height >> level);
            }
        }
        return new VulkanMaterials.Images(width, height, levels, layers, packed);
    }
}
