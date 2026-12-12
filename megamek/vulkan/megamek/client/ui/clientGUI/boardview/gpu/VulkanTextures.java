/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;

/**
 * Shared CPU input for the reference and Vulkan draws. Each mip contains every layer in the same order and
 * rows retain the authored UV orientation. Color and finish are RGBA8, tangent normals are linear RG8 (X, Y).
 * Finish channels are ambient occlusion, roughness, metallic and subsurface scattering.
 */
final class VulkanTextures {
    static final int SIZE = 512;
    static final int LEVELS = GpuTextureCompression.levelCount(SIZE, SIZE);

    private final Map<Maps, Integer> slots = new HashMap<>();
    private final ByteBuffer albedo, finish, normal;

    static VulkanTextures pack(VulkanModel... frames) {
        var materials = new ArrayList<VulkanModel.Material>();
        for (var frame : frames) { frame.ranges().forEach(range -> materials.add(range.material())); }
        return new VulkanTextures(materials);
    }

    int layers() { return slots.size(); }
    int layer(VulkanModel.Material material) { return Objects.requireNonNull(slots.get(new Maps(material)), material.id()); }
    ByteBuffer albedo() { return albedo.duplicate(); }
    ByteBuffer finish() { return finish.duplicate(); }
    ByteBuffer normal() { return normal.duplicate(); }

    static int offset(int level, int layers, int channels) {
        int pixels = 0;
        for (int i = 0; i < level; i++) { pixels += (SIZE >> i) * (SIZE >> i); }
        return Math.multiplyExact(pixels * channels, layers);
    }

    // Different per-draw factors and emission tints can share the same texture inputs across pieces and LODs.
    private record Maps(String color, String normal, String finish, String occlusion, boolean paint) {
        Maps(VulkanModel.Material m) {
            this(key(m.albedo()), key(m.normal()), key(m.finish()), key(m.occlusion()), m.paintMask());
        }

        private static String key(RigidGlb.Image image) { return image == null ? null : image.key(); }
    }

    VulkanTextures(Collection<VulkanModel.Material> materials) {
        var unique = new ArrayList<VulkanModel.Material>();
        for (var m : materials) {
            slots.computeIfAbsent(new Maps(m), ignored -> {
                unique.add(m);
                return unique.size() - 1;
            });
        }
        if (unique.isEmpty()) { throw new IllegalArgumentException("No kit materials"); }
        albedo = ByteBuffer.allocateDirect(offset(LEVELS, layers(), 4));
        finish = ByteBuffer.allocateDirect(albedo.capacity());
        normal = ByteBuffer.allocateDirect(offset(LEVELS, layers(), 2));
        var auxiliary = ByteBuffer.allocateDirect(SIZE * SIZE * 4);
        for (int slot = 0; slot < layers(); slot++) {
            var m = unique.get(slot);
            color(slot, m);
            finish(slot, m, auxiliary);
        }
    }

    private ByteBuffer layer(ByteBuffer buffer, int level, int slot) {
        int size = SIZE >> level;
        int channels = buffer == normal ? 2 : 4;
        int bytes = size * size * channels;
        return buffer.slice(offset(level, layers(), channels) + slot * bytes, bytes);
    }

    /** Decode a board material with its declared channel packing, or an ordinary glTF image as authored. */
    private static GpuMaterialMaps.Layout pixels(ByteBuffer target, RigidGlb.Image image, int usage) {
        if (image == null) {
            for (int at = 0; at < target.capacity(); at += 4) { target.putInt(at, -1); }
            return null;
        }
        GpuMaterialMaps.ModelMap map = null;
        Pixmap source;
        if (image.file() == null) {
            source = GpuColorTexture.decode(image.encoded());
        } else {
            var file = new File(image.file());
            map = GpuMaterialMaps.modelMap(file, usage, GpuMaterialMaps.boardTextures());
            source = map == null ? GpuColorTexture.decode(new FileHandle(file)) : map.pixels().get();
        }
        try {
            boolean color = usage == ModelTexture.USAGE_DIFFUSE;
            target.put(0, GpuColorTexture.arrayPixels(source, SIZE, SIZE, color), 0, target.capacity());
            return map == null ? null : map.layout();
        } finally {
            source.dispose();
        }
    }

    private void color(int slot, VulkanModel.Material m) {
        var image = new Pixmap(SIZE, SIZE, Pixmap.Format.RGBA8888);
        try {
            var layout = pixels(image.getPixels(), m.albedo(), ModelTexture.USAGE_DIFFUSE);
            if (layout == GpuMaterialMaps.Layout.COLOR_HEIGHT) {
                // Terrain stores height in alpha. Average it separately from the linear-light RGB, as in GpuAssets.
                byte[] rgba = new byte[SIZE * SIZE * 4];
                image.getPixels().get(0, rgba);
                var chain = GpuTextureCompression.boxLevels(rgba, SIZE, SIZE, true);
                for (int i = 0; i < LEVELS; i++) { layer(albedo, i, slot).put(chain[i]); }
                return;
            }
            layer(albedo, 0, slot).put(image.getPixels().duplicate());
            var chain = GpuColorTexture.allLevels(image, m.paintMask()).levels();
            for (int i = 1; i < LEVELS; i++) { layer(albedo, i, slot).put(chain[i - 1]); }
        } finally {
            image.dispose();
        }
    }

    private void finish(int slot, VulkanModel.Material m, ByteBuffer auxiliary) {
        var base = layer(finish, 0, slot);
        pixels(base, m.finish(), GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE);
        pixels(auxiliary, m.occlusion(), ModelTexture.USAGE_AMBIENT);
        for (int at = 0; at < base.capacity(); at += 4) {
            base.put(at + 3, m.finish() == null ? 0 : base.get(at));
            base.put(at, auxiliary.get(at));
        }
        List<ByteBuffer> chain;
        if (m.normal() != null) {
            pixels(auxiliary, m.normal(), ModelTexture.USAGE_NORMAL);
            // Keep the mean direction unit length before dropping Z, as for BC5 model normals.
            // The model path box-filters roughness independently through the last mip.
            var mips = GpuAssets.mipmaps(List.of(auxiliary, base), SIZE, SIZE, new int[] { -1, 1 }, LEVELS - 1);
            for (int level = 0; level < LEVELS; level++) {
                var source = level == 0 ? auxiliary : mips.getFirst().get(level - 1);
                var xy = layer(normal, level, slot);
                for (int at = 0; at < source.capacity(); at += 4) { xy.put(source.get(at)).put(source.get(at + 1)); }
            }
            chain = mips.get(1);
        } else {
            for (int level = 0; level < LEVELS; level++) {
                var xy = layer(normal, level, slot);
                while (xy.hasRemaining()) { xy.putShort((short) 0x8080); }
            }
            chain = GpuAssets.mipmaps(List.of(base), SIZE, SIZE, new int[] { -1 }, 0).getFirst();
        }
        for (int i = 1; i < LEVELS; i++) { layer(finish, i, slot).put(chain.get(i - 1)); }
    }
}
