/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Albedo and material parameters in mipmapped arrays. Compatible draws share one descriptor set. */
public final class VulkanMaterials implements AutoCloseable {
    /** Extra batches of unit artwork install independently while previous frames can still draw the roster. */
    public static final int EXTRA_UNIT_PAGES = 32;
    // Binding 5 packs retention, terrain, scale, light, weather, shadow crop and optional cover in std140.
    private static final int TERRAIN_FLOATS = 16 + 8 + 64 * 4, LIGHT_FLOATS = 12;
    private static final int WIND_OFFSET = TERRAIN_FLOATS + 16, LIGHT_OFFSET = WIND_OFFSET + 12;
    private static final int HISTORY = 2, SHADOW = 3, MASK = 4, PARAMS = 5, FIELD = 6, DETAIL = 7;
    private static final int MATERIAL_PLANES = 3; // sRGB colour, linear finish and optional metal
    private static final int ATLAS = 8, SHAPE = 9;
    private static final int NOISE = 11, HEXES = 12, OVERLAY = 13, OVERLAY_PARAMS = 14;
    private static final int MESH_FILTER = 15, GROUND_FILTER = 16, NEAR_SHADOW = 17, CUTOUT_FILTER = 18;
    private static final int LOCAL_LIGHTS = 19, ENVIRONMENT = 20;
    // The water pass adds two more images. Keep this layout at 14 by sharing binding 12
    // between unit artwork and ground metadata. Units reuse the board map bindings 0 to 2 and table at 14.
    private static final int CLOUD = 10;
    // MASK indexes the upload planes only. Binding 4 holds the horizon. Coats use binding 6, shared with liquids.
    private static final int SKY = 4;
    // Upload index only. The water pass reuses the impostor atlas and shape bindings for waves and exposure.
    private static final int EXPOSURE = HEXES + 1;
    // The unit set borrows HEXES for icons and ATLAS for model paint and damage.
    private static final int ARTWORK = EXPOSURE + 1, PAINT = ARTWORK + 1;
    private static final int UNIT_COLOR = PAINT + 1, UNIT_FINISH = UNIT_COLOR + 1, UNIT_METAL = UNIT_FINISH + 1;
    private final VulkanWaveField ocean;
    private VulkanLiquidTransport transport;
    private final float[] exposureMap;
    private static final int OVERLAY_FLOATS = 24;
    // The immutable material table precedes the optional damage directory in each command slot.
    private final float[] relief;
    private static final int SPRAY_OFFSET = LIGHT_OFFSET + LIGHT_FLOATS + 8 + 16;
    private static final int SPRAY_FLOATS = 20;
    private static final int SURFACE_OFFSET = SPRAY_OFFSET + SPRAY_FLOATS;
    private static final int WAVE_OFFSET = SURFACE_OFFSET + 8;
    private static final int OCCLUSION_OFFSET = WAVE_OFFSET + 4;
    private static final int REFLECTION_OFFSET = OCCLUSION_OFFSET + 8;
    public static final int LIGHT_GRID_OFFSET = 20;
    public static final int MAX_SEARCHLIGHTS = 64;
    private static final int SEARCHLIGHT_OFFSET = REFLECTION_OFFSET + 20;
    private static final int LIGHTNING_OFFSET = SEARCHLIGHT_OFFSET + MAX_SEARCHLIGHTS * 12;
    private static final int ENVIRONMENT_OFFSET = LIGHTNING_OFFSET + 4;
    private static final int COVER_OFFSET = ENVIRONMENT_OFFSET + 4;
    private static final float[] UNOBSTRUCTED = new float[8];
    private final VulkanDevice gpu;
    private final VulkanShadow shadow;
    private VulkanTransmission transmission;
    private final Sky sky;
    private final VulkanMaterials detail;
    private final IdentityHashMap<VkCommandBuffer, Bindings> frames = new IdentityHashMap<>();
    private Bindings base, current;
    private final VkDevice device;
    private final int parameterBytes;
    private final Plane[] planes;
    private final boolean acceptsArtwork;
    private final VulkanImage[] images;
    private final TextureCache cache;
    VulkanTarget pipelineTarget;
    final int vertexBindings;
    private final boolean[] borrowed = new boolean[UNIT_METAL + 1];
    private final VulkanLayerUpdate[] updates = new VulkanLayerUpdate[UNIT_METAL + 1];
    private VulkanBuffer unitParameters;
    private final ArrayList<UnitPage> additions = new ArrayList<>();
    private int uploadBytes;
    private final HashMap<Float, Long> groundSamplers = new HashMap<>();
    private float filterLevel;
    private long layout, occlusionLayout, sampler, groundSampler, shadowSampler, maskSampler, overlaySampler;

    /** Borrowed sky volume and its world origin, strength, inverse extents and cell width. */
    public record Sky(VulkanSkyVisibility volume, float[] mapping) {
        public Sky {
            if (mapping.length != 8) { throw new IllegalArgumentException("Invalid sky transform"); }
        }
    }

    /** Optional world-aligned RGBA8 field and repeating square RGBA8 wave detail, largest mip first. */
    public record Water(int width, int height, Supplier<ByteBuffer> fieldPixels, int size, ByteBuffer detail,
          Exposure exposure, byte[] fieldDigest, int firstX, int firstY) {
        public Water(int width, int height, ByteBuffer field, int size, ByteBuffer detail, Exposure exposure) {
            this(width, height, field == null ? null : () -> field, size, detail, exposure, null, 0, 0);
        }

        public boolean hasField() { return fieldPixels != null; }
        public ByteBuffer field() { return hasField() ? fieldPixels.get() : null; }
    }

    /** Open water upwind and distance offshore packed vertically into a world-aligned RGBA8 texture. */
    public record Exposure(int width, int height, ByteBuffer pixels, float[] mapping) { }

    /** Tiling noise, per-cell metadata and the additional std140 vectors read by the vegetation stages. */
    public record Cover(int size, ByteBuffer noise, int width, int height, ByteBuffer hexes, float[] parameters) { }

    /** Matched sRGB colour and linear data arrays, with independent resolution from board materials. */
    public record Atlas(int width, int height, int levels, int layers, ByteBuffer color, ByteBuffer shape) { }

    public record UnitSurfaces(Atlas maps, int metalLayers, ByteBuffer metal, float[] parameters) { }

    public record Images(int width, int height, int levels, int layers, ByteBuffer pixels) {
        private Plane plane() { return new Plane(width, height, levels, layers, VK_FORMAT_R8G8B8A8_SRGB); }
    }

    public record Artwork(Images tokens, Images paint, UnitSurfaces surfaces) {
        private Plane plane(int slot) {
            if (slot == ARTWORK) { return tokens.plane(); }
            if (slot == PAINT) { return paint == null ? null : paint.plane(); }
            if (surfaces == null || surfaces.maps == null) { return null; }
            var maps = surfaces.maps;
            if (slot == UNIT_METAL) {
                return surfaces.metalLayers == 0 ? null : new Plane(maps.width, maps.height, maps.levels,
                      surfaces.metalLayers, VK_FORMAT_R8_UNORM);
            }
            return new Plane(maps.width, maps.height, maps.levels, maps.layers,
                  slot == UNIT_COLOR ? VK_FORMAT_R8G8B8A8_SRGB : VK_FORMAT_R8G8B8A8_UNORM);
        }

        private ByteBuffer pixels(int slot) {
            return switch (slot) {
                case ARTWORK -> tokens.pixels;
                case PAINT -> paint.pixels;
                case UNIT_COLOR -> surfaces.maps.color;
                case UNIT_FINISH -> surfaces.maps.shape;
                case UNIT_METAL -> surfaces.metal;
                default -> throw new IllegalArgumentException("Unknown artwork plane " + slot);
            };
        }

        public int uploadBytes() {
            int bytes = 0;
            for (int i = ARTWORK; i <= UNIT_METAL; i++) {
                var plane = plane(i);
                if (plane != null) { bytes = Math.addExact(bytes, plane.bytes(true)); }
            }
            return bytes;
        }
    }

    private record Plane(int width, int height, int levels, int layers, int format) {
        int stride() {
            return switch (format) {
                case VK_FORMAT_R8_UNORM -> 1;
                case VK_FORMAT_R8G8_UNORM -> 2;
                default -> 4;
            };
        }

        int bytes(int mip) {
            long pixels = (long) Math.max(1, width >> mip) * Math.max(1, height >> mip) * layers;
            return Math.toIntExact(format == VK_FORMAT_BC4_UNORM_BLOCK ? pixels / 2 : pixels * stride());
        }

