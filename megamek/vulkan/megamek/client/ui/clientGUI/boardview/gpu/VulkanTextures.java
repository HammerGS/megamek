/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;
import com.badlogic.gdx.utils.FloatArray;
import org.megamek.render.vulkan.VulkanMaterials;

/**
 * Shared CPU input for the reference and Vulkan draws. Each mip contains every layer in the same order and
 * rows retain the authored UV orientation. Finish packs occlusion, roughness and tangent XY in RGBA8.
 * The sparse R8 array holds metal or, on dielectric leaf cards, transmission. Constant black and
 * white channels need no extra read. Cached levels already use the final upload layout.
 * Impostors store colour and linear normal/depth in a separate pair of native-resolution arrays.
 */
final class VulkanTextures {
    static final int SIZE = 512;
    static final int LEVELS = GpuTextureCompression.levelCount(SIZE, SIZE);

    private static final float CHANNEL_SCALE = 4096f;

    // Only CPU map decoding, channel packing and mip generation affect the stored RGBA chains.
    // Include new cooking dependencies here. HUD, shader and device changes reuse the same files.
    private static final String COOKING_CODE = GpuTextureCompression.cookingCode(VulkanTextures.class,
          GpuTextureCompression.class, GpuAssets.class, GpuColorTexture.class, GpuLinearImage.class, GpuColor.class,
          GpuMaterialMaps.class, GodotMaterial.class);

    private final AtomicInteger hits = new AtomicInteger();
    private final Map<Maps, Integer> slots = new HashMap<>();
    private final Planes standard, trees;
    private final float[] coordinates, relief;
    private FloatArray volumes;
    private boolean crystals;
    private final int metalLayers;
    private final ByteBuffer metal;

    static VulkanTextures pack(VulkanModel... frames) {
        var materials = new ArrayList<VulkanModel.Material>();
        for (var frame : frames) { frame.ranges().forEach(range -> materials.add(range.material())); }
        return new VulkanTextures(materials, new TerrainLoadProgress(), () -> false);
    }

    int cachedLayers() { return hits.get(); }
    int size() { return standard.width; }
    int levels() { return standard.levels; }
    int layers() { return standard.layers; }
    VulkanMaterials.Layers layout() { return VulkanMaterials.Layers.paired(size(), levels(), layers(), metalLayers); }
    int layer(VulkanModel.Material material) { return Objects.requireNonNull(slots.get(new Maps(material)), material.id()); }
    ByteBuffer albedo() { return standard.color.duplicate(); }
    ByteBuffer finish() { return standard.finish.duplicate(); }
    /** Relief by texture layer, optional emission records, crystal planes and light bins, then the damage directory. */
    float[] surfaceData() { return volumes == null ? relief : volumes.shrink(); }

    boolean crystals() { return crystals; }

    FloatArray storage(int words) {
        if (volumes == null) {
            volumes = new FloatArray(layers() * 4 + words);
            volumes.setSize(layers() * 4);
            System.arraycopy(relief, 0, volumes.items, 0, relief.length);
        } else {
            volumes.ensureCapacity(words);
        }
        return volumes;
    }

    /** Encode the vector offset and facet count in ruby's unused metal factor. A regular metal is in [0,1]. */
    float volume(float[] planes) {
        if (planes.length == 0) { return 0; }
        crystals = true;
        int offset = storage(planes.length).size / 4;
        int id = Math.addExact(Math.multiplyExact(offset, BoardCrystalOptics.MAX_FACETS), planes.length / 4 - 1);
        if (id >= 1 << 24) { throw new IllegalStateException("Too many crystal facets"); }
        volumes.addAll(planes);
        return id;
    }

