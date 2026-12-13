/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import com.badlogic.gdx.graphics.Pixmap;
import org.megamek.render.vulkan.VulkanMaterials;

/** Token art stays at native resolution in the top left of each layer. Each mip contains all layers in order. */
final class VulkanArtwork {
    private VulkanArtwork() { }

    static VulkanMaterials.Artwork pack(List<BoardScene.Pixels> images) {
        if (images.isEmpty()) { throw new IllegalArgumentException("No token artwork"); }
        int width = 0, height = 0;
        for (var image : images) {
            width = Math.max(width, image.width());
            height = Math.max(height, image.height());
        }
        int levels = GpuTextureCompression.levelCount(width, height);
        int[] offsets = new int[levels];
        int size = 0;
        for (int level = 0; level < levels; level++) {
            offsets[level] = size;
            long pixels = (long) Math.max(1, width >> level) * Math.max(1, height >> level);
            size = Math.toIntExact(size + pixels * images.size() * 4);
        }
        var packed = ByteBuffer.allocateDirect(size);
        var layer = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            layer.setColor(0);
            var rgba = layer.getPixels().duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            for (var image : images) {
                if (image.width() < width || image.height() < height) { layer.fill(); }
                if (image.width() == width) {
                    image.writeRgba(rgba.clear(), 0, width * image.height());
                } else {
                    for (int y = 0; y < image.height(); y++) {
                        image.writeRgba(rgba.position(y * width), y * image.width(), image.width());
                    }
                }
                var mips = GpuColorTexture.allLevels(layer, false).levels();
                for (int level = 0; level < levels; level++) {
                    var data = level == 0 ? layer.getPixels() : mips[level - 1];
                    packed.put(offsets[level], data, 0, data.capacity());
                    offsets[level] += data.capacity();
                }
            }
        } finally { layer.dispose(); }
        return new VulkanMaterials.Artwork(width, height, levels, images.size(), packed);
    }
}