        Plane withLayers(int count) { return new Plane(width, height, levels, count, format); }

        int bytes(boolean staging) {
            int total = 0;
            for (int mip = 0; mip < levels; mip++) {
                int size = bytes(mip);
                total = Math.addExact(total, staging ? VulkanUploads.alignedBytes(size) : size);
            }
            return total;
        }

        int uploadBytes(VulkanLayerUpdate update) {
            if (update == null) { return bytes(true); }
            int total = 0;
            for (var range : update.uploads) {
                total = Math.addExact(total, withLayers(range.layers()).bytes(true));
            }
            return total;
        }
    }

    /**
     * One session's retained arrays. Prepare only after the previous material set and its submissions have
     * retired. Use the same immutable pixels for prepare and upload, then commit after the upload completes.
     * The cache owns committed images until replacement or close. A failed install owns its new images.
     */
    public static final class TextureCache implements AutoCloseable {
        private static final int[] SLOTS = { 0, 1, 2, MASK, FIELD, DETAIL, ATLAS, SHAPE, NOISE, HEXES, EXPOSURE };
        private record Entry(Plane plane, byte[][] digest, VulkanShared<VulkanImage> image) { }

        private final Entry[] entries = new Entry[EXPOSURE + 1];
        private VulkanDevice device;
        private VulkanMaterials borrower;
        private byte[][][] next;
        private boolean uploaded;
        private int insertion;

        /** Snapshot only published images. Each session still prepares and binds its own material set. */
        public TextureCache fork() {
            var copy = new TextureCache();
            copy.device = device;
            for (int i : SLOTS) {
                var entry = entries[i];
                if (entry != null) {
                    entry.image.retain();
                    copy.entries[i] = entry;
                }
            }
            return copy;
        }

        /** Texel bytes shared with another session, excluding allocation padding. */
        public long sharedBytes() {
            long total = 0;
            for (var entry : entries) {
                if (entry != null && entry.image.shared()) {
                    total += entry.plane.withLayers(entry.image.get().layers()).bytes(false);
                }
            }
            return total;
        }

        /** Keep this owner's verified colour, finish, metal and impostor planes. Terrain fields can still change. */
        public void reusePalette(VulkanDevice gpu, Masks masks, Water water, Cover cover) {
            if (device != gpu || entries[0] == null || entries[1] == null) {
                throw new IllegalStateException("No installed material palette");
            }
            prepare(gpu, null, null, null, null, masks, water, null, cover);
        }

        /** Only unshared arrays can accept a partial update from the scene currently using them. */
        public int paletteCapacity() {
            var color = entries[0];
            var finish = entries[1];
            if (color == null || finish == null || color.image.shared() || finish.image.shared()) { return 0; }
            return Math.min(color.image.get().layers(), finish.image.get().layers());
        }

        /** Extend a verified colour and finish pair with a single range of new, interleaved mip chains. */
        public void insertPalette(VulkanDevice gpu, Layers layout, int first, ByteBuffer albedo, ByteBuffer finish,
              Masks masks, Water water, Cover cover) {
            if (device != gpu || first < 0 || layout.colors != layout.data || layout.colors > paletteCapacity()) {
                throw new IllegalStateException("No writable material palette");
            }
            int previous = entries[0].plane.layers;
            if (first > previous || layout.colors <= previous || entries[1].plane.layers != previous
                  || layout.size != entries[0].plane.width || layout.levels != entries[0].plane.levels) {
                throw new IllegalArgumentException("Invalid material insertion");
            }
            prepare(gpu, layout, albedo, finish, null, masks, water, null, cover, first);
        }

        /** Fingerprint all mip levels in layer order without retaining the source buffers. */
        public void prepare(VulkanDevice gpu, Layers layout, ByteBuffer albedo, ByteBuffer finish, ByteBuffer metal,
              Masks masks, Water water, Atlas atlas, Cover cover) {
            prepare(gpu, layout, albedo, finish, metal, masks, water, atlas, cover, -1);
        }

        private void prepare(VulkanDevice gpu, Layers layout, ByteBuffer albedo, ByteBuffer finish, ByteBuffer metal,
              Masks masks, Water water, Atlas atlas, Cover cover, int first) {
            if (borrower != null) { throw new IllegalStateException("Material arrays still in use"); }
            if (device != gpu) { close(); }
            device = gpu;
            next = null;
            var pixels = new ByteBuffer[entries.length];
            pixels[0] = albedo;
            pixels[1] = finish;
            pixels[2] = metal;
            if (cover != null) {
                pixels[NOISE] = cover.noise;
                pixels[HEXES] = cover.hexes;
            }
            if (atlas != null) {
                pixels[ATLAS] = atlas.color;
                pixels[SHAPE] = atlas.shape;
            }
            var hashes = new byte[entries.length][][];
            if (masks != null) {
                if (masks.digest != null) { hashes[MASK] = new byte[][] { masks.digest }; }
                else { pixels[MASK] = masks.pixels(); }
            }
            if (layout == null || first >= 0) {
                for (int i : SLOTS) {
                    if (entries[i] != null && (i < MATERIAL_PLANES || i == ATLAS || i == SHAPE)) {
                        hashes[i] = entries[i].digest;
                    }
                }
            }
            if (water != null) {
                // A digest of the ordered source tiles lets us skip assembling a large sparse atlas on hits.
                if (water.fieldDigest != null) { hashes[FIELD] = new byte[][] { water.fieldDigest }; }
                else { pixels[FIELD] = water.field(); }
                pixels[DETAIL] = water.detail;
                if (water.exposure != null) { pixels[EXPOSURE] = water.exposure.pixels; }
            }
            Arrays.stream(SLOTS).parallel().forEach(i -> {
                if (pixels[i] == null) { return; }
                try {
                    var hash = MessageDigest.getInstance("SHA-256");
                    if (i < MATERIAL_PLANES) {
                        var plane = layout.plane(i);
                        int count = first < 0 ? plane.layers : plane.layers - hashes[i].length;
                        var packed = VulkanLayerUpdate.fingerprints(hash, pixels[i], plane.width, plane.levels,
                              count, plane.stride());
                        if (first < 0) {
                            hashes[i] = packed;
                        } else {
                            var old = hashes[i];
                            hashes[i] = Arrays.copyOf(old, plane.layers);
                            System.arraycopy(packed, 0, hashes[i], first, count);
                            System.arraycopy(old, first, hashes[i], first + count, old.length - first);
                        }
                    } else {
                        hash.update(pixels[i].duplicate());
                        hashes[i] = new byte[][] { hash.digest() };
                    }
                } catch (NoSuchAlgorithmException missing) {
                    throw new IllegalStateException(missing);
                }
            });
            insertion = first;
            next = hashes;
        }

        private void borrow(VulkanMaterials materials) {
            if (borrower != null || device != materials.gpu || next == null) {
                throw new IllegalStateException("Prepare the texture cache before constructing materials");
            }
            borrower = materials;
            uploaded = false;
            // Release all mismatches before allocating replacements, even when the old atlas just disappeared.
            for (int i : SLOTS) {
                var plane = materials.planes[i];
                if ((plane == null) != (next[i] == null)) {
                    throw new IllegalArgumentException("Texture cache data does not match plane " + i);
                }
                var entry = entries[i];
                if (entry == null) { continue; }
                if (entry.plane.equals(plane) && Arrays.deepEquals(entry.digest, next[i])) {
                    materials.images[i] = entry.image.get();
                    materials.borrowed[i] = true;
                } else if (i < MATERIAL_PLANES && plane != null && !entry.image.shared()
                      && entry.plane.withLayers(plane.layers).equals(plane)
                      && VulkanLayerUpdate.fits(plane.layers, entry.image.get().layers())) {
                    // Unpublish before recording any writes. A failed install must destroy the partially updated
                    // array, and a concurrent offscreen print must keep its last committed pixels untouched.
                    materials.updates[i] = new VulkanLayerUpdate(entry.digest, next[i], i < 2 ? insertion : -1);
                    materials.images[i] = entry.image.take();
                    entries[i] = null;
                } else {
                    entry.image.close();
                    entries[i] = null;
                }
            }
        }

        /** Take ownership of the newly uploaded images while the material set remains open. */
        public void commit() {
            if (borrower == null || !uploaded || next == null) {
                throw new IllegalStateException("No pending material upload");
            }
            for (int i : SLOTS) {
                if (next[i] != null && entries[i] == null) {
                    entries[i] = new Entry(borrower.planes[i], next[i],
                          new VulkanShared<>(borrower.images[i], VulkanImage::close));
                    borrower.borrowed[i] = true;
                }
            }
            next = null;
        }