    // Model roughness occupies [0,1], road finish uses two packed UNORM12 values. Above both
    // ranges, a four-word aligned offset remains exact in the same float. See mesh.frag.
    float modelSurface(VulkanModel.Material material) {
        var data = storage(16);
        int at = data.size;
        var light = material.light();
        if (light == null) {
            data.add(0, 0, 0, -1);
            data.add(0, 0, 0, 0);
            data.add(material.roughness(), material.metallic(), 0, 0);
        } else {
            var tint = light.tint();
            var glow = light.glow();
            float mode = switch (light.mode()) {
                case NIGHT -> 1;
                case BLINK -> 2;
                case TRAFFIC -> 3;
                default -> 0;
            };
            data.add(tint[0], tint[1], tint[2], light.map() == null ? -1 : layer(material.emission()));
            data.add(glow[0], glow[1], glow[2], mode);
            data.add(material.roughness(), material.metallic(), tint.length > 3 ? tint[3] : 0, tint.length > 4 ? tint[4] : 0);
        }
        var base = material.baseColor();
        data.add(base[0], base[1], base[2], (material.paintMask() ? 1 : 0) + (material.buildingPaint() ? 2 : 0));
        return (1 << 24) + at;
    }

    int metalLayers() { return metalLayers; }
    ByteBuffer metal() { return metal == null ? null : metal.duplicate(); }

    float coordinate(VulkanModel.Material material) {
        int slot = layer(material);
        return usesChannel(material) ? coordinates[slot] : slot;
    }

    private static boolean usesChannel(VulkanModel.Material material) {
        // Snow has an opaque, matte finish. Only exposed leaf cards read transmission in mesh.frag.
        if (material.canopy()) { return material.alphaCutoff() > 0 && "canopy-cutout".equals(material.id()); }
        return !impostor(material.id()) && (material.metallic() != 0 || material.scatter() > 0);
    }

    VulkanMaterials.Atlas atlas() {
        return trees == null ? null : new VulkanMaterials.Atlas(trees.width, trees.height, trees.levels,
              trees.layers, trees.color.duplicate(), trees.finish.duplicate());
    }

    /** Keep the board's height, finish and metal channels. Each fixed material indexes two vec4s in unit.frag. */
    VulkanMaterials.UnitSurfaces unitSurfaces(List<VulkanModel.Material> materials, FloatArray parameters) {
        for (var material : materials) {
            int layer = layer(material);
            // As in mesh.frag, 0 and 1 are uniform. Higher selectors index compact R8 layers.
            float selector = (coordinate(material) - layer) * CHANNEL_SCALE;
            parameters.add(layer, material.roughness(), material.metallic(), selector);
            if (relief.length > 0) { parameters.addAll(relief, 4 * layer, 4); }
            else { parameters.add(0, 0, 0, 0); }
        }
        var maps = new VulkanMaterials.Atlas(size(), size(), levels(), layers(), albedo(), finish());
        return new VulkanMaterials.UnitSurfaces(maps, metalLayers(), metal(), parameters.shrink());
    }

    static int offset(int level, int layers, int channels) {
        return offset(SIZE, SIZE, level, layers, channels);
    }

    private static int offset(int width, int height, int level, int layers, int channels) {
        int pixels = 0;
        for (int i = 0; i < level; i++) { pixels += Math.max(1, width >> i) * Math.max(1, height >> i); }
        return Math.multiplyExact(pixels * channels, layers);
    }

    private static final class Planes {
        final int width, height, levels, layers;
        final ByteBuffer color, finish;

        Planes(int width, int height, int layers) {
            this.width = width;
            this.height = height;
            this.layers = layers;
            levels = GpuTextureCompression.levelCount(width, height);
            color = ByteBuffer.allocateDirect(offset(width, height, levels, layers, 4));
            finish = ByteBuffer.allocateDirect(color.capacity());
        }

        ByteBuffer layer(ByteBuffer plane, int level, int slot) {
            int channels = 4;
            int bytes = Math.max(1, width >> level) * Math.max(1, height >> level) * channels;
            return plane.slice(offset(width, height, level, layers, channels) + slot * bytes, bytes);
        }
    }

    static boolean impostor(String materialId) { return "impostor".equals(materialId); }

