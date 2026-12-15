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
        // Count backward from the last layer. One is destroyed armor, then the ordinary damage stages.
        var stages = UnitDamageDisplay.Stage.values();
        int layers = images.size() + (surfaces == null ? 0 : 1 + stages.length);
        int levels = GpuTextureCompression.levelCount(width, height);
        int[] offsets = new int[levels];
        int size = 0;
        for (int level = 0; level < levels; level++) {
            offsets[level] = size;
            long pixels = (long) Math.max(1, width >> level) * Math.max(1, height >> level);
            size = Math.toIntExact(size + pixels * layers * 4);
        }
        var packed = ByteBuffer.allocateDirect(size);
        var layer = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            layer.setColor(0);
            layer.setBlending(Pixmap.Blending.None);
            var rgba = layer.getPixels().duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            for (int i = 0; i < layers; i++) {
                var image = i < images.size() ? images.get(i) : null;
                boolean whole = image != null && image.width() == width && image.height() == height;
                if (i < tokens && !whole) { layer.fill(); }
                if (i >= tokens && !whole) {
                    // Mirrored paint fills a whole layer so its edges and mipmaps have no transparent border.
                    int stage = layers - i - 2;
                    var source = image != null ? GpuTextures.pixmap(image, 0)
                          : GpuColorTexture.decode(UnitDamageDisplay.artwork(stage < 0 ? null : stages[stage]));
                    try {
                        layer.drawPixmap(source, 0, 0, source.getWidth(), source.getHeight(), 0, 0, width, height);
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
        return new VulkanMaterials.Artwork(width, height, levels, layers, packed, surfaces);
    }
}