        private void release(VulkanMaterials materials) {
            if (borrower == materials) {
                borrower = null;
                next = null;
            }
        }

        @Override
        public void close() {
            if (borrower != null) { throw new IllegalStateException("Material arrays still in use"); }
            for (int i : SLOTS) {
                if (entries[i] != null) { entries[i].image.close(); }
                entries[i] = null;
            }
            next = null;
            device = null;
        }
    }

    /** The colour, finish and optional metal arrays use the same square extent and mip chain. */
    public record Layers(int size, int levels, int colors, int data, int metals) {
        public static Layers paired(int size, int levels, int colors, int metals) {
            return new Layers(size, levels, colors, colors, metals);
        }

        /** Ice and molten rock carry three finish layers for each colour. */
        public static Layers triplets(int size, int levels, int colors) {
            return new Layers(size, levels, colors, 3 * colors, 0);
        }

        private Plane plane(int slot) {
            return switch (slot) {
                case 0 -> new Plane(size, size, levels, colors, VK_FORMAT_R8G8B8A8_SRGB);
                case 1 -> new Plane(size, size, levels, data, VK_FORMAT_R8G8B8A8_UNORM);
                case 2 -> metals > 0 ? new Plane(size, size, levels, metals, VK_FORMAT_R8_UNORM) : null;
                default -> throw new IllegalArgumentException("Unknown material plane " + slot);
            };
        }
    }

    /** BC4 road masks. Each uses one cell for coverage and adjacent cells for variable colour or wear. */
    public record Masks(int width, int height, int layers, Supplier<ByteBuffer> blocks, byte[] digest) {
        public ByteBuffer pixels() { return blocks.get(); }
    }

    /**
     * Reserve artwork when a scene can receive its first sprites later. The optional ground pass borrows another
     * material set's color, data and field in place of the impostor and water bindings. Both detail and the optional ocean field must outlive this set.
     */
    public record Terrain(Masks masks, Atlas atlas, Artwork artwork, boolean reserveArtwork, VulkanMaterials detail,
          VulkanWaveField ocean, float[] relief) {
        public static final Terrain NONE = new Terrain(null, null, null, false, null, null, null);
    }

    /** A standalone model still needs its packed paint, emission and relief parameters. */
    public VulkanMaterials(VulkanDevice gpu, Layers textures, VulkanShadow shadow, Sky sky, float[] surfaces) {
        this(gpu, textures, shadow, sky, 1, null, null, null,
              new Terrain(null, null, null, false, null, null, surfaces));
    }