    private static GpuTextureCompression.Kind colorKind(VulkanModel.Material m) {
        if (m.paintMask()) { return GpuTextureCompression.Kind.PAINT; }
        return m.height() == null ? GpuTextureCompression.Kind.albedo(m.id(), m.alphaCutoff(), m.albedo())
              : GpuTextureCompression.Kind.COLOR;
    }

    // Different per-draw factors and emission tints can share the same texture inputs across pieces and LODs.
    private record Maps(String color, String normal, String finish, String occlusion, boolean paint,
          RigidGlb.Relief relief, float scatter) {
        Maps(VulkanModel.Material m) {
            // The same file as a tangent map and as a linear RGBA shape needs distinct slots and KTX keys.
            this(colorKey(m),
                  impostor(m.id()) ? "impostor-rgba:" + key(m.normal()) : key(m.normal()),
                  key(m.finish()), key(m.occlusion()), m.paintMask(), m.relief(), m.scatter());
        }

        private static String colorKey(VulkanModel.Material m) {
            if (m.id().startsWith("flag:")) { return m.id(); }
            String key = key(m.albedo());
            return switch (colorKind(m)) {
                case CANOPY -> "canopy-gaps:" + key;
                case CONIFER -> "conifer:" + key;
                case FROND -> "frond:" + key;
                default -> m.canopy() ? "canopy:" + key : GpuBiomeVegetation.SEDGE.equals(m.id()) ? "cutout:" + key : key;
            };
        }

        private static String key(RigidGlb.Image image) { return image == null ? null : image.key(); }
    }

    VulkanTextures(Collection<VulkanModel.Material> materials, TerrainLoadProgress progress, BooleanSupplier cancelled) {
        this(materials, progress, cancelled, Map.of());
    }

