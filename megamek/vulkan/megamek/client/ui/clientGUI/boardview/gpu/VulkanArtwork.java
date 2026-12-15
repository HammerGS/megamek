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

    static VulkanMaterials.Artwork pack(List<BoardScene.Pixels> images, int tokens,
          VulkanMaterials.UnitSurfaces surfaces) {
        if (images.isEmpty()) { throw new IllegalArgumentException("No token artwork"); }
        int width = 0, height = 0;
        // Use the existing token resolution. A custom camouflage image should not enlarge every layer.
        for (var image : images.subList(0, tokens)) {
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
            layer.setBlending(Pixmap.Blending.None);
            var rgba = layer.getPixels().duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            for (int i = 0; i < images.size(); i++) {
                var image = images.get(i);
                boolean whole = image.width() == width && image.height() == height;
                if (i < tokens && !whole) { layer.fill(); }
                if (i >= tokens && !whole) {
                    // Mirrored paint fills a whole layer so its edges and mipmaps have no transparent border.
                    var source = GpuTextures.pixmap(image, 0);
                    try {
                        layer.drawPixmap(source, 0, 0, image.width(), image.height(), 0, 0, width, height);
                    } finally { source.dispose(); }
                } else if (image.width() == width) {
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
        return new VulkanMaterials.Artwork(width, height, levels, images.size(), packed, surfaces);
    }
}