    /** Optionally borrow immutable images from a prepared cache. Descriptors and samplers stay local to this set. */
    public VulkanMaterials(VulkanDevice gpu, Layers textures, VulkanShadow shadow, Sky sky, float anisotropy,
          TextureCache cache, Water water, Cover cover, Terrain terrain) {
        int layers = textures.colors, metalLayers = textures.metals;
        var artwork = terrain.artwork;
        var atlas = terrain.atlas;
        var masks = terrain.masks;
        if (metalLayers < 0 || metalLayers > layers) { throw new IllegalArgumentException("Invalid metal layers"); }
        this.gpu = gpu;
        this.shadow = shadow;
        this.sky = sky;
        detail = terrain.detail;
        relief = terrain.relief == null ? new float[0] : terrain.relief;
        if (this.relief.length != 0 && (this.relief.length < 4 * layers || this.relief.length % 4 != 0)) {
            throw new IllegalArgumentException("Expected one relief vector per color layer followed by optional material data");
        }
        device = gpu.handle();
        acceptsArtwork = artwork != null || terrain.reserveArtwork;
        ocean = terrain.ocean;
        var exposure = water == null ? null : water.exposure;
        if ((ocean == null) != (exposure == null)) { throw new IllegalArgumentException("Incomplete ocean"); }
        planes = new Plane[UNIT_METAL + 1];
        exposureMap = exposure == null ? new float[4] : exposure.mapping;
        if (exposure != null) {
            planes[EXPOSURE] = new Plane(exposure.width, exposure.height, 1, 1, VK_FORMAT_R8G8B8A8_UNORM);
        }
        for (int i = 0; i < MATERIAL_PLANES; i++) { planes[i] = textures.plane(i); }
        if (masks != null) {
            if (masks.width < 1 || masks.height < 1 || masks.layers < 1 || ((masks.width | masks.height) & 3) != 0) {
                throw new IllegalArgumentException("Expected complete 4x4 mask blocks");
            }
            planes[MASK] = new Plane(masks.width, masks.height, 1, masks.layers,
                  gpu.bc4() ? VK_FORMAT_BC4_UNORM_BLOCK : VK_FORMAT_R8_UNORM);
        }
        if (water != null) {
            if (water.hasField()) {
                planes[FIELD] = new Plane(water.width, water.height, 1, 1, VK_FORMAT_R8G8B8A8_UNORM);
            }
            if (water.detail != null) {
                int mips = Integer.SIZE - Integer.numberOfLeadingZeros(water.size);
                planes[DETAIL] = new Plane(water.size, water.size, mips, 1, VK_FORMAT_R8G8B8A8_UNORM);
            }
        }
        if (atlas != null) {
            planes[ATLAS] = new Plane(atlas.width, atlas.height, atlas.levels, atlas.layers, VK_FORMAT_R8G8B8A8_SRGB);
            planes[SHAPE] = new Plane(atlas.width, atlas.height, atlas.levels, atlas.layers, VK_FORMAT_R8G8B8A8_UNORM);
        }
        if (artwork != null) {
            for (int i = ARTWORK; i < planes.length; i++) { planes[i] = artwork.plane(i); }
        }
        if (cover != null) {
            planes[NOISE] = new Plane(cover.size, cover.size, 1, 1, VK_FORMAT_R8G8B8A8_UNORM);
            if (cover.hexes != null) {
                int sheets = cover.hexes.remaining() / (cover.width * cover.height * Integer.BYTES);
                planes[HEXES] = new Plane(cover.width, cover.height, 1, sheets, VK_FORMAT_R8G8B8A8_UNORM);
            }
        }
        images = new VulkanImage[planes.length];
        this.cache = cache;
        try (var stack = MemoryStack.stackPush()) {
            if (cache != null) { cache.borrow(this); }
            int bytes = 0;
            for (int i = 0; i < planes.length; i++) {
                var p = planes[i];
                if (p == null || borrowed[i]) { continue; }
                if (cache != null && i < MATERIAL_PLANES) {
                    if (images[i] == null) {
                        // Only paired palettes grow by single layers. Ice and lava replace complete map sets.
                        int capacity = textures.colors == textures.data
                              ? VulkanLayerUpdate.capacity(p.layers, gpu.maxImageArrayLayers()) : p.layers;
                        images[i] = VulkanImage.layerAtlas(gpu, p.width, p.levels, capacity, p.format);
                    }
                } else {
                    images[i] = i == EXPOSURE ? VulkanImage.sprite(gpu, p.width, p.height, p.levels, p.format)
                          : VulkanImage.materialArray(gpu, p.width, p.height, p.levels, p.layers, p.format);
                }
                bytes = Math.addExact(bytes, p.uploadBytes(updates[i]));
                // The previous upload can end four bytes short of a BC4 block boundary.
                if (p.format == VK_FORMAT_BC4_UNORM_BLOCK) { bytes = Math.addExact(bytes, 4); }
            }
            uploadBytes = bytes;
            var result = stack.mallocLong(1);
            var info = materialSampler(stack);
            check(vkCreateSampler(device, info, null, result), "Create kit sampler");
            sampler = result.get(0);
            anisotropy(anisotropy);
            var clamped = VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device, clamped, null, result), "Create shadow sampler");
            shadowSampler = result.get(0);
            if (planes[MASK] != null || water != null) {
                clamped.minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR);
                check(vkCreateSampler(device, clamped, null, result), "Create mask sampler");
                maskSampler = result.get(0);
            }
            info.addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device, info, null, result), "Create layer sampler");
            overlaySampler = result.get(0);
            int extra = cover == null ? 0 : cover.parameters.length;
            parameterBytes = (COVER_OFFSET + extra) * Float.BYTES;
            var bindings = VkDescriptorSetLayoutBinding.calloc(ENVIRONMENT + 1, stack);
            int vertexMask = 0;
            for (int i = 0; i < bindings.capacity(); i++) {
                int stages = VK_SHADER_STAGE_FRAGMENT_BIT;
                // Water spray also reads the board scale on maps without vegetation.
                if (i == PARAMS || i == OVERLAY_PARAMS
                      || water != null && (i == FIELD || i == HISTORY || i == CUTOUT_FILTER)
                      || ocean != null && (i == ATLAS || i == SHAPE)
                      || cover != null && (i == NOISE || i == OVERLAY)) {
                    stages |= VK_SHADER_STAGE_VERTEX_BIT;
                    vertexMask |= 1 << i;
                }
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(type(i)).stageFlags(stages);
            }
            vertexBindings = vertexMask;
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create material layout");
            layout = result.get(0);
            // Receivers use the same two free image slots as the separate water snapshot layout.
            var receiver = VkDescriptorSetLayoutBinding.calloc(2, stack);
            for (int i = 0; i < receiver.capacity(); i++) {
                receiver.get(i).binding(i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(receiver), null, result), "Create occlusion receiver layout");
            occlusionLayout = result.get(0);
            updateUnitParameters(artwork);
            current = base = new Bindings(null);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static VkSamplerCreateInfo materialSampler(MemoryStack stack) {
        return VkSamplerCreateInfo.calloc(stack).sType$Default().minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
              .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR).maxLod(VK_LOD_CLAMP_NONE);
    }

    /** Select terrain filtering before lighting. Retain old samplers for submitted frames and later level changes. */
    public void anisotropy(float requested) {
        float level = requested > 1 ? Math.min(requested, gpu.maxAnisotropy()) : 1;
        if (level == filterLevel) { return; }
        // Mesh cutouts always use the ordinary trilinear sampler to preserve their alpha coverage.
        groundSampler = level > 1 ? groundSamplers.computeIfAbsent(level, this::createGroundSampler) : sampler;
        filterLevel = level;
    }

    private long createGroundSampler(float level) {
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var info = materialSampler(stack).anisotropyEnable(true).maxAnisotropy(level);
            check(vkCreateSampler(device, info, null, result), "Create material sampler");
            return result.get(0);
        }
    }

    /** Reuse compatible programs on this target. Their shader bytes must remain immutable across revisions. */
    public VulkanMaterials retainPipelines(VulkanTarget target) {
        pipelineTarget = target;
        return this;
    }

    long layout() { return layout; }
    long set() { return current.set; }
    long occlusionLayout() { return occlusionLayout; }
    long occlusionSet() { return current.receiver; }
    long unitSet() { return acceptsArtwork ? current.units : current.set; }

    long unitSet(int page) {
        if (page == 0) { return unitSet(); }
        // The descriptor belongs to the current frame slot. Leave the other slot alone until it is reused.
        while (current.written < page) {
            int index = current.written++;
            current.write(current.actorSets[index], null, additions.get(index));
        }
        return current.actorSets[page - 1];
    }
    long waterSet() { return current.water; }
    public VulkanWaveField ocean() { return ocean; }

    /** The current atlas remains immutable. Only the liquid draws borrow the unused metal-map slot. */
    public void prepareTransport(long cache, ByteBuffer code, float samplesPerHex, Water atlas, boolean molten,
          boolean running) {
        var field = planes[FIELD];
        transport = new VulkanLiquidTransport(gpu, cache, code, field.width, field.height,
              images[FIELD].view(), maskSampler, samplesPerHex, atlas.firstX(), atlas.firstY(), molten, running);
        base.write(null);
    }

    public void transport(VkCommandBuffer cmd, float time, float windX, float windY, float strength) {
        if (transport != null) {
            float mix = transport.update(cmd, time, windX, windY, strength);
            current.board.mapped().putFloat((SURFACE_OFFSET + 7) * Float.BYTES, mix);
        }
    }

    public VulkanTransmission transmission() { return transmission; }

    /** Install once before the first frame, only when the scene has coloured shadow casters. */
    public void transmission(long cache, int size, ByteBuffer vertex, ByteBuffer fragment) {
        if (transmission != null || !frames.isEmpty()) { throw new IllegalStateException("Already installed"); }
        transmission = new VulkanTransmission(gpu, cache, size, this, vertex, fragment);
        base.receiver(null);
    }

    long groundSet() { return detail == null ? current.set : current.ground; }

    private static int type(int i) {
        if (i < SHADOW) { return VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE; }
        if (i == MESH_FILTER || i == GROUND_FILTER || i == CUTOUT_FILTER) { return VK_DESCRIPTOR_TYPE_SAMPLER; }
        return i == PARAMS ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER
              : i == OVERLAY_PARAMS || i == LOCAL_LIGHTS || i == ENVIRONMENT ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
              : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    }

    /** A retired command slot may change its layer view and parameters while other slots are still reading theirs. */
    public void overlay(VkCommandBuffer cmd, VulkanLayerAtlas atlas, float[] parameters, int[] directory) {
        if (parameters.length != OVERLAY_FLOATS) { throw new IllegalArgumentException("Expected six overlay vectors"); }
        var image = atlas.image();
        current = slot(cmd, image);
        current.overlay = parameters;
        // The header changes with the simulation. The optional directory is immutable until more pages are added.
        if (current.directory != directory) {
            int start = OVERLAY_FLOATS + relief.length;
            var params = VulkanBuffer.fit(gpu, current.params, (start + directory.length) * Integer.BYTES,
                  VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, start * Integer.BYTES);
            if (params != current.params) {
                current.params = params;
                params.mapped().asFloatBuffer().position(OVERLAY_FLOATS).put(relief);
                current.image = null;
            }
            params.mapped().asIntBuffer().position(start).put(directory);
            current.directory = directory;
            current.hidden = null;
            current.board.mapped().putInt((REFLECTION_OFFSET + 3) * Integer.BYTES, 0);
        }
        if (current.image != image) { current.write(image); }
        current.params.mapped().asFloatBuffer().put(parameters);
    }

    private Bindings slot(VkCommandBuffer cmd, VulkanImage image) {
        var frame = frames.get(cmd);
        if (frame == null) {
            frame = new Bindings(image);
            frames.put(cmd, frame);
        }
        return frame;
    }

    public void clearOverlay() { current = base; }

    /** Finalize the retired slot after overlay uploads. Shadow and field preparation keep the immutable base set. */
    public void lighting(VkCommandBuffer cmd, float[] light, float[] camera, VulkanShadow near, float[] crop,
          VulkanCloudField clouds, float[] projection, float[] cover, float vegetationPhase,
          float bladePixels, float daylight, boolean normalMaps,
          boolean parallax, boolean specularAA, boolean softShadows) {
        if (current == base) {
            current = slot(cmd, null);
            if (current.image != null) {
                current.overlay = EMPTY_OVERLAY;
                current.params.mapped().asFloatBuffer().put(EMPTY_OVERLAY);
                current.write(null);
            }
        }
        // Until the first close view, both bindings borrow the board map. Never rewrite another frame's set.
        if ((near != null && current.near != near) || (clouds != null && current.clouds != clouds)) {
            if (near != null) { current.near = near; }
            if (clouds != null) { current.clouds = clouds; }
            current.write(current.image);
        } else if (current.filter != groundSampler) {
            current.writeTerrain();
        }
        var target = current.board.mapped().asFloatBuffer();
        putLight(target.position(LIGHT_OFFSET - 6), light, vegetationPhase);
        target.put(crop).put(clouds == null ? CLEAR_SKY : projection);
        // The third word is the immutable vector count before the damage directory.
        target.position(SURFACE_OFFSET).put(normalMaps ? 1 : 0).put(parallax ? 1 : 0);
        target.position(SURFACE_OFFSET + 3).put((specularAA ? 1 : 0) | (softShadows ? 2 : 0));
        target.put(WAVE_OFFSET + 2, bladePixels).put(WAVE_OFFSET + 3, daylight);
        // The three light rows and three live vegetation vectors precede the static layer table.
        target.position(COVER_OFFSET);
        if (target.hasRemaining()) { target.put(camera, 20, 12).put(cover, 12, 12); }
    }

    /** Imported panoramas change with the tuning panel. A submitted frame keeps its own previous image alive. */
    public void environment(VulkanShared<VulkanBuffer> image, float gain) {
        if (image == null && current.environment == null) { return; }
        if (current.environment != image) {
            if (current.environment != null) { current.environment.close(); }
            current.environment = image == null ? null : image.retain();
            current.write(current.image);
        }
        current.board.mapped().putFloat(ENVIRONMENT_OFFSET * Float.BYTES, image == null ? -1 : gain);
    }

    public void boardView(float gridShade, float detailTime) {
        var board = current.board.mapped();
        board.putFloat((REFLECTION_OFFSET + 2) * Float.BYTES, gridShade);
        board.putFloat((ENVIRONMENT_OFFSET + 1) * Float.BYTES, detailTime);
    }

    /** The ice pipeline has its own maps but reads this command slot's board light lists directly. */
    public void borrowLights(VulkanMaterials terrain) {
        var lights = terrain == null ? null : terrain.current.params;
        var target = current.board.mapped();
        if (lights != current.borrowedLights) {
            current.borrowedLights = lights;
            current.write(current.image);
        }
        int offset = (REFLECTION_OFFSET + 3) * Integer.BYTES;
        if (terrain == null) {
            target.putFloat((LIGHT_GRID_OFFSET + 3) * Float.BYTES, 0).putInt(offset, 0);
        } else {
            var source = terrain.current.board.mapped();
            target.put(LIGHT_GRID_OFFSET * Float.BYTES, source, LIGHT_GRID_OFFSET * Float.BYTES, 4 * Float.BYTES);
            target.putInt(offset, source.getInt(offset));
        }
    }

    /** Append the visibility bits and this frame's moving lights after the static table and damage directory. */
    public void localLights(int[] hidden, int[] effects, int count) {
        if (current.hidden == hidden && count == 0 && !current.movingLights) { return; }
        int start = 0;
        if (hidden != null || count != 0) {
            int entries = current.directory == null ? 0 : current.directory.length;
            start = Math.max(4, (relief.length + entries + 3) & ~3);
            int mask = hidden == null ? 4 : hidden.length;
            int words = OVERLAY_FLOATS + start + mask + count;
            var params = VulkanBuffer.fit(gpu, current.params, words * Integer.BYTES,
                  VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, (OVERLAY_FLOATS + relief.length) * Integer.BYTES);
            if (params != current.params) {
                current.params = params;
                params.mapped().asFloatBuffer().put(current.overlay).put(relief);
                current.hidden = null;
                if (current.directory != null) {
                    params.mapped().asIntBuffer().position(OVERLAY_FLOATS + relief.length).put(current.directory);
                }
                current.write(current.image);
            }
            var data = params.mapped().asIntBuffer();
            int base = OVERLAY_FLOATS + start;
            if (hidden == null) { data.put(base, -1); }
            else if (current.hidden != hidden) { data.position(base).put(hidden); }
            data.put(base + 1, count == 0 ? 0 : mask / 4);
            if (count != 0) { data.position(base + mask).put(effects, 0, count); }
        }
        current.board.mapped().putInt((REFLECTION_OFFSET + 3) * Integer.BYTES, start / 4);
        current.hidden = hidden;
        current.movingLights = count != 0;
    }

    /** Three vectors per active lamp in the same retired frame slot as the other board lighting. */
    public void searchlights(float[] data, int size) {
        current.board.mapped().asFloatBuffer().put(REFLECTION_OFFSET + 1, size / 12)
              .position(SEARCHLIGHT_OFFSET).put(data, 0, size);
    }

    /** The return stroke is an unshadowed local light, independent of the scene's lamp budget. */
    public void lightning(float x, float y, float z, float energy) {
        current.board.mapped().asFloatBuffer().position(LIGHTNING_OFFSET).put(x).put(y).put(z).put(energy);
    }

    /** Set up the retired frame's screen-space visibility after lighting and before opaque draws. */
    public void occlusion(VulkanOcclusion pass, float[] projection) {
        var image = pass == null ? null : pass.result();
        if (image != current.visibility) { current.receiver(image); }
        var target = current.board.mapped().asFloatBuffer().position(OCCLUSION_OFFSET);
        if (image == null) { target.put(UNOBSTRUCTED); }
        else { target.put(projection, 0, 4).put(projection, 12, 4); }
    }

    private static void putLight(FloatBuffer target, float[] light, float vegetationPhase) {
        if (light.length == LIGHT_FLOATS) { target.put(0).put(1); }
        else { target.put(light, LIGHT_FLOATS, 2); }
        if (light.length == LIGHT_FLOATS + 4) { target.put(light, LIGHT_FLOATS + 2, 2); }
        else { target.put(0).put(0); }
        // The illumination vectors start on a std140 vec4 boundary.
        target.put(vegetationPhase).put(0).put(light, 0, LIGHT_FLOATS);
    }

    /** Mist path, gravity-adjusted liquid clock and the world-space reach of water reflections. */
    public void water(float[] offsets, float fallTime, float reflectionRange, float wavePixels, boolean effects) {
        current.board.mapped().asFloatBuffer().position(SPRAY_OFFSET).put(offsets, 0, SPRAY_FLOATS);
        current.board.mapped().putFloat((SURFACE_OFFSET + 4) * Float.BYTES, fallTime);
        current.board.mapped().putFloat((SURFACE_OFFSET + 6) * Float.BYTES, reflectionRange);
        displacement(effects ? wavePixels : 0);
        current.board.mapped().putFloat((WAVE_OFFSET + 1) * Float.BYTES, effects ? 1 : 0);
    }

    /** Projected size at clip W = 1. Shared vertices fade together as a liquid recedes. */
    public void displacement(float wavePixels) {
        current.board.mapped().putFloat(WAVE_OFFSET * Float.BYTES, wavePixels);
    }

    /** Only update the contiguous molten points on the retired frame. The cell directory and palette stay put. */
    public void thermalLights(int offset, float[] values, int count, boolean animated) {
        int start = OVERLAY_FLOATS + offset;
        current.params.mapped().asFloatBuffer().position(start)
              .put(animated ? values : relief, animated ? 0 : offset, count);
    }

    /** The molten pass uses the overlay binding for local pressure, on the retired frame only. */
    public void moltenContacts(float[] pulses, int count) {
        var buffer = VulkanBuffer.fit(gpu, current.params, count * Float.BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        if (buffer != current.params) {
            current.params = buffer;
            current.write(current.image);
        }
        buffer.mapped().asFloatBuffer().put(pulses, 0, count);
    }

    /** Share the mesh albedo and finish slots with water. Each command slot keeps its own descriptors. */
    public void waterReflection(VulkanTarget scene, float[] projection, float top) {
        if (scene != current.reflection) {
            current.reflection = scene;
            current.write(current.water, null);
        }
        current.board.mapped().asFloatBuffer().position(REFLECTION_OFFSET)
              .put(top).position(REFLECTION_OFFSET + 4).put(scene == null ? CLEAR_SKY : projection, 0, 16);
    }

    /** The sea follows an eased bearing. Only its short-wave slopes respond immediately to gusts. */
    public void waterWind(float x, float y, float strength, float storm, float gustX, float gustY) {
        current.board.mapped().asFloatBuffer().position(WIND_OFFSET)
              .put(x).put(y).put(strength).put(storm).put(gustX).put(gustY);
    }

    /** The liquid pass can borrow the ground metadata, damage atlas and directory bindings. */
    public void waterContacts(VulkanDynamicImage wake, VulkanCrossSection cuts, float[] parameters) {
        var contacts = VulkanBuffer.fit(gpu, current.contacts, parameters.length * Float.BYTES,
              VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        if (contacts != current.contacts || current.wake != wake || current.cuts != cuts) {
            current.contacts = contacts;
            current.wake = wake;
            current.cuts = cuts;
            current.write(current.water, null);
        }
        contacts.mapped().asFloatBuffer().put(parameters);
        // putLight resets this word before each frame, including views without any contact.
        current.board.mapped().putFloat((LIGHT_OFFSET - 1) * Float.BYTES, 1);
    }

    private static final float[] CLEAR_SKY = new float[16];
    private static final float[] EMPTY_CROP = new float[8];
    private static final float[] EMPTY_OVERLAY = new float[OVERLAY_FLOATS];

    private final class Bindings implements AutoCloseable {
        private int[] directory;
        private float[] overlay = EMPTY_OVERLAY;
        private int[] hidden;
        private boolean movingLights;
        private VulkanBuffer board;
        private VulkanShared<VulkanBuffer> environment;
        private VulkanBuffer borrowedLights;
        private VulkanShadow near = shadow;
        private VulkanBuffer params = new VulkanBuffer(gpu, (OVERLAY_FLOATS + relief.length) * Float.BYTES,
              VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
        private VulkanCloudField clouds;
        private long pool, set, ground, units, water, filter, receiver;
        private final long[] actorSets = new long[acceptsArtwork ? EXTRA_UNIT_PAGES : 0];
        private int written;
        private VulkanImage visibility;
        private VulkanTarget reflection;
        private VulkanBuffer contacts;
        private VulkanDynamicImage wake;
        private VulkanCrossSection cuts;
        private VulkanImage image;

        Bindings(VulkanImage image) {
            try (var stack = MemoryStack.stackPush()) {
                var result = stack.mallocLong(1);
                int count = 1 + (detail == null ? 0 : 1) + (acceptsArtwork ? 1 : 0)
                      + (ocean == null ? 0 : 1) + actorSets.length;
                var sizes = VkDescriptorPoolSize.calloc(5, stack);
                sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount((OVERLAY_PARAMS - SHADOW) * count + 2);
                sizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(count);
                sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(3 * count);
                sizes.get(3).type(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).descriptorCount(SHADOW * count);
                sizes.get(4).type(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(3 * count);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(count + 1)
                      .pPoolSizes(sizes), null, result), "Create material pool");
                pool = result.get(0);
                var sets = stack.mallocLong(count + 1);
                var layouts = stack.mallocLong(count + 1);
                for (int i = 0; i < count; i++) { layouts.put(i, layout); }
                layouts.put(count, occlusionLayout);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(layouts), sets), "Allocate materials");
                set = sets.get(0);
                receiver = sets.get(count);
                receiver(null);
                int next = 1;
                if (detail != null) { ground = sets.get(next++); }
                if (acceptsArtwork) { units = sets.get(next++); }
                if (ocean != null) { water = sets.get(next++); }
                sets.get(next, actorSets);
                params.mapped().asFloatBuffer().put(EMPTY_OVERLAY).put(relief);
                board = new VulkanBuffer(gpu, parameterBytes, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, true);
                if (base != null) { board.mapped().put(0, base.board.mapped(), 0, parameterBytes); }
                write(image);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        // An inactive pass binds the existing depth view. A zero pixel scale suppresses all fetches.
        private void receiver(VulkanImage result) {
            try (var stack = MemoryStack.stackPush()) {
                var info = VkDescriptorImageInfo.calloc(1, stack).sampler(shadowSampler)
                      .imageView(result == null ? shadow.view() : result.view())
                      .imageLayout(result == null ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL
                            : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                var tint = transmission == null ? info : VkDescriptorImageInfo.calloc(1, stack).sampler(overlaySampler)
                      .imageView(transmission.view()).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                var writes = VkWriteDescriptorSet.calloc(2, stack);
                for (int i = 0; i < writes.capacity(); i++) {
                    writes.get(i).sType$Default().dstSet(receiver).dstBinding(i).descriptorCount(1)
                          .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(i == 0 ? info : tint);
                }
                vkUpdateDescriptorSets(device, writes, null);
                visibility = result;
            }
        }

        void write(VulkanImage layer) {
            image = layer;
            written = 0;
            writeTerrain();
            if (acceptsArtwork) { write(units, null); }
            if (ocean != null) { write(water, null); }
        }

        // Only these sets sample projected ground. The detail set also filters the borrowed crust images.
        private void writeTerrain() {
            write(set, null);
            if (detail != null) { write(ground, detail); }
            filter = groundSampler;
        }

        private void write(long destination, VulkanMaterials extra) {
            write(destination, extra, null);
        }

        private void write(long destination, VulkanMaterials extra, UnitPage page) {
            boolean actors = destination == units || page != null;
            var art = page == null ? images : page.images;
            var paint = page == null ? unitParameters : page.params;
            try (var stack = MemoryStack.stackPush()) {
                var writes = VkWriteDescriptorSet.calloc(ENVIRONMENT + 1, stack);
                for (int i = 0; i < writes.capacity(); i++) {
                    var write = writes.get(i).sType$Default().dstSet(destination).dstBinding(i).descriptorCount(1)
                          .descriptorType(type(i));
                    if (i == PARAMS || write.descriptorType() == VK_DESCRIPTOR_TYPE_STORAGE_BUFFER) {
                        // Units replace the overlay binding with paint parameters but still read the board's light bins.
                        var buffer = i == PARAMS ? board : params;
                        if (i == ENVIRONMENT && environment != null) { buffer = environment.get(); }
                        if (i == LOCAL_LIGHTS && borrowedLights != null) { buffer = borrowedLights; }
                        if (i == OVERLAY_PARAMS && destination == water && contacts != null) { buffer = contacts; }
                        if (i == OVERLAY_PARAMS && actors && paint != null) { buffer = paint; }
                        write.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.handle()).range(buffer.size()));
                    } else if (i == MESH_FILTER || i == GROUND_FILTER || i == CUTOUT_FILTER) {
                        long filter = i == GROUND_FILTER ? groundSampler : i == CUTOUT_FILTER ? overlaySampler : sampler;
                        if (destination == water && i != CUTOUT_FILTER) {
                            // The unbound view uses a depth image for both slots, which requires nearest filtering.
                            filter = i == GROUND_FILTER && reflection != null ? overlaySampler : shadowSampler;
                        }
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(filter));
                    } else if (destination == water && i < HISTORY) {
                        if (reflection == null) {
                            write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(shadow.view())
                                  .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
                        } else {
                            var source = i == 0 ? reflection.color() : reflection.depth();
                            write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(source.view())
                                  .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                        }
                    } else if (i == HISTORY && transport != null && destination == (ocean == null ? set : water)) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(transport.view())
                              .imageLayout(VK_IMAGE_LAYOUT_GENERAL));
                    } else if (destination == water && (i == HEXES && wake != null || i == OVERLAY && cuts != null)) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                              .imageView(i == HEXES ? wake.view() : cuts.view())
                              .sampler(i == HEXES ? maskSampler : overlaySampler)
                              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                    } else if (destination == water && (i == ATLAS || i == SHAPE)) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                              .imageView(i == ATLAS ? ocean.view() : images[EXPOSURE].view())
                              .sampler(i == ATLAS ? sampler : maskSampler)
                              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                    } else if (i == SKY) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(sky.volume.view())
                              .sampler(sky.volume.sampler()).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                    } else if (i == CLOUD && clouds != null) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(clouds.view())
                              .sampler(overlaySampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                    } else if (i == SHADOW || i == NEAR_SHADOW || i == CLOUD) {
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(i == SHADOW ? shadow.view() : near.view())
                              .sampler(shadowSampler)
                              .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
                    } else {
                        // Disabled inputs can use the albedo array without allocating an empty texture.
                        var texture = i == OVERLAY ? image : images[i];
                        if (i == HEXES && actors) { texture = art[ARTWORK]; }
                        if (i == ATLAS && actors) {
                            texture = page != null && page.sharedPaint != null ? page.sharedPaint : art[PAINT];
                        }
                        if (actors && i < SHADOW) { texture = art[UNIT_COLOR + i]; }
                        if (i == FIELD && destination != water && images[MASK] != null) { texture = images[MASK]; }
                        boolean atlas = !actors && (i == ATLAS || i == SHAPE);
                        long filter = i == OVERLAY || atlas ? overlaySampler
                              : i == FIELD && texture != null ? maskSampler : sampler;
                        if (extra != null) {
                            if (i == FIELD) {
                                texture = extra.images[FIELD];
                                filter = texture == null ? sampler : extra.maskSampler;
                            } else if (i == ATLAS || i == SHAPE) {
                                texture = extra.images[i - ATLAS];
                                filter = groundSampler;
                            }
                        }
                        write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                              .imageView((texture == null ? images[0] : texture).view()).sampler(filter)
                              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                    }
                }
                vkUpdateDescriptorSets(device, writes, null);
            }
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            if (board != null) { board.close(); }
            if (environment != null) { environment.close(); }
            if (contacts != null) { contacts.close(); }
            params.close();
        }
    }

    /** Release dynamic sets after all commands using this board generation have retired. */
    public void clearFrames() {
        frames.values().forEach(Bindings::close);
        frames.clear();
        current = base;
    }

    /** Set the board parameters before the first draw, or after all users of this buffer finish. */
    public void parameters(float[] entries, float hexWidth, float levelHeight, float[] light) {
        parameters(entries, hexWidth, levelHeight, light, 0, -1, null);
    }

    public void parameters(float[] entries, float hexWidth, float levelHeight, float[] light, float metre,
          int overlaySlot, Cover cover) {
        if (light.length != LIGHT_FLOATS && light.length != LIGHT_FLOATS + 2 && light.length != LIGHT_FLOATS + 4) {
            throw new IllegalArgumentException("Expected light and weather vectors with optional prevailing direction and drift");
        }
        if (entries.length > TERRAIN_FLOATS) { throw new IllegalArgumentException("Too many terrain parameters"); }
        clearFrames();
        var target = base.board.mapped().asFloatBuffer();
        target.put(entries);
        while (target.position() < TERRAIN_FLOATS) { target.put(0); }
        target.put(hexWidth).put(levelHeight).put(metre).put(overlaySlot).put(exposureMap);
        target.put(sky.mapping).put(0).put(0).put(0).put(1).put(1).put(0);
        putLight(target, light, 0);
        target.put(EMPTY_CROP).put(CLEAR_SKY).position(SURFACE_OFFSET);
        target.put(1).put(1).put(relief.length / 4).put(1).put(0).put(transmission == null ? 0 : 1);
        target.put(0).put(-1); // Reflection reach and transport blend when the board has no running liquid.
        target.put(0).put(0); // Displacement and water effects disabled on dry boards.
        target.put(0).put(1); // Until a board frame supplies grass size and daylight, render models in full daylight.
        target.position(OCCLUSION_OFFSET).put(UNOBSTRUCTED).put(0).position(REFLECTION_OFFSET + 4).put(CLEAR_SKY);
        target.put(REFLECTION_OFFSET + 1, 0).put(REFLECTION_OFFSET + 3, 0);
        target.position(LIGHTNING_OFFSET).put(0).put(0).put(0).put(0);
        target.put(-1).put(0).position(COVER_OFFSET);
        if (cover != null) { target.put(cover.parameters); }
        if (target.hasRemaining()) { throw new IllegalArgumentException("Incomplete material parameters"); }
    }

    /** Staging bytes for the new images, including padding for the next upload. */
    public int uploadBytes() { return uploadBytes; }

    public void upload(VulkanUploads uploads, ByteBuffer albedo, ByteBuffer finish, ByteBuffer metal) {
        upload(uploads, albedo, finish, metal, null, null, null, null, null);
    }

    /** Record once before sampling. Each mip holds all layers, tightly packed. Masks always contain BC4 blocks. */
    public void upload(VulkanUploads uploads, ByteBuffer albedo, ByteBuffer finish, ByteBuffer metal,
          Masks masks, Water water, Atlas atlas, Artwork artwork, Cover cover) {
        if ((metal == null && !borrowed[2]) != (planes[2] == null)
              || (cover == null) != (planes[NOISE] == null)
              || (cover == null || cover.hexes == null) != (planes[HEXES] == null)
              || (water == null || water.exposure == null) != (planes[EXPOSURE] == null)
              || (water == null || water.detail == null) != (planes[DETAIL] == null)
              || (water == null || !water.hasField()) != (planes[FIELD] == null)
              || (masks == null) != (planes[MASK] == null)
              || (atlas == null) != (planes[ATLAS] == null)
              || (artwork == null) != (planes[ARTWORK] == null)
              || (artwork == null || artwork.surfaces == null || artwork.surfaces.maps == null)
              != (planes[UNIT_COLOR] == null)) {
            throw new IllegalArgumentException("Material data does not match the allocated planes");
        }
        uploadPlanes(uploads, 0, planes.length, i -> switch (i) {
            case 0 -> albedo;
            case 1 -> finish;
            case 2 -> metal;
            case MASK -> masks.pixels();
            case FIELD -> water.field();
            case DETAIL -> water.detail;
            case ATLAS -> atlas.color;
            case SHAPE -> atlas.shape;
            case ARTWORK, PAINT, UNIT_COLOR, UNIT_FINISH, UNIT_METAL -> artwork.pixels(i);
            case NOISE -> cover.noise;
            case HEXES -> cover.hexes;
            case EXPOSURE -> water.exposure.pixels;
            default -> throw new IllegalStateException("Unknown plane " + i);
        });
        if (cache != null) { cache.uploaded = true; }
    }

    private VulkanBuffer parameters(VulkanBuffer previous, Artwork artwork) {
        if (artwork == null || artwork.surfaces == null) {
            if (previous != null) { previous.close(); }
            return null;
        }
        var values = artwork.surfaces.parameters;
        var result = VulkanBuffer.fit(gpu, previous, values.length * Float.BYTES,
              VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        result.mapped().asFloatBuffer().put(values);
        return result;
    }

    private boolean updateUnitParameters(Artwork artwork) {
        var previous = unitParameters;
        unitParameters = parameters(previous, artwork);
        return unitParameters != previous;
    }

    private static final class UnitPage implements AutoCloseable {
        final VulkanImage[] images = new VulkanImage[UNIT_METAL + 1];
        VulkanImage sharedPaint;
        VulkanBuffer params;

        @Override
        public void close() {
            if (params != null) { params.close(); }
            for (var image : images) { if (image != null) { image.close(); } }
        }
    }

    /** Add only the new units. Their images and descriptor sets never overwrite an in-flight draw. */
    public int appendArtwork(VulkanUploads uploads, Artwork artwork, int sharedPaint) {
        if (!acceptsArtwork || additions.size() == EXTRA_UNIT_PAGES) {
            throw new IllegalStateException("No additional artwork slots");
        }
        var page = new UnitPage();
        var next = new Plane[page.images.length];
        try {
            page.params = parameters(null, artwork);
            if (sharedPaint >= 0) {
                page.sharedPaint = (sharedPaint == 0 ? images : additions.get(sharedPaint - 1).images)[PAINT];
            }
            for (int i = ARTWORK; i < next.length; i++) {
                var plane = next[i] = artwork.plane(i);
                if (plane == null) { continue; }
                page.images[i] = VulkanImage.materialArray(gpu, plane.width, plane.height,
                      plane.levels, plane.layers, plane.format);
            }
            uploadPlanes(uploads, ARTWORK, next.length, artwork::pixels, next, page.images);
            additions.add(page);
            return additions.size();
        } catch (RuntimeException | Error failure) {
            page.close();
            throw failure;
        }
    }

    /** The short-lived part of the unit table. Queue the write between draws without waiting for another frame. */
    public void unitEffects(VkCommandBuffer cmd, int page, int offset, float[] values) {
        var unitParameters = page == 0 ? this.unitParameters : additions.get(page - 1).params;
        int start = offset * Float.BYTES, bytes = values.length * Float.BYTES;
        VulkanIndexedBatch.updateBarrier(cmd, unitParameters, start, bytes,
              VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
              VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        try (var stack = MemoryStack.stackPush()) {
            var buffer = stack.mallocFloat(Math.min(1024, values.length));
            for (int at = 0; at < values.length; ) {
                int count = Math.min(buffer.capacity(), values.length - at);
                buffer.clear().put(values, at, count).flip();
                vkCmdUpdateBuffer(cmd, unitParameters.handle(), start + (long) at * Float.BYTES, buffer);
                at += count;
            }
        }
        VulkanIndexedBatch.updateBarrier(cmd, unitParameters, start, bytes,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
              VK_PIPELINE_STAGE_VERTEX_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    /** Record after all users of this set have retired. No material layout or pipeline changes. */
    public void replaceArtwork(VulkanDevice gpu, VulkanUploads uploads, Artwork artwork) {
        if (device != gpu.handle() || !acceptsArtwork) {
            throw new IllegalStateException("No artwork binding on this device");
        }
        boolean changed = updateUnitParameters(artwork) || !additions.isEmpty();
        additions.forEach(UnitPage::close);
        additions.clear();
        for (int i = ARTWORK; i < planes.length; i++) {
            var plane = artwork.plane(i);
            if (plane != null && artwork.pixels(i).remaining() != plane.bytes(false)) {
                throw new IllegalArgumentException("Invalid artwork byte count");
            }
            if (Objects.equals(plane, planes[i])) { continue; }
            int bytes = planes[i] == null ? 0 : planes[i].bytes(true);
            int total = Math.addExact(uploadBytes - bytes, plane == null ? 0 : plane.bytes(true));
            var old = images[i];
            images[i] = plane == null ? null : VulkanImage.materialArray(gpu, plane.width, plane.height,
                  plane.levels, plane.layers, plane.format);
            planes[i] = plane;
            uploadBytes = total;
            if (old != null) { old.close(); }
            changed = true;
        }
        if (changed) {
            clearFrames();
            base.write(null);
        }
        uploadPlanes(uploads, ARTWORK, planes.length, artwork::pixels);
    }

    private void uploadPlanes(VulkanUploads uploads, int first, int end, IntFunction<ByteBuffer> pixels) {
        uploadPlanes(uploads, first, end, pixels, planes, images);
    }

    private void uploadPlanes(VulkanUploads uploads, int first, int end, IntFunction<ByteBuffer> pixels,
          Plane[] planes, VulkanImage[] images) {
        try (var stack = MemoryStack.stackPush()) {
            var transitions = VkImageMemoryBarrier.calloc(end - first, stack);
            int stages = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            int count = 0;
            for (int i = first; i < end; i++) {
                var p = planes[i];
                if (p == null || borrowed[i]) { continue; }
                int layout = VK_IMAGE_LAYOUT_UNDEFINED, access = 0;
                var update = updates[i];
                if (update != null) {
                    stages = VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                          | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
                    if (update.passes.isEmpty()) {
                        layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                        access = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
                    } else {
                        update.move(uploads.command(), images[i], p.width, p.levels);
                        layout = VK_IMAGE_LAYOUT_GENERAL;
                        access = VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
                    }
                }
                // Every layer in the view, including any reserved tail, must reach the declared sampling layout.
                VulkanLayerAtlas.transition(transitions.get(count++), images[i], 0, images[i].layers(), p.levels,
                      layout, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, access, VK_ACCESS_TRANSFER_WRITE_BIT);
            }
            if (count == 0) { return; }
            transitions.limit(count);
            vkCmdPipelineBarrier(uploads.command(), stages, VK_PIPELINE_STAGE_TRANSFER_BIT,
                  0, null, null, transitions);
            for (int i = first; i < end; i++) {
                var p = planes[i];
                if (p == null || borrowed[i]) { continue; }
                var data = pixels.apply(i);
                var update = updates[i];
                var source = update == null ? p : p.withLayers(update.packedLayers);
                int expected = source.bytes(false);
                if (i == MASK && p.format == VK_FORMAT_R8_UNORM) { expected /= 2; }
                if (data.remaining() != expected) {
                    throw new IllegalArgumentException("Invalid bytes at binding " + i);
                }
                if (update == null) {
                    copyPlane(uploads, images[i].handle(), p, data, i == MASK, 0, 0, p.layers, stack);
                } else {
                    for (var range : update.uploads) {
                        try (var temporary = MemoryStack.stackPush()) {
                            copyPlane(uploads, images[i].handle(), p.withLayers(range.layers()), data, false,
                                  range.first(), range.first() - update.firstLayer, source.layers, temporary);
                        }
                    }
                }
            }
            for (int i = 0; i < count; i++) {
                transitions.get(i).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            }
            int destinations = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            if (first <= FIELD && end > FIELD) {
                destinations |= VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
            }
            if (end > NOISE) { destinations |= VK_PIPELINE_STAGE_VERTEX_SHADER_BIT; }
            vkCmdPipelineBarrier(uploads.command(), VK_PIPELINE_STAGE_TRANSFER_BIT, destinations,
                  0, null, null, transitions);
        }
    }

    /** Decode BC4 directly into this staging range, including the six-value mode's exact black and white. */
    private static void expandBc4(ByteBuffer source, int offset, ByteBuffer target, int columns) {
        var blocks = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        byte[] palette = new byte[8];
        int pitch = columns * 4;
        for (int row = 0; row < target.capacity(); row += 4 * pitch) {
            for (int x = 0; x < pitch; x += 4) {
                long bits = blocks.getLong(offset);
                offset += 8;
                int a = (int) bits & 255, b = (int) (bits >>> 8) & 255;
                palette[0] = (byte) a;
                palette[1] = (byte) b;
                int steps = a > b ? 7 : 5;
                if (steps == 5) {
                    palette[6] = 0;
                    palette[7] = (byte) 255;
                }
                for (int i = 1; i < steps; i++) {
                    palette[i + 1] = (byte) (((steps - i) * a + i * b + steps / 2) / steps);
                }
                bits >>>= 16;
                for (int y = 0; y < 4; y++) {
                    int start = row + y * pitch + x;
                    for (int i = 0; i < 4; i++) {
                        target.put(start + i, palette[(int) bits & 7]);
                        bits >>>= 3;
                    }
                }
            }
        }
    }

    /** The source buffer interleaves all layers per mip. Copy only the contiguous slice described by p. */
    private static void copyPlane(VulkanUploads uploads, long image, Plane p, ByteBuffer data, boolean mask,
          int first, int sourceFirst, int sourceLayers, MemoryStack stack) {
        int capacity = uploads.capacity() & -4;
        if (capacity < 4) { throw new IllegalArgumentException("Staging buffer too small for an image"); }
        var regions = VkBufferImageCopy.calloc(p.levels, stack);
        int mipStart = data.position();
        int remaining = p.bytes(true);
        int mip = 0;
        // Keep whole input blocks together even when a mask expands to R8. Vulkan image coordinates stay in texels.
        int block = mask ? 4 : 1;
        boolean compressed = p.format == VK_FORMAT_BC4_UNORM_BLOCK;
        int stride = compressed ? 8 : block * block * p.stride();
        if (capacity < stride) { throw new IllegalArgumentException("Staging buffer too small for a block"); }
        while (mip < p.levels && (mask || remaining > capacity)) {
            // Stream the largest levels first. Each copy covers complete layers, rows, or part of one row.
            int width = Math.max(1, p.width >> mip) / block;
            int height = Math.max(1, p.height >> mip) / block;
            int area = width * height;
            int source = mipStart + sourceFirst * area * stride;
            int units = capacity / stride;
            regions.limit(mip + 1).position(mip);
            var region = regions.get(mip);
            var sub = region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(mip);
            for (int at = 0; at < area * p.layers;) {
                int layer = at / area, y = at % area / width, x = at % width;
                int layers = Math.min(p.layers - layer, Math.max(1, units / area));
                int rows = Math.min(height - y, Math.max(1, units / width));
                int columns = Math.min(width - x, units);
                int count = layers * rows * columns;
                int bytes = count * stride;
                var range = uploads.reserve(bytes, compressed ? 8 : 4);
                if (mask && !compressed) { expandBc4(data, source, range.mapped(), columns); }
                else { range.mapped().put(0, data, source, bytes); }
                region.bufferOffset(range.offset());
                sub.baseArrayLayer(first + layer).layerCount(layers);
                region.imageOffset().set(x * block, y * block, 0);
                region.imageExtent().set(columns * block, rows * block, 1);
                vkCmdCopyBufferToImage(range.cmd(), range.buffer(), image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                at += count;
                source += mask ? count * 8 : bytes;
            }
            mipStart += area * sourceLayers * (mask ? 8 : stride);
            remaining -= VulkanUploads.alignedBytes(p.bytes(mip++));
        }
        if (remaining == 0) { return; }

        // Submit all levels that fit together, normally the entire plane. Only the staging offsets need padding.
        var range = uploads.reserve(remaining);
        regions.limit(p.levels).position(mip);
        int offset = 0;
        for (; mip < p.levels; mip++) {
            int bytes = p.bytes(mip);
            int source = mipStart + sourceFirst * (bytes / p.layers);
            range.mapped().put(offset, data, source, bytes);
            var region = regions.get(mip).bufferOffset(range.offset() + offset);
            region.imageExtent().set(Math.max(1, p.width >> mip), Math.max(1, p.height >> mip), 1);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(mip)
                  .baseArrayLayer(first).layerCount(p.layers);
            mipStart += sourceLayers * (bytes / p.layers);
            offset += VulkanUploads.alignedBytes(bytes);
        }
        vkCmdCopyBufferToImage(range.cmd(), range.buffer(), image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
    }

    @Override
    public void close() {
        clearFrames();
        if (base != null) { base.close(); base = null; }
        additions.forEach(UnitPage::close);
        additions.clear();
        if (unitParameters != null) { unitParameters.close(); unitParameters = null; }
        if (transmission != null) { transmission.close(); transmission = null; }
        if (transport != null) { transport.close(); transport = null; }
        vkDestroyDescriptorSetLayout(device, occlusionLayout, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        vkDestroySampler(device, sampler, null);
        for (long filter : groundSamplers.values()) { vkDestroySampler(device, filter, null); }
        groundSamplers.clear();
        vkDestroySampler(device, shadowSampler, null);
        vkDestroySampler(device, maskSampler, null);
        vkDestroySampler(device, overlaySampler, null);
        layout = occlusionLayout = sampler = groundSampler = shadowSampler = maskSampler = overlaySampler = 0;
        for (int i = 0; i < images.length; i++) {
            if (images[i] != null && !borrowed[i]) { images[i].close(); }
        }
        if (cache != null) { cache.release(this); }
    }
}
