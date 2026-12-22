/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import org.megamek.render.FloatArray;
import org.megamek.render.vulkan.VulkanMaterials;

/**
 * Shared CPU input for the reference and Vulkan draws. Each mip contains every layer in the same order and
 * rows retain the authored UV orientation. Finish packs occlusion, roughness and tangent XY in RGBA8.
 * The sparse R8 array holds metal or, on dielectric leaf cards, transmission. Constant black and
 * white channels need no extra read. Cached levels already use the final upload layout.
 * Impostors use vertex light and coverage alongside the normal/depth of the outer shell.
 */
final class VulkanTextures {
    static final int SIZE = 512;
    static final int LEVELS = ColorMipmaps.levelCount(SIZE, SIZE);
    private static final int BED_MIP = 2;
    static final int BED_SIZE = SIZE >> BED_MIP;

    private static final float CHANNEL_SCALE = 4096f;

    // Only CPU map decoding, channel packing and mip generation affect the stored RGBA chains.
    // Include new cooking dependencies here. HUD, shader and device changes reuse the same files.
    private static final String COOKING_CODE = BoardTextureCache.cookingCode(VulkanTextures.class,
          BoardTextureCache.class, GpuAssets.class, GpuLinearImage.class, GpuColor.class,
          GpuMaterialMaps.class, GodotMaterial.class, VehicleCutout.class, ColorMipmaps.class, MaterialPixels.class);

    /** Only the install owner publishes this description. It holds no model, full mip chain or device handle. */
    record Palette(String[] keys, BitSet channels, float[] coordinates, int metals,
          List<BoardTextureCache.Source> sources, Map<Integer, ByteBuffer> beds, float[][] treeAddresses) {
        /** The old materials and impostors retain their order. Only the new square layers need CPU pixels. */
        private int insertion(String[] incoming, BitSet required, int layers) {
            int added = layers - coordinates.length;
            if (added <= 0 || incoming.length != keys.length + added) { return -1; }
            int at = Arrays.mismatch(keys, incoming);
            if (at > coordinates.length
                  || !Arrays.equals(keys, at, keys.length, incoming, at + added, incoming.length)) {
                return -1;
            }
            for (int i = 0; i < coordinates.length; i++) {
                if (required.get(i < at ? i : i + added) != channels.get(i)) { return -1; }
            }
            return at;
        }

        private boolean unchanged(int workers, BooleanSupplier cancelled) {
            // Verify the original bytes, including files with unchanged timestamps. No KTX reads on a hit.
            return IntStream.range(0, workers).parallel().allMatch(worker -> {
                for (int i = worker; i < sources.size(); i += workers) {
                    if (cancelled.getAsBoolean() || !sources.get(i).unchanged()) { return false; }
                }
                return true;
            });
        }
    }

    final Palette palette;
    private final Palette inherited;
    final int insertion;
    private final AtomicInteger hits = new AtomicInteger();
    private final Map<Maps, Integer> slots = new HashMap<>();
    // A camera-facing quad has no map key. Its view data belongs to a particular plant and season.
    private final Map<VulkanModel.Material, Integer> treeSlots = new IdentityHashMap<>();
    private final Planes standard, trees;
    private final float[][] treeAddresses;
    private final Map<Integer, ByteBuffer> beds;
    private final float[] coordinates, relief;
    private FloatArray volumes;
    private final Map<FloatBuffer, Integer> modelOffsets = new HashMap<>();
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
    int layer(VulkanModel.Material material) {
        Integer slot = impostor(material.id()) ? treeSlots.get(material) : slots.get(new Maps(material));
        return Objects.requireNonNull(slot, material.id());
    }