    VulkanTextures(Collection<VulkanModel.Material> materials, TerrainLoadProgress progress, BooleanSupplier cancelled,
          Map<VulkanFlags.Artwork, VulkanModel.Material> paints) {
        var artwork = new HashMap<VulkanModel.Material, VulkanFlags.Artwork>();
        paints.forEach((key, value) -> artwork.put(value, key));
        var unique = new ArrayList<VulkanModel.Material>();
        var atlases = new ArrayList<VulkanModel.Material>();
        var channels = new BitSet();
        for (var m : materials) {
            int slot = slots.computeIfAbsent(new Maps(m), ignored -> {
                var list = impostor(m.id()) ? atlases : unique;
                list.add(m);
                return list.size() - 1;
            });
            if (usesChannel(m)) { channels.set(slot); }
            if (m.light() != null && m.light().map() != null) {
                var emission = m.emission();
                slots.computeIfAbsent(new Maps(emission), ignored -> {
                    unique.add(emission);
                    return unique.size() - 1;
                });
            }
        }
        if (slots.isEmpty()) {
            // A sky or space board can have no textured surfaces. Keep the shared sampler bindings valid.
            standard = new Planes(1, 1, 1);
            trees = null;
            coordinates = new float[0];
            relief = new float[0];
            metalLayers = 0;
            metal = null;
            return;
        }
        standard = new Planes(SIZE, SIZE, unique.size());
        trees = atlases.isEmpty() ? null : new Planes(384, 192, atlases.size());
        coordinates = new float[layers()];
        relief = reliefParameters(unique);
        byte[][] metals = new byte[layers()][];
        unique.addAll(atlases);
        // Limit simultaneous decodes of full-size source maps. Workers write disjoint absolute layer slices.
        int workers = Math.min(unique.size(), Math.min(4, GpuTerrain.DEFAULT_WORKERS));
        var next = new AtomicInteger();
        progress.begin("textures", unique.size());
        IntStream.range(0, workers).parallel().forEach(worker -> {
            // Two packed RGBA chains, an optional R8 chain, and space for the KTX header and source fingerprints.
            var input = new GpuTextureCompression.ReadBuffer(offset(LEVELS, 1, 9) + 64 * 1024);
            ByteBuffer scratch = null;
            // Stop between layers. Allow every writer to return before the coordinator drops the planes.
            for (int i; !cancelled.getAsBoolean() && (i = next.getAndIncrement()) < unique.size(); progress.advance()) {
                var m = unique.get(i);
                var target = i < layers() ? standard : trees;
                int slot = i < layers() ? i : i - layers();
                boolean channel = target == standard && channels.get(slot);
                var key = cacheKey(m, target);
                var kept = key == null ? null : GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8,
                      target.width, target.height, target.levels, 2, input);
                if (kept != null && (target == trees || validChannel(input.channel()))) {
                    hits.incrementAndGet();
                    for (int level = 0; level < target.levels; level++) {
                        target.layer(target.color, level, slot).put(kept[0].data()[level]);
                        target.layer(target.finish, level, slot).put(kept[1].data()[level]);
                    }
                    if (channel) {
                        metals[slot] = new byte[input.channel().remaining()];
                        input.channel().get(metals[slot]);
                    }
                } else {
                    if (scratch == null && target == standard) { scratch = ByteBuffer.allocateDirect(SIZE * SIZE * 4); }
                    var data = prepare(key, target, slot, m, scratch, artwork.get(m));
                    if (channel) { metals[slot] = data; }
                }
            }
        });
        int count = 0;
        for (int slot = 0; slot < layers(); slot++) {
            if (metals[slot] == null) { continue; }
            if (metals[slot].length == 1) {
                coordinates[slot] = coordinate(slot, metals[slot][0] == 0 ? 0 : 1);
                metals[slot] = null;
            } else {
                coordinates[slot] = coordinate(slot, 2 + count++);
            }
        }
        metalLayers = count;
        metal = count == 0 ? null : ByteBuffer.allocateDirect(offset(LEVELS, count, 1));
        if (metal != null) {
            for (int level = 0; level < LEVELS; level++) {
                int start = offset(level, 1, 1), size = SIZE >> level;
                for (var data : metals) {
                    if (data != null) { metal.put(data, start, size * size); }
                }
            }
            metal.flip();
        }
    }

    private static float[] reliefParameters(List<VulkanModel.Material> layers) {
        float[] values = null;
        for (int i = 0; i < layers.size(); i++) {
            var map = layers.get(i).relief();
            if (map == null) { continue; }
            if (values == null) { values = new float[4 * layers.size()]; }
            values[4 * i] = map.depthU();
            values[4 * i + 1] = map.depthV();
            values[4 * i + 2] = map.minimumLayers();
            values[4 * i + 3] = map.maximumLayers();
        }
        return values == null ? new float[0] : values;
    }

    private static boolean validChannel(ByteBuffer values) {
        if (values == null) { return false; }
        return values.remaining() == offset(LEVELS, 1, 1)
              || values.remaining() == 1 && (values.get(0) == 0 || values.get(0) == -1);
    }

    private String cacheKey(VulkanModel.Material m, Planes target) {
        String format = target == trees ? "Vulkan atlas " + target.width + "x" + target.height
              : "Vulkan material " + SIZE;
        var parts = new ArrayList<>(List.of(format, new Maps(m).toString()));
        for (var image : new RigidGlb.Image[] { m.albedo(), m.normal(), m.finish(), m.occlusion(), m.height() }) {
            // Embedded images retain their path and index even when a GLB is edited.
            if (image != null && image.encoded() != null) { parts.add(GpuTextureCompression.digest(image.encoded())); }
        }
        if (m.id().startsWith("flag:")) {
            if (FlagCode.KEY == null) { return null; }
            parts.add(FlagCode.KEY);
        }
        return GpuTextureCompression.cookKey(COOKING_CODE, parts);
    }

    private static final class FlagCode {
        static final String KEY = GpuTextureCompression.cookingCode(BoardFlagCloth.class,
              megamek.common.board.BoardFlag.class);
    }

    /** Filter full normals before packing XY. Only the final packed chains go into the KTX. */
    private byte[] prepare(String key, Planes target, int slot, VulkanModel.Material m, ByteBuffer scratch,
          VulkanFlags.Artwork artwork) {
        var files = new LinkedHashSet<GpuTextureCompression.Source>();
        var directions = GpuTextureCompression.recording(files, () -> {
            if (target == trees) {
                atlas(slot, m);
                return null;
            }
            if (artwork == null) { color(slot, m, scratch); }
            else { cutout(target, slot, BoardFlagCloth.paint(artwork.flag(), artwork.colours())); }
            return finish(slot, m, scratch);
        });
        byte[] data = target == trees ? null : packFinish(slot, directions, m.canopy() || m.scatter() > 0);
        if (key == null) { return data; }
        var maps = new GpuTextureCompression.Levels[2];
        for (int i = 0; i < maps.length; i++) {
            var plane = i == 0 ? target.color : target.finish;
            var levels = new ByteBuffer[target.levels];
            for (int j = 0; j < levels.length; j++) { levels[j] = target.layer(plane, j, slot); }
            maps[i] = new GpuTextureCompression.Levels(GpuTextureCompression.RGBA8, target.width, target.height, levels);
        }
        GpuTextureCompression.writeArray(key, maps, files, data);
        return data;
    }

    private static Pixmap decode(RigidGlb.Image image) {
        return image.file() == null ? GpuColorTexture.decode(image.encoded())
              : GpuColorTexture.decode(new FileHandle(image.file()));
    }

    /** Decode a board material with its declared channel packing, or an ordinary glTF image as authored. */
    private static GpuMaterialMaps.Layout pixels(ByteBuffer target, RigidGlb.Image image, int usage) {
        if (image == null) {
            for (int at = 0; at < target.capacity(); at += 4) { target.putInt(at, -1); }
            return null;
        }
        var map = image.file() == null ? null
              : GpuMaterialMaps.modelMap(new File(image.file()), usage, GpuMaterialMaps.boardTextures());
        var source = map == null ? decode(image) : map.pixels().get();
        try {
            boolean color = usage == ModelTexture.USAGE_DIFFUSE;
            target.put(0, GpuColorTexture.arrayPixels(source, SIZE, SIZE, color), 0, target.capacity());
            return map == null ? null : map.layout();
        } finally {
            source.dispose();
        }
    }

    /** Filter covered samples in linear light before generating the trilinear mip chain. */
    private static void cutout(Planes target, int slot, Pixmap source) {
        try {
            if (source.getWidth() == target.width && source.getHeight() == target.height
                  && source.getFormat() == Pixmap.Format.RGBA8888) {
                colorLevels(target, slot, source, GpuTextureCompression.Kind.COLOR);
            } else {
                var scaled = new GpuLinearImage(target.width, target.height);
                scaled.drawCutout(new GpuLinearImage(source), 0, 0, source.getWidth(), source.getHeight(),
                      0, 0, target.width, target.height);
                var image = scaled.ldr();
                try { colorLevels(target, slot, image, GpuTextureCompression.Kind.COLOR); }
                finally { image.dispose(); }
            }
        } finally { source.dispose(); }
    }

    /** The atlases are authored together. Preserve coverage in the colour and all four linear shape channels. */
    private void atlas(int slot, VulkanModel.Material m) {
        cutout(trees, slot, decode(m.albedo()));
        var shape = decode(m.normal());
        try {
            box(trees, slot, trees.finish, GpuColorTexture.arrayPixels(shape, trees.width, trees.height, false));
        } finally { shape.dispose(); }
    }

    private void color(int slot, VulkanModel.Material m, ByteBuffer scratch) {
        if (GpuBiomeVegetation.SEDGE.equals(m.id())) {
            cutout(standard, slot, GpuMaterialMaps.color(GpuBiomeVegetation.SEDGE));
            return;
        }
        var image = new Pixmap(SIZE, SIZE, Pixmap.Format.RGBA8888);
        try {
            var rgba = image.getPixels();
            var layout = pixels(rgba, m.albedo(), ModelTexture.USAGE_DIFFUSE);
            if (m.height() != null && layout != GpuMaterialMaps.Layout.COLOR_HEIGHT) {
                // HEIGHT applies the authored inversion. Filter height linearly, independently of colour coverage.
                pixels(scratch, m.height(), GpuMaterialMaps.HEIGHT_USAGE);
                for (int at = 0; at < rgba.capacity(); at += 4) { rgba.put(at + 3, scratch.get(at)); }
            }
            if (layout == GpuMaterialMaps.Layout.COLOR_HEIGHT || m.height() != null) {
                box(standard, slot, standard.color, rgba);
            } else {
                colorLevels(standard, slot, image, colorKind(m));
            }
        } finally { image.dispose(); }
    }

    private static void colorLevels(Planes target, int slot, Pixmap image, GpuTextureCompression.Kind kind) {
        target.layer(target.color, 0, slot).put(image.getPixels().duplicate());
        var chain = kind.colorLevels(image).levels();
        for (int i = 1; i < target.levels; i++) { target.layer(target.color, i, slot).put(chain[i - 1]); }
    }

    /** Alpha is data (height or depth). Only albedo RGB needs sRGB conversion. */
    private static void box(Planes target, int slot, ByteBuffer plane, ByteBuffer pixels) {
        byte[] rgba = new byte[target.width * target.height * 4];
        pixels.get(0, rgba);
        var chain = GpuTextureCompression.boxLevels(rgba, target.width, target.height, plane == target.color);
        for (int i = 0; i < target.levels; i++) { target.layer(plane, i, slot).put(chain[i]); }
    }

    private ByteBuffer[] finish(int slot, VulkanModel.Material m, ByteBuffer auxiliary) {
        var base = standard.layer(standard.finish, 0, slot);
        pixels(base, m.finish(), GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE);
        pixels(auxiliary, m.occlusion(), ModelTexture.USAGE_AMBIENT);
        boolean ambientTransmission = m.canopy() && m.occlusion() != null;
        byte scatter = (byte) Math.round(255 * m.scatter());
        for (int at = 0; at < base.capacity(); at += 4) {
            base.put(at + 3, m.finish() != null ? base.get(at) : ambientTransmission ? auxiliary.get(at + 2) : scatter);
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
        for (int i = 1; i < LEVELS; i++) { standard.layer(standard.finish, i, slot).put(chain.get(i - 1)); }
        return directions;
    }

    // A flat array coordinate can carry the metal selector below the rounding threshold of 0.5. These
    // 11 integer and 12 fractional bits are exact in a float. The mesh stride and terrain slots stay unchanged.
    static boolean hasChannelMap(float coordinate) {
        return coordinate - (int) coordinate >= 2f / CHANNEL_SCALE;
    }

    private static float coordinate(int layer, int selector) {
        if (layer >= 2048 || selector >= 2048) { throw new IllegalArgumentException("Too many texture layers"); }
        return layer + selector / CHANNEL_SCALE;
    }

    /** Preserve every authored texel, including the last mip. All-zero and all-white chains need no R8 layer. */
    private byte[] packFinish(int slot, ByteBuffer[] directions, boolean transmission) {
        int component = transmission ? 3 : 2;
        byte first = standard.layer(standard.finish, 0, slot).get(component);
        byte[] channel = null;
        int pixels = 0;
        for (int level = 0; level < LEVELS; level++) {
            var packed = standard.layer(standard.finish, level, slot);
            var normal = directions == null ? null : directions[level];
            for (int at = 0; at < packed.capacity(); at += 4, pixels++) {
                byte value = packed.get(at + component);
                if (channel == null && (value != first || first != 0 && first != -1)) {
                    channel = new byte[offset(LEVELS, 1, 1)];
                    if (first != 0) { Arrays.fill(channel, 0, pixels, first); }
                }
                if (channel != null) { channel[pixels] = value; }
                packed.put(at + 2, normal == null ? (byte) 128 : normal.get(at));
                packed.put(at + 3, normal == null ? (byte) 128 : normal.get(at + 1));
            }
        }
        return channel == null ? new byte[] { first } : channel;
    }
}
