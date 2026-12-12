/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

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

    private final AtomicInteger hits = new AtomicInteger();
    private final Map<Maps, Integer> slots = new HashMap<>();
    private final ByteBuffer albedo, finish, normal;

    static VulkanTextures pack(VulkanModel... frames) {
        var materials = new ArrayList<VulkanModel.Material>();
        for (var frame : frames) { frame.ranges().forEach(range -> materials.add(range.material())); }
        return new VulkanTextures(materials);
    }

    int cachedLayers() { return hits.get(); }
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
        // Limit simultaneous decodes of full-size source maps. Workers write disjoint absolute layer slices.
        int workers = Math.min(unique.size(), Math.min(4, GpuTerrain.DEFAULT_WORKERS));
        var next = new AtomicInteger();
        IntStream.range(0, workers).parallel().forEach(worker -> {
            // At most three RGBA mip chains plus the KTX header, sizes and source fingerprints.
            var input = new GpuTextureCompression.ReadBuffer(offset(LEVELS, 3, 4) + 64 * 1024);
            ByteBuffer scratch = null;
            for (int slot; (slot = next.getAndIncrement()) < unique.size(); ) {
                var m = unique.get(slot);
                var key = cacheKey(m);
                if (key != null && restore(key, slot, m.normal() != null, input)) {
                    hits.incrementAndGet();
                    continue;
                }
                if (scratch == null) { scratch = ByteBuffer.allocateDirect(SIZE * SIZE * 4); }
                prepare(key, slot, m, scratch);
            }
        });
    }

    private static String cacheKey(VulkanModel.Material m) {
        var parts = new ArrayList<>(List.of("Vulkan material " + SIZE, new Maps(m).toString()));
        for (var image : new RigidGlb.Image[] { m.albedo(), m.normal(), m.finish(), m.occlusion() }) {
            // Embedded images retain their path and index even when a GLB is edited.
            if (image != null && image.encoded() != null) { parts.add(GpuTextureCompression.digest(image.encoded())); }
        }
        return GpuTextureCompression.cookKey(parts);
    }

    private boolean restore(String key, int slot, boolean mapped, GpuTextureCompression.ReadBuffer input) {
        var kept = GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8, SIZE, SIZE, LEVELS,
              mapped ? 3 : 2, input);
        if (kept == null) { return false; }
        for (int level = 0; level < LEVELS; level++) {
            layer(albedo, level, slot).put(kept[0].data()[level]);
            layer(finish, level, slot).put(kept[1].data()[level]);
        }
        normals(slot, mapped ? kept[2].data() : null);
        return true;
    }

    /** Keep all maps in one source-checked KTX. Normal mip levels are already RGBA before packing XY for Vulkan. */
    private void prepare(String key, int slot, VulkanModel.Material m, ByteBuffer scratch) {
        var files = new LinkedHashSet<GpuTextureCompression.Source>();
        var directions = GpuTextureCompression.recording(files, () -> {
            color(slot, m);
            return finish(slot, m, scratch);
        });
        normals(slot, directions);
        if (key == null) { return; }
        var maps = new GpuTextureCompression.Levels[directions == null ? 2 : 3];
        for (int i = 0; i < maps.length; i++) {
            ByteBuffer[] levels = directions;
            if (i < 2) {
                levels = new ByteBuffer[LEVELS];
                for (int j = 0; j < LEVELS; j++) { levels[j] = layer(i == 0 ? albedo : finish, j, slot); }
            }
            maps[i] = new GpuTextureCompression.Levels(GpuTextureCompression.RGBA8, SIZE, SIZE, levels);
        }
        GpuTextureCompression.writeArray(key, maps, files);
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

    private ByteBuffer[] finish(int slot, VulkanModel.Material m, ByteBuffer auxiliary) {
        var base = layer(finish, 0, slot);
        pixels(base, m.finish(), GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE);
        pixels(auxiliary, m.occlusion(), ModelTexture.USAGE_AMBIENT);
        for (int at = 0; at < base.capacity(); at += 4) {
            base.put(at + 3, m.finish() == null ? 0 : base.get(at));
            base.put(at, auxiliary.get(at));
        }
        ByteBuffer[] directions = null;
        List<ByteBuffer> chain;
        if (m.normal() != null) {
            pixels(auxiliary, m.normal(), ModelTexture.USAGE_NORMAL);
            // Keep the mean direction unit length before dropping Z, as for BC5 model normals.
            // The model path box-filters roughness independently through the last mip.
            var mips = GpuAssets.mipmaps(List.of(auxiliary, base), SIZE, SIZE, new int[] { -1, 1 }, LEVELS - 1);
            directions = new ByteBuffer[LEVELS];
            directions[0] = auxiliary;
            for (int i = 1; i < LEVELS; i++) { directions[i] = mips.getFirst().get(i - 1); }
            chain = mips.get(1);
        } else {
            chain = GpuAssets.mipmaps(List.of(base), SIZE, SIZE, new int[] { -1 }, 0).getFirst();
        }
        for (int i = 1; i < LEVELS; i++) { layer(finish, i, slot).put(chain.get(i - 1)); }
        return directions;
    }

    private void normals(int slot, ByteBuffer[] directions) {
        for (int level = 0; level < LEVELS; level++) {
            var xy = layer(normal, level, slot);
            if (directions == null) {
                while (xy.hasRemaining()) { xy.putShort((short) 0x8080); }
            } else {
                var source = directions[level];
                for (int at = 0; at < source.capacity(); at += 4) { xy.put(source.get(at)).put(source.get(at + 1)); }
            }
        }
    }
}