    boolean supports(Palette installed) { return inherited == null || installed == inherited; }
    boolean resident() { return standard.color == null; }
    ByteBuffer albedo() { return resident() ? null : standard.color.duplicate(); }
    ByteBuffer finish() { return resident() ? null : standard.finish.duplicate(); }
    ByteBuffer bed(VulkanModel.Material material) { return beds.get(layer(material)).duplicate(); }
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
        int words = material.fittings() == null ? 16 : 20;
        var data = storage(words);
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
        int flags = (material.paintMask() ? 1 : 0) + (material.buildingPaint() ? 2 : 0);
        data.add(base[0], base[1], base[2], flags + (material.fittings() != null ? 4 : 0));
        if (material.fittings() != null) { data.addAll(material.fittings()); }
        // Many distinct meshes use identical surface records. Share the offsets baked into their
        // vertices so dropping a repeated material doesn't renumber all the following meshes.
        var offset = modelOffsets.get(FloatBuffer.wrap(data.items, at, words));
        if (offset != null) {
            data.size = at;
            return (1 << 24) + offset;
        }
        // A slice would retain the old backing array each time the table grows.
        modelOffsets.put(FloatBuffer.wrap(Arrays.copyOfRange(data.items, at, data.size)), at);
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
              trees.layers, trees.color == null ? null : trees.color.duplicate(),
              trees.finish == null ? null : trees.finish.duplicate());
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
        private int start, packed;
        ByteBuffer color, finish;

        Planes(int width, int height, int layers) {
            this.width = width;
            this.height = height;
            this.layers = layers;
            levels = ColorMipmaps.levelCount(width, height);
        }

        void allocate(int first, int count) {
            start = first;
            packed = count;
            color = ByteBuffer.allocateDirect(offset(width, height, levels, packed, 4));
            finish = ByteBuffer.allocateDirect(color.capacity());
        }

        ByteBuffer layer(ByteBuffer plane, int level, int slot) {
            int channels = 4;
            int bytes = Math.max(1, width >> level) * Math.max(1, height >> level) * channels;
            return plane.slice(offset(width, height, level, packed, channels) + (slot - start) * bytes, bytes);
        }

        void write(ByteBuffer plane, int slot, byte[][] chain) {
            for (int i = 0; i < levels; i++) { layer(plane, i, slot).put(chain[i]); }
        }
    }

    static boolean impostor(String materialId) { return "impostor".equals(materialId); }

    static ColorMipmaps.Kind colorKind(VulkanModel.Material m) {
        if (m.paintMask()) { return ColorMipmaps.Kind.PAINT; }
        return m.height() == null ? ColorMipmaps.Kind.albedo(m.id(), m.alphaCutoff(), m.albedo())
              : ColorMipmaps.Kind.COLOR;
    }

    // Different per-draw factors and emission tints can share the same texture inputs across pieces and LODs.
    private record Maps(String color, String normal, String finish, String occlusion, boolean paint,
          RigidGlb.Relief relief, float scatter) {
        Maps(VulkanModel.Material m) {
            this(colorKey(m), key(m.normal()), key(m.finish()), key(m.occlusion()), m.paintMask(), m.relief(), m.scatter());
        }

        private static String colorKey(VulkanModel.Material m) {
            if (m.id().startsWith("flag:")) { return m.id(); }
            String key = key(m.albedo());
            if (VulkanModel.Material.EMISSION_MAP.equals(m.id()) || DecalInk.stencil(m.id())) {
                return m.id() + ":" + key;
            }
            return switch (colorKind(m)) {
                case CANOPY -> "canopy-sprays:" + key;
                case CONIFER -> "conifer:" + key;
                case FROND -> "frond:" + key;
                default -> m.canopy() ? "canopy:" + key : GpuBiomeVegetation.SEDGE.equals(m.id()) ? "cutout:" + key : key;
            };
        }

        private static String key(RigidGlb.Image image) { return image == null ? null : image.key(); }
    }

    VulkanTextures(Collection<VulkanModel.Material> materials, TerrainLoadProgress progress, BooleanSupplier cancelled) {
        this(materials, progress, cancelled, Map.of(), null, 0, List.of(), List.of());
    }

    VulkanTextures(Collection<VulkanModel.Material> materials, TerrainLoadProgress progress, BooleanSupplier cancelled,
          Map<VulkanFlags.Artwork, VulkanModel.Material> paints, Palette previous, int capacity,
          List<VulkanModel.Material> walls, Collection<VulkanModel[]> crowns) {
        var artwork = new HashMap<VulkanModel.Material, VulkanFlags.Artwork>();
        paints.forEach((key, value) -> artwork.put(value, key));
        var unique = new ArrayList<VulkanModel.Material>();
        var atlases = new ArrayList<VulkanModel.Material>();
        var channels = new BitSet();
        for (var m : materials) {
            if (impostor(m.id())) {
                if (treeSlots.putIfAbsent(m, atlases.size()) == null) { atlases.add(m); }
                continue;
            }
            int slot = slots.computeIfAbsent(new Maps(m), ignored -> {
                unique.add(m);
                return unique.size() - 1;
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
            palette = inherited = null;
            insertion = -1;
            beds = Map.of();
            standard = new Planes(1, 1, 1);
            standard.allocate(0, 1);
            trees = null;
            treeAddresses = new float[0][];
            coordinates = new float[0];
            relief = new float[0];
            metalLayers = 0;
            metal = null;
            return;
        }
        standard = new Planes(SIZE, SIZE, unique.size());
        trees = atlases.isEmpty() ? null
              : new Planes(VulkanTreeProjection.WIDTH, VulkanTreeProjection.HEIGHT, atlases.size());
        VulkanModel[][] shapes = new VulkanModel[atlases.size()][];
        for (var levels : crowns) {
            if (levels.length > TreeLod.IMPOSTOR && levels[TreeLod.IMPOSTOR].impostor()) {
                var card = levels[TreeLod.IMPOSTOR];
                shapes[layer(card.ranges().getFirst().material())] = levels;
            }
        }
        relief = reliefParameters(unique);
        unique.addAll(atlases);
        // Limit simultaneous decodes of full-size source maps. Workers write disjoint absolute layer slices.
        int workers = Math.min(unique.size(), Math.min(4, TerrainSettings.DEFAULT_WORKERS));
        progress.begin("textures", unique.size());
        var keys = new String[unique.size()];
        int first = -1;
        if (previous != null && (previous.keys.length == keys.length || capacity >= layers())
              && walls.stream().allMatch(wall -> previous.beds.containsKey(layer(wall)))) {
            for (int i = 0; i < keys.length; i++) {
                keys[i] = cacheKey(unique.get(i), i < layers() ? null : shapes[i - layers()]);
            }
            if (!cancelled.getAsBoolean() && previous.channels.equals(channels) && Arrays.equals(previous.keys, keys)
                  && previous.unchanged(workers, cancelled)) {
                inherited = palette = previous;
                treeAddresses = previous.treeAddresses;
                insertion = -1;
                beds = previous.beds;
                coordinates = previous.coordinates;
                metalLayers = previous.metals;
                metal = null;
                hits.set(keys.length);
                return;
            }
            // The editor needs wall pixels and can share its images with a concurrent print.
            if (capacity >= layers() && walls.isEmpty() && !Arrays.asList(keys).contains(null)) {
                first = previous.insertion(keys, channels, layers());
                if (first >= 0 && !previous.unchanged(workers, cancelled)) { first = -1; }
            }
        }
        if (cancelled.getAsBoolean()) { throw new CancellationException(); }
        coordinates = new float[layers()];
        byte[][] metals = new byte[layers()][];
        var sources = ConcurrentHashMap.<BoardTextureCache.Source>newKeySet();
        int added = first < 0 ? 0 : layers() - previous.coordinates.length;
        while (true) {
            int start = Math.max(0, first);
            int end = first < 0 ? unique.size() : first + added;
            if (first >= 0) { progress.begin("textures", added); }
            standard.allocate(start, first < 0 ? layers() : added);
            if (first < 0 && trees != null) { trees.allocate(0, trees.layers); }
            var next = new AtomicInteger(start);
            IntStream.range(0, Math.min(workers, end - start)).parallel().forEach(worker -> {
                // Two packed RGBA chains, an optional R8 chain, and space for the KTX header and source fingerprints.
                var input = new BoardTextureCache.ReadBuffer(offset(LEVELS, 1, 9) + 64 * 1024);
                ByteBuffer scratch = null;
                // Stop between layers. Allow every writer to return before the coordinator drops the planes.
                for (int i; !cancelled.getAsBoolean() && (i = next.getAndIncrement()) < end; progress.advance()) {
                    var m = unique.get(i);
                    if (i >= layers()) {
                        // The projection is transient. Its signature is used only to reuse a resident palette.
                        if (keys[i] == null) { keys[i] = cacheKey(m, shapes[i - layers()]); }
                        continue;
                    }
                    int slot = i;
                    boolean channel = channels.get(slot);
                    if (keys[i] == null) { keys[i] = cacheKey(m, null); }
                    var key = keys[i];
                    var kept = key == null ? null : BoardTextureCache.readArray(key,
                          standard.width, standard.height, standard.levels, 2, input);
                    if (kept != null && validChannel(input.channel())) {
                        hits.incrementAndGet();
                        for (int level = 0; level < standard.levels; level++) {
                            standard.layer(standard.color, level, slot).put(kept[0].data()[level]);
                            standard.layer(standard.finish, level, slot).put(kept[1].data()[level]);
                        }
                        if (channel) {
                            metals[slot] = new byte[input.channel().remaining()];
                            input.channel().get(metals[slot]);
                        }
                    } else {
                        if (scratch == null) {
                            scratch = ByteBuffer.allocateDirect(SIZE * SIZE * 4);
                        }
                        input.sources.clear();
                        var data = prepare(key, slot, m, scratch, artwork.get(m), input.sources);
                        if (channel) { metals[slot] = data; }
                    }
                    sources.addAll(input.sources);
                }
            });
            if (cancelled.getAsBoolean()) { throw new CancellationException(); }
            if (first < 0) { break; }
            if (Arrays.stream(metals).noneMatch(data -> data != null && data.length > 1)) {
                hits.addAndGet(previous.keys.length);
                sources.addAll(previous.sources);
                for (int i = 0; i < previous.coordinates.length; i++) {
                    if (!previous.channels.get(i)) { continue; }
                    int shift = i < first ? 0 : added;
                    int selector = (int) ((previous.coordinates[i] - i) * CHANNEL_SCALE);
                    coordinates[i + shift] = coordinate(i + shift, selector);
                }
                break;
            }
            // A new nonuniform metal or transmission map also changes the packed R8 array.
            first = -1;
            hits.set(0);
            sources.clear();
            progress.begin("textures", unique.size());
        }
        insertion = first;
        inherited = first < 0 ? null : previous;
        treeAddresses = first < 0 ? new float[atlases.size()][] : previous.treeAddresses;
        if (first < 0 && trees != null) {
            // Projection reads opacity only after all the cutout layers have finished uploading.
            IntStream.range(0, workers).parallel().forEach(worker -> {
                for (int slot = worker; slot < shapes.length; slot += workers) {
                    if (cancelled.getAsBoolean()) { throw new CancellationException(); }
                    var levels = shapes[slot];
                    var projection = new VulkanTreeProjection(levels[TreeLod.IMPOSTOR - 1], levels[TreeLod.IMPOSTOR],
                          (material, mip) -> standard.layer(standard.color, mip, layer(material)));
                    trees.write(trees.color, slot, ColorMipmaps.levels(projection.attributes, trees.width, trees.height,
                          ColorMipmaps.Kind.COLOR));
                    trees.write(trees.finish, slot, ColorMipmaps.boxLevels(projection.shape, trees.width, trees.height,
                          false));
                    treeAddresses[slot] = projection.addresses;
                }
            });
        }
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
        metalLayers = first < 0 ? count : previous.metals;
        beds = sectionBeds(walls);
        palette = Arrays.asList(keys).contains(null) ? null
              : new Palette(keys, channels, coordinates, metalLayers, List.copyOf(sources), beds, treeAddresses);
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

    /** The editor keeps just the small opaque wall mips used by its cross-section sprite. */
    private Map<Integer, ByteBuffer> sectionBeds(List<VulkanModel.Material> walls) {
        if (walls.isEmpty()) { return Map.of(); }
        var result = new HashMap<Integer, ByteBuffer>();
        for (var wall : walls) {
            result.computeIfAbsent(layer(wall), slot -> {
                int bytes = BED_SIZE * BED_SIZE * 4;
                var pixels = ByteBuffer.allocateDirect(bytes);
                pixels.put(standard.layer(standard.color, BED_MIP, slot)).flip();
                // The material alpha encodes relief, not opacity.
                for (int i = 3; i < bytes; i += 4) { pixels.put(i, (byte) 255); }
                return pixels.asReadOnlyBuffer();
            });
        }
        return Map.copyOf(result);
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

    private String cacheKey(VulkanModel.Material m, VulkanModel[] plant) {
        // The coverage of a projected decal belongs to this draw. Only its raw source files persist.
        if (DecalInk.stencil(m.id())) { return null; }
        String format = "Vulkan material " + SIZE;
        if (plant != null) {
            var mesh = plant[TreeLod.IMPOSTOR - 1];
            format = "Tree projection " + Arrays.hashCode(mesh.vertices()) + "/" + Arrays.hashCode(mesh.indices())
                  + "/" + Arrays.hashCode(plant[TreeLod.IMPOSTOR].vertices());
            for (var range : mesh.ranges()) {
                var finish = range.material();
                format += "/" + layer(finish) + "/" + Arrays.hashCode(finish.baseColor()) + "/" + finish.card()
                      + "/" + finish.alphaCutoff();
            }
        }
        // The active board texture root determines whether a glTF image uses an authored sidecar.
        var parts = new ArrayList<>(List.of(format, GpuMaterialMaps.boardTextures().getAbsolutePath(),
              new Maps(m).toString()));
        for (var image : new RigidGlb.Image[] { m.albedo(), m.normal(), m.finish(), m.occlusion(), m.height() }) {
            // Embedded images retain their path and index even when a GLB is edited.
            if (image != null && image.encoded() != null) { parts.add(BoardTextureCache.digest(image.encoded())); }
        }
        if (m.id().startsWith("flag:")) {
            if (FlagCode.KEY == null) { return null; }
            parts.add(FlagCode.KEY);
        }
        return BoardTextureCache.cookKey(COOKING_CODE, parts);
    }

    private static final class FlagCode {
        static final String KEY = BoardTextureCache.cookingCode(BoardFlagCloth.class,
              megamek.common.board.BoardFlag.class);
    }

    /** Filter full normals before packing XY. Only the final packed chains go into the KTX. */
    private byte[] prepare(String key, int slot, VulkanModel.Material m, ByteBuffer scratch,
          VulkanFlags.Artwork artwork, Set<BoardTextureCache.Source> files) {
        var directions = BoardTextureCache.recording(files, () -> {
            if (artwork == null) { color(slot, m, scratch); }
            else { cutout(standard, slot, BoardFlagCloth.paint(artwork.flag(), artwork.colours())); }
            return finish(slot, m, scratch);
        });
        byte[] data = packFinish(slot, directions, m.canopy() || m.scatter() > 0);
        if (key == null) { return data; }
        var maps = new BoardTextureCache.Levels[2];
        for (int i = 0; i < maps.length; i++) {
            var plane = i == 0 ? standard.color : standard.finish;
            var levels = new ByteBuffer[standard.levels];
            for (int j = 0; j < levels.length; j++) { levels[j] = standard.layer(plane, j, slot); }
            maps[i] = new BoardTextureCache.Levels(standard.width, standard.height, levels);
        }
        BoardTextureCache.writeArray(key, maps, files, data);
        return data;
    }

    private static MaterialPixels decode(RigidGlb.Image image) {
        return image.file() == null ? MaterialPixels.decode(image.encoded(), 4)
              : MaterialPixels.read(new File(image.file()), 4);
    }

    /** Decode a board material with its declared channel packing, or an ordinary glTF image as authored. */
    private static GpuMaterialMaps.Layout pixels(ByteBuffer target, RigidGlb.Image image, int usage) {
        if (image == null) {
            for (int at = 0; at < target.capacity(); at += 4) { target.putInt(at, -1); }
            return null;
        }
        var map = image.file() == null ? null
              : GpuMaterialMaps.modelMap(new File(image.file()), usage, GpuMaterialMaps.boardTextures());
        var source = map == null ? decode(image) : GpuMaterialMaps.packPixels(map.material(), map.layout());
        boolean srgb = usage == ModelTexture.USAGE_DIFFUSE || usage == ModelTexture.USAGE_EMISSIVE;
        target.put(0, GpuLinearImage.resize(source, SIZE, SIZE, srgb, false));
        return map == null ? null : map.layout();
    }

    /** Filter covered samples in linear light before generating the trilinear mip chain. */
    private static void cutout(Planes target, int slot, MaterialPixels source) {
        byte[] rgba = GpuLinearImage.resize(source, target.width, target.height, true, true);
        target.write(target.color, slot,
              ColorMipmaps.levels(rgba, target.width, target.height, ColorMipmaps.Kind.COLOR));
    }

    /** A draw follows mesh addresses into the live material array. Negative selectors denote snowy sprays. */
    int treeSurface(VulkanModel mesh, VulkanModel card) {
        float[] addresses = treeAddresses[layer(card.ranges().getFirst().material())];
        var data = storage(addresses.length + 4);
        int at = data.size;
        data.add(0, 0, 0, 0);
        for (int i = 0; i < mesh.ranges().size(); i++) {
            var material = mesh.ranges().get(i).material();
            data.items[at + i] = (layer(material) + 1) * ("canopy-snow-cutout".equals(material.id()) ? -1 : 1);
        }
        data.addAll(addresses);
        return at / 4;
    }

    private void color(int slot, VulkanModel.Material m, ByteBuffer scratch) {
        if (DecalInk.stencil(m.id())) {
            cutout(standard, slot, DecalInk.read(m.id()));
            return;
        }
        if (GpuBiomeVegetation.SEDGE.equals(m.id())) {
            var sedge = GpuMaterialMaps.board(GpuBiomeVegetation.SEDGE);
            cutout(standard, slot, GpuMaterialMaps.packPixels(sedge, GpuMaterialMaps.Layout.COLOR));
            return;
        }
        var rgba = new byte[SIZE * SIZE * 4];
        int usage = VulkanModel.Material.EMISSION_MAP.equals(m.id()) ? ModelTexture.USAGE_EMISSIVE : ModelTexture.USAGE_DIFFUSE;
        var layout = pixels(ByteBuffer.wrap(rgba), m.albedo(), usage);
        if (m.height() != null && layout != GpuMaterialMaps.Layout.COLOR_HEIGHT) {
            // HEIGHT applies the authored inversion. Filter height linearly, independently of colour coverage.
            pixels(scratch, m.height(), ModelTexture.USAGE_HEIGHT);
            for (int at = 0; at < rgba.length; at += 4) { rgba[at + 3] = scratch.get(at); }
        }
        standard.write(standard.color, slot, layout == GpuMaterialMaps.Layout.COLOR_HEIGHT || m.height() != null
              ? ColorMipmaps.boxLevels(rgba, SIZE, SIZE, true)
              : ColorMipmaps.levels(rgba, SIZE, SIZE, colorKind(m)));
    }

    private ByteBuffer[] finish(int slot, VulkanModel.Material m, ByteBuffer auxiliary) {
        var base = standard.layer(standard.finish, 0, slot);
        pixels(base, m.finish(), ModelTexture.USAGE_METALLIC_ROUGHNESS);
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
            // Keep the mean direction unit length before dropping Z.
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
