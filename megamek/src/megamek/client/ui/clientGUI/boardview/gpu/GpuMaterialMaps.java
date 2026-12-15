/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Set;
import java.util.function.Supplier;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;
import megamek.common.Configuration;
import megamek.logging.MMLogger;

/**
 * The renderer's GPU layouts of a board material, packed on the CPU from its Godot 4 Standard maps
 * ({@link GodotMaterial}). Files keep Godot's layout; the shaders keep their compact one: height beside colour,
 * occlusion beside the normal, one surface map per material. Packing moves bytes between channels unchanged, with two
 * exceptions: a normal's green turns from Godot and glTF's "up the image" to the board's "down the image" (+V), and
 * Godot's material factors (albedo colour, roughness, metallic, normal scale, subsurface strength) apply.
 */
final class GpuMaterialMaps {
    private static final MMLogger LOGGER = MMLogger.create(GpuMaterialMaps.class);
    enum Layout {
        /** Albedo with its alpha coverage. */
        COLOR,
        /** Albedo RGB with height in A: sculpted terrain. */
        COLOR_HEIGHT,
        /** The board's tangent normal (+R along +U, +G along +V) with opaque A. */
        NORMAL,
        /** Normal with ambient occlusion in A: sculpted terrain. */
        NORMAL_OCCLUSION,
        /** Normal XY, roughness in B, ambient occlusion in A: mud and scorch, whose shaders rebuild Z. */
        NORMAL_ROUGHNESS,
        /** Height, roughness, ambient occlusion, relief UV / .1 (Godot's heightmap_scale / 100): roads and magma. */
        RELIEF,
        /** Grain height, roughness, cracks and bubbles ({@code texture_cracks}), cloudiness (subsurface scattering): ice. */
        ICE,
        /** Ambient occlusion, roughness, thin-tissue transmission (subsurface scattering): a glTF occlusion map. */
        OCCLUSION,
        /** A model's finish: subsurface scattering in R, then roughness and metallic in G and B, as glTF packs them. */
        METALLIC_ROUGHNESS,
        /** Godot's heightmap in R, white high (heightmap_flip_texture inverts the image): a model's parallax. */
        HEIGHT,
        /** Linear emission RGB with exposed-melt coverage ({@code texture_coverage}) in A: molten lava. */
        MOLTEN_HEAT,
        /** Heat (emission) in R, crack glow ({@code texture_glow}) in A: solid crust. */
        CRUST_HEAT,
        /** The ice sheet's baked floes, as they are in {@code <name>_floes.png}: joints, snow, cracks, shards (terrain-ice.glsl). */
        FLOES
    }

    /** Mud and scorch keep roughness in their normal map's blue channel; their shaders rebuild the normal's Z. */
    static final Set<String> PACKED_ROUGHNESS = Set.of("terrain/surfaces/biome-mud", "terrain/surfaces/ground-scorch");
    /** The glTF metallic-roughness role and the heightmap's, which libGDX's ModelTexture usages lack. */
    static final int METALLIC_ROUGHNESS_USAGE = -1, HEIGHT_USAGE = -2;

    private GpuMaterialMaps() { }

    /** The board's material folder: {@code <name>.tres} resources, their maps and materials.json. */
    static File boardTextures() { return new File(Configuration.dataDir(), "models/board/textures"); }

    /** A board material's definition, for renderers outside an asset owner that compose their own textures. */
    static GodotMaterial board(String name) {
        File file = new File(boardTextures(), name + ".tres");
        if (!file.isFile()) { throw new IllegalArgumentException("Missing required Enhanced terrain asset: " + file); }
        return read(file, boardTextures());
    }

    /** A board material's colour (its albedo times its albedo colour, with its alpha); the caller owns the pixels. */
    static Pixmap color(String name) { return pack(board(name), Layout.COLOR); }

    /** Sculpted terrain keeps height beside its colour and occlusion beside its normal. */
    static boolean sculpted(String name) { return name.startsWith("terrain/surfaces/"); }

    static Layout colorLayout(String name) { return sculpted(name) ? Layout.COLOR_HEIGHT : Layout.COLOR; }

    static Layout normalLayout(String name) {
        return PACKED_ROUGHNESS.contains(name) ? Layout.NORMAL_ROUGHNESS : sculpted(name) ? Layout.NORMAL_OCCLUSION : Layout.NORMAL;
    }

    /** A material's name: its resource's path below the textures folder, without extension. */
    static String name(GodotMaterial material, File textures) {
        String relative = textures.toPath().toAbsolutePath().normalize()
              .relativize(material.file.toPath().toAbsolutePath().normalize()).toString().replace(File.separatorChar, '/');
        return relative.endsWith(".tres") ? relative.substring(0, relative.length() - ".tres".length()) : relative;
    }

    /** The map a model's finish (roughness, metallic, scattering) takes its grid from, or null when all are uniform. */
    static File finishMap(GodotMaterial material) {
        if (material.roughnessMap() != null) { return material.roughnessMap(); }
        if (material.metallicMap() != null) { return material.metallicMap(); }
        return material.subsurface();
    }

    /**
     * The board material a model's base colour image is the albedo of ({@code <name>_albedo.png} beside
     * {@code <name>.tres} in {@code textures}), or null.
     */
    static GodotMaterial boardMaterial(File image, File textures) {
        File path = image.getAbsoluteFile();
        if (!path.toPath().normalize().startsWith(textures.toPath().toAbsolutePath().normalize())) { return null; }
        String file = path.getName();
        int split = file.lastIndexOf('_');
        if (split <= 0 || !file.endsWith(".png")) { return null; }
        File resource = new File(path.getParentFile(), file.substring(0, split) + ".tres");
        if (!resource.isFile()) { return null; }
        try {
            GodotMaterial material = read(resource, textures);
            return same(path, material.albedo()) ? material : null;
        } catch (IllegalArgumentException | java.io.UncheckedIOException error) {
            // One broken resource must not stop every model sharing its albedo: they keep their GLB's own material.
            LOGGER.warn("Model materials keep their glTF finish: unreadable board material {}: {}", resource, error.getMessage());
            return null;
        }
    }

    /** Loader threads share parsed material definitions. */
    private static final java.util.Map<File, GodotMaterial> READS = new java.util.concurrent.ConcurrentHashMap<>();

    static GodotMaterial read(File resource, File textures) {
        File key = resource.getAbsoluteFile();
        GodotMaterial previous = READS.get(key);
        GodotMaterial material = GodotMaterial.read(key, textures, previous);
        if (previous != material) { READS.put(key, material); }
        return material;
    }

    /**
     * A material's emission as Godot's StandardMaterial3D reads it, where it is enabled: (colour + map) times energy
     * under the add operator, colour times map times energy under multiply, the colour decoded from sRGB. {@code glow}
     * is the constant part and {@code tint} the map's factor; a uniform map joins the glow, leaving {@code map} null.
     */
    record Emission(float[] tint, float[] glow, File map) {
        static final Emission NONE = new Emission(new float[3], new float[3], null);

        boolean glows() { return map != null || glow[0] > 0 || glow[1] > 0 || glow[2] > 0; }
    }

    static Emission emission(GodotMaterial material) {
        if (!material.emissionEnabled()) { return Emission.NONE; }
        float energy = material.emissionEnergy();
        if (energy < 0) { throw new IllegalArgumentException("Emission energy must be nonnegative: " + material.file); }
        float[] color = material.emissionColor(), tint = new float[3], glow = new float[3];
        boolean add = material.emissionOperator() == GodotMaterial.EMISSION_ADD;
        for (int index = 0; index < 3; index++) {
            float linear = GpuColor.linear(color[index]);
            glow[index] = add ? linear * energy : 0;
            tint[index] = add ? energy : linear * energy;
        }
        File map = material.emission();
        if (map != null) {
            int[] uniform = uniformColor(map);
            if (uniform != null) {
                for (int index = 0; index < 3; index++) { glow[index] += tint[index] * GpuColor.linear(uniform[index] / 255f); }
                map = null;
            }
        }
        return new Emission(tint, glow, map);
    }

    /**
     * A board material's finish for a draw of its own (a model's, a road's, a tile's), as Godot's StandardMaterial3D
     * reads it: roughness, metallic and subsurface scattering factors over the finish map ({@link Layout#METALLIC_ROUGHNESS},
     * which carries the factors itself, so they are 1 where it exists), the emission map's tint and constant glow
     * ({@link #emission}; without emission of its own, a tint of 1 and no glow leave a model's glTF emission as it is; its
     * {@code metadata/mmEmissionView} "scale offset", a far atlas's lit slits, follows the tint's RGB: the emission falls
     * with the view, {@link GpuModelMaterial}'s u_modelEmissionView),
     * and the heightmap's parallax: its depth along U and V in UV units (Godot's heightmap_scale / 100, negative where
     * Godot flips the tangent or binormal) and the deep parallax's layer range, 0 to 0 for a single step.
     */
    record ModelFinish(float roughness, float metallic, float scatter, File map, float[] tint, float[] glow, File emission,
          File heightmap, float depthU, float depthV, int minimumLayers, int maximumLayers) { }

    static ModelFinish modelFinish(GodotMaterial material) {
        float scatter = material.subsurfaceEnabled() ? material.subsurfaceStrength() : 0;
        if (scatter < 0 || scatter > 1) {
            throw new IllegalArgumentException("Invalid subsurface scattering strength: " + material.file);
        }
        File map = finishMap(material);
        boolean mapped = map != null;
        var emission = emission(material);
        boolean glows = material.emissionEnabled();
        File heightmap = material.kind == GodotMaterial.Kind.STANDARD ? material.heightmap() : null;
        float depth = material.heightmapScale() / 100;
        boolean deep = material.flag("heightmap_deep_parallax", false);
        // Godot's own range for the deep parallax's layers.
        int minimum = Math.clamp(material.integer("heightmap_min_layers", 8), 1, 64);
        int maximum = Math.clamp(material.integer("heightmap_max_layers", 32), 1, 64);
        float[] tint = glows ? emission.tint() : new float[] { 1, 1, 1 };
        String view = material.text("metadata/mmEmissionView");
        if (glows && view != null) {
            String[] pair = view.trim().split(" ");
            tint = Arrays.copyOf(tint, 5);
            tint[3] = Float.parseFloat(pair[0]);
            tint[4] = Float.parseFloat(pair[1]);
        }
        return new ModelFinish(mapped ? 1 : material.roughness(), mapped ? 1 : material.metallic(), mapped ? 1 : scatter, map,
              tint, glows ? emission.glow() : new float[3], emission.map(),
              heightmap, material.flag("heightmap_flip_tangent", false) ? -depth : depth,
              material.flag("heightmap_flip_binormal", false) ? -depth : depth,
              deep ? minimum : 0, deep ? maximum : 0);
    }

    /** A model's image as one of a board material's maps: the pixels of its GPU layout, and its cache key suffix. */
    record ModelMap(Supplier<Pixmap> pixels, Layout layout) {
        String suffix() { return cacheSuffix(layout); }
    }

    /**
     * When a model's image is a map of a board material in {@code textures} (Material Maker names it
     * {@code <name>_<map>.png} beside {@code <name>.tres}), the layout its glTF role ({@code usage}) takes, exactly as
     * the board's own draws take it; otherwise null, and the image loads as it is.
     */
    static ModelMap modelMap(File image, int usage, File textures) {
        File path = image.getAbsoluteFile();
        if (!path.toPath().normalize().startsWith(textures.toPath().toAbsolutePath().normalize())) { return null; }
        String file = path.getName();
        int split = file.lastIndexOf('_');
        if (split <= 0 || !file.endsWith(".png")) { return null; }
        File resource = new File(path.getParentFile(), file.substring(0, split) + ".tres");
        if (!resource.isFile()) { return null; }
        GodotMaterial material;
        try {
            material = read(resource, textures);
        } catch (IllegalArgumentException | java.io.UncheckedIOException error) {
            // As boardMaterial: the model keeps its own images, as they are.
            LOGGER.warn("Model maps load as they are: unreadable board material {}: {}", resource, error.getMessage());
            return null;
        }
        String name = name(material, textures);
        Layout layout = switch (usage) {
            case ModelTexture.USAGE_DIFFUSE -> same(path, material.albedo()) ? colorLayout(name) : null;
            case ModelTexture.USAGE_NORMAL -> same(path, material.normal()) ? normalLayout(name) : null;
            case ModelTexture.USAGE_AMBIENT -> same(path, material.occlusion()) || same(path, material.roughnessMap())
                  ? Layout.OCCLUSION : null;
            case METALLIC_ROUGHNESS_USAGE -> same(path, finishMap(material)) ? Layout.METALLIC_ROUGHNESS : null;
            case HEIGHT_USAGE -> same(path, material.heightmap()) ? Layout.HEIGHT : null;
            default -> null;
        };
        if (layout == null) { return null; }
        return new ModelMap(() -> pack(material, layout), layout);
    }

    /**
     * Texture caches key a layout by its main map's path and this suffix. Colour and normal layouts have none, so the
     * board's own draws of a material (GpuAssets) and a model naming the same map share one texture.
     */
    static String cacheSuffix(Layout layout) {
        return switch (layout) {
            case COLOR, COLOR_HEIGHT, NORMAL, NORMAL_OCCLUSION, NORMAL_ROUGHNESS -> "";
            default -> "#" + layout.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static boolean same(File path, File map) {
        return map != null && map.toPath().toAbsolutePath().normalize().equals(path.toPath().normalize());
    }

    /** A packed layout; the caller owns the returned RGBA8888 pixels. */
    static Pixmap pack(GodotMaterial material, Layout layout) {
        material.sources().forEach(GpuTextureCompression::used);
        Packer packer = new Packer(material, layout);
        byte[] rgba = packer.pack();
        Pixmap pixels = new Pixmap(packer.width, packer.height, Pixmap.Format.RGBA8888);
        pixels.getPixels().put(rgba).position(0);
        return pixels;
    }

    /** The map whose dimensions a layout takes, before any decoding. */
    static File primary(GodotMaterial material, Layout layout) {
        return switch (layout) {
            case COLOR, COLOR_HEIGHT -> material.albedo();
            case NORMAL, NORMAL_OCCLUSION, NORMAL_ROUGHNESS -> required(material, material.normal(), "normal map");
            case RELIEF, ICE, HEIGHT -> required(material, material.heightmap(), "heightmap");
            case OCCLUSION -> material.occlusion() != null ? material.occlusion()
                  : required(material, material.roughnessMap(), "ORM map");
            case METALLIC_ROUGHNESS -> required(material, finishMap(material), "roughness, metallic or scattering map");
            case MOLTEN_HEAT, CRUST_HEAT -> required(material, material.emission(), "emission map");
            case FLOES -> material.beside("floes");
        };
    }

    /** Every file a layout reads, so a missing one fails before any upload. */
    static java.util.List<File> maps(GodotMaterial material, Layout layout) {
        var maps = new java.util.ArrayList<File>();
        maps.add(primary(material, layout));
        switch (layout) {
            case COLOR -> { }
            case COLOR_HEIGHT -> maps.add(required(material, material.heightmap(), "heightmap"));
            case NORMAL -> { }
            case NORMAL_OCCLUSION -> maps.add(material.occlusion());
            case NORMAL_ROUGHNESS -> { maps.add(material.occlusion()); maps.add(material.roughnessMap()); }
            case RELIEF -> { maps.add(material.roughnessMap()); maps.add(material.occlusion()); }
            case HEIGHT -> { }
            case ICE -> { maps.add(material.roughnessMap()); maps.add(material.subsurface()); maps.add(material.extra("cracks")); }
            case OCCLUSION -> { maps.add(material.roughnessMap()); maps.add(material.subsurface()); }
            case METALLIC_ROUGHNESS -> {
                maps.add(material.roughnessMap());
                maps.add(material.metallicMap());
                maps.add(material.subsurface());
            }
            case MOLTEN_HEAT -> maps.add(material.extra("coverage"));
            case CRUST_HEAT -> maps.add(material.extra("glow"));
            case FLOES -> { }
        }
        maps.removeIf(java.util.Objects::isNull);
        return maps;
    }

    /** One channel of a map exactly as stored (Godot's TextureChannel), with its dimensions. */
    record Channel(byte[] values, int width, int height) { }

    static Channel channel(File map, int channel) {
        Map8 decoded = Map8.decode(map);
        if (decoded.channels == 1 && channel != GodotMaterial.ALPHA) {
            return new Channel(decoded.bytes, decoded.width, decoded.height);
        }
        byte[] values = new byte[decoded.width * decoded.height];
        for (int pixel = 0; pixel < values.length; pixel++) { values[pixel] = (byte) decoded.value(pixel, channel); }
        return new Channel(values, decoded.width, decoded.height);
    }

    /** The two scalar factors a CPU unit surface can carry, using the same channel and factor rules as GL. */
    static float[] meanFinish(String name) {
        var material = board(name);
        var packer = new Packer(material, Layout.METALLIC_ROUGHNESS);
        var surface = new Surface(packer);
        var grid = packer.map(primary(material, Layout.METALLIC_ROUGHNESS));
        int pixels = grid.width * grid.height;
        long roughness = 0;
        long metallic = 0;
        for (int i = 0; i < pixels; i++) {
            roughness += surface.roughness(i);
            metallic += surface.metallic(i);
        }
        return new float[] { roughness / (255f * pixels), metallic / (255f * pixels) };
    }

    /** A colour map's mean, decoded from sRGB: the linear RGB it averages to. */
    static float[] meanColor(File map) {
        Map8 decoded = Map8.decode(map);
        double[] sum = new double[3];
        int texels = decoded.width * decoded.height;
        for (int pixel = 0; pixel < texels; pixel++) {
            for (int channel = 0; channel < 3; channel++) {
                sum[channel] += GpuColor.linear(decoded.value(pixel, channel) / 255f);
            }
        }
        return new float[] { (float) (sum[0] / texels), (float) (sum[1] / texels), (float) (sum[2] / texels) };
    }

    /** A map's RGB where every texel shares it, or null where the map varies. */
    /** A map's uniform colour, decoded once while the file is unchanged; models share emission maps. */
    private record Uniform(long modified, long length, int[] color) { }

    private static final java.util.Map<File, Uniform> UNIFORMS = new java.util.concurrent.ConcurrentHashMap<>();

    static int[] uniformColor(File map) {
        File key = map.getAbsoluteFile();
        long modified = key.lastModified(), length = key.length();
        Uniform known = UNIFORMS.get(key);
        if (known == null || known.modified() != modified || known.length() != length) {
            known = new Uniform(modified, length, decodeUniformColor(key));
            UNIFORMS.put(key, known);
        }
        return known.color() == null ? null : known.color().clone();
    }

    private static int[] decodeUniformColor(File map) {
        Map8 decoded = Map8.decode(map);
        int[] rgb = { decoded.value(0, 0), decoded.value(0, 1), decoded.value(0, 2) };
        for (int pixel = 1; pixel < decoded.width * decoded.height; pixel++) {
            for (int c = 0; c < 3; c++) {
                if (decoded.value(pixel, c) != rgb[c]) { return null; }
            }
        }
        return rgb;
    }

    private static File required(GodotMaterial material, File map, String what) {
        if (map == null) { throw new IllegalArgumentException("Board material needs its " + what + ": " + material.file); }
        return map;
    }

    /** A PNG's width and height from its header. */
    static int[] size(File png) {
        if (!png.isFile()) { throw new IllegalArgumentException("Missing required board material map: " + png); }
        try (var input = new DataInputStream(Files.newInputStream(png.toPath()))) {
            byte[] header = input.readNBytes(24);
            if (header.length < 24 || header[0] != (byte) 137 || header[1] != 'P' || header[2] != 'N' || header[3] != 'G'
                  || header[12] != 'I' || header[13] != 'H' || header[14] != 'D' || header[15] != 'R') {
                throw new IllegalArgumentException("Board material maps are PNG images: " + png);
            }
            return new int[] { readInt(header, 16), readInt(header, 20) };
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot read board material map: " + png, error);
        }
    }

    private static int readInt(byte[] bytes, int at) {
        return (bytes[at] & 255) << 24 | (bytes[at + 1] & 255) << 16 | (bytes[at + 2] & 255) << 8 | bytes[at + 3] & 255;
    }

    /** Keep the file's one to four channels until packing, especially for single-channel surface maps. */
    private record Map8(int width, int height, int channels, byte[] bytes) {
        static Map8 decode(File file) {
            if (!file.isFile()) { throw new IllegalArgumentException("Missing required board material map: " + file); }
            Pixmap pixels = GpuColorTexture.decodeRaw(new FileHandle(file));
            try {
                int channels = switch (pixels.getFormat()) {
                    case Alpha, Intensity -> 1;
                    case LuminanceAlpha -> 2;
                    case RGB888 -> 3;
                    case RGBA8888 -> 4;
                    default -> throw new IllegalArgumentException("Unsupported material map format: " + file);
                };
                byte[] bytes = new byte[pixels.getWidth() * pixels.getHeight() * channels];
                pixels.getPixels().get(0, bytes);
                return new Map8(pixels.getWidth(), pixels.getHeight(), channels, bytes);
            } finally { pixels.dispose(); }
        }

        int value(int pixel, int channel) {
            int at = pixel * channels;
            if (channel == GodotMaterial.ALPHA) {
                return channels == 1 || channels == 3 ? 255 : bytes[at + channels - 1] & 255;
            }
            // A single colour channel in a decoded file is luminance, even when libGDX calls it Alpha.
            if (channels <= 2) { return bytes[at] & 255; }
            if (channel == GodotMaterial.GRAYSCALE) {
                return Math.round(((bytes[at] & 255) + (bytes[at + 1] & 255) + (bytes[at + 2] & 255)) / 3f);
            }
            return bytes[at + channel] & 255;
        }
    }

    private static final class Packer {
        private final GodotMaterial material;
        private final Layout layout;
        private final java.util.Map<File, Map8> decoded = new java.util.HashMap<>();
        private int width, height;

        Packer(GodotMaterial material, Layout layout) {
            this.material = material;
            this.layout = layout;
        }

        /** A map combined into this layout: every combined map shares the layout's dimensions, without resampling. */
        private Map8 map(File file) {
            if (file == null) { return null; }
            Map8 map = decoded.get(file);
            if (map != null) { return map; }
            map = Map8.decode(file);
            decoded.put(file, map);
            if (width == 0) {
                width = map.width;
                height = map.height;
            } else if (map.width != width || map.height != height) {
                throw new IllegalArgumentException("Maps packed into one GPU texture must share dimensions: " + file + " is "
                      + map.width + "x" + map.height + ", " + primary(material, layout) + " is " + width + "x" + height);
            }
            return map;
        }

        byte[] pack() {
            Map8 primary = map(primary(material, layout));
            // Only these layouts have a single input. Its bytes belong to this packer and can be reused.
            boolean reuse = primary.channels == 4 && (layout == Layout.COLOR || layout == Layout.FLOES);
            byte[] out = reuse ? primary.bytes : new byte[width * height * 4];
            switch (layout) {
                case COLOR, COLOR_HEIGHT -> {
                    Map8 heights = layout == Layout.COLOR_HEIGHT ? map(required(material, material.heightmap(), "heightmap")) : null;
                    float[] tint = material.albedoColor();
                    boolean tinted = tint[0] != 1 || tint[1] != 1 || tint[2] != 1 || tint[3] != 1;
                    if (reuse && !tinted) { return out; }
                    float[] linear = { GpuColor.linear(tint[0]), GpuColor.linear(tint[1]), GpuColor.linear(tint[2]) };
                    boolean flipped = heights != null && material.heightmapFlipped();
                    for (int pixel = 0, at = 0; pixel < width * this.height; pixel++, at += 4) {
                        for (int c = 0; c < 3; c++) {
                            int value = primary.value(pixel, c);
                            // Godot multiplies the linear texel by the linear albedo colour.
                            out[at + c] = (byte) (tint[c] != 1
                                  ? Math.round(GpuColor.display(GpuColor.linear(value / 255f) * linear[c]) * 255) : value);
                        }
                        out[at + 3] = (byte) (heights != null ? height(heights, pixel, flipped)
                              : tinted ? Math.round(primary.value(pixel, 3) * tint[3]) : primary.value(pixel, 3));
                    }
                }
                case HEIGHT -> {
                    boolean flipped = material.heightmapFlipped();
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        byte value = (byte) height(primary, pixel, flipped);
                        out[at] = out[at + 1] = out[at + 2] = value;
                        out[at + 3] = (byte) 255;
                    }
                }
                case NORMAL, NORMAL_OCCLUSION, NORMAL_ROUGHNESS -> {
                    Surface surface = new Surface(this);
                    float scale = material.normalScale();
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        int x = primary.value(pixel, 0), y = 255 - primary.value(pixel, 1), z = primary.value(pixel, 2);
                        if (scale != 1) {
                            // Godot rebuilds the map's height from X and Y, then takes normalize(mix(N, mapped,
                            // normal_scale)): in tangent space N is +Z.
                            float mx = x / 255f * 2 - 1, my = y / 255f * 2 - 1;
                            float mz = (float) Math.sqrt(Math.max(0, 1 - mx * mx - my * my));
                            float nx = mx * scale, ny = my * scale, nz = 1 + (mz - 1) * scale;
                            float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                            if (length > 1e-6f) {
                                x = encode(nx / length);
                                y = encode(ny / length);
                                z = encode(nz / length);
                            } else {
                                x = y = 128;
                                z = 255;
                            }
                        }
                        out[at] = (byte) x;
                        out[at + 1] = (byte) y;
                        out[at + 2] = (byte) (layout == Layout.NORMAL_ROUGHNESS ? surface.roughness(pixel) : z);
                        out[at + 3] = (byte) (layout == Layout.NORMAL ? 255 : surface.occlusion(pixel));
                    }
                }
                case RELIEF, ICE -> {
                    Surface surface = new Surface(this);
                    Map8 cracks = layout == Layout.ICE ? map(material.extra("cracks")) : null;
                    int relief = Math.clamp(Math.round(material.heightmapScale() * 25.5f), 0, 255);
                    boolean flipped = material.heightmapFlipped();
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        out[at] = (byte) height(primary, pixel, flipped);
                        out[at + 1] = (byte) surface.roughness(pixel);
                        out[at + 2] = (byte) (cracks != null ? cracks.value(pixel, 0) : surface.occlusion(pixel));
                        out[at + 3] = (byte) (cracks != null ? surface.subsurface(pixel) : relief);
                    }
                }
                case OCCLUSION, METALLIC_ROUGHNESS -> {
                    Surface surface = new Surface(this);
                    boolean occlusion = layout == Layout.OCCLUSION;
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        out[at] = (byte) (occlusion ? surface.occlusion(pixel) : surface.subsurface(pixel));
                        out[at + 1] = (byte) surface.roughness(pixel);
                        out[at + 2] = (byte) (occlusion ? surface.subsurface(pixel) : surface.metallic(pixel));
                        out[at + 3] = (byte) 255;
                    }
                }
                case FLOES -> {
                    if (reuse) { return out; }
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        for (int channel = 0; channel < 4; channel++) { out[at + channel] = (byte) primary.value(pixel, channel); }
                    }
                }
                case MOLTEN_HEAT, CRUST_HEAT -> {
                    boolean molten = layout == Layout.MOLTEN_HEAT;
                    Map8 mask = map(material.extra(molten ? "coverage" : "glow"));
                    for (int pixel = 0, at = 0; pixel < width * height; pixel++, at += 4) {
                        out[at] = (byte) primary.value(pixel, 0);
                        // The crust's renderer reads heat (R) and glow (A); its G and B are unused and stay neutral.
                        out[at + 1] = (byte) (molten ? primary.value(pixel, 1) : 128);
                        out[at + 2] = (byte) (molten ? primary.value(pixel, 2) : 128);
                        out[at + 3] = (byte) mask.value(pixel, 0);
                    }
                }
            }
            return out;
        }

        /** {@code flipped} is the material's heightmapFlipped, read once per layout: it parses a property. */
        private static int height(Map8 heightmap, int pixel, boolean flipped) {
            int value = heightmap.value(pixel, 0);
            return flipped ? 255 - value : value;
        }
    }

    /**
     * Godot's scalar surface properties, each from its channel of a map times its factor, or the factor alone. A map is
     * decoded when a layout first reads it, so a layout never depends on maps it does not pack.
     */
    private static final class Surface {
        private final Packer packer;
        private final GodotMaterial material;
        private final int occlusionChannel, roughnessChannel, metallicChannel;
        private final float roughnessFactor, metallicFactor, subsurfaceStrength;
        private Map8 occlusion, roughness, metallic, subsurface;
        private boolean occlusionRead, roughnessRead, metallicRead, subsurfaceRead;

        Surface(Packer packer) {
            this.packer = packer;
            material = packer.material;
            occlusionChannel = material.occlusionChannel();
            roughnessChannel = material.roughnessChannel();
            metallicChannel = material.metallicChannel();
            roughnessFactor = material.roughness();
            metallicFactor = material.metallic();
            subsurfaceStrength = material.subsurfaceEnabled() ? material.subsurfaceStrength() : 0;
        }

        int occlusion(int pixel) {
            if (!occlusionRead) { occlusion = packer.map(material.occlusion()); occlusionRead = true; }
            return occlusion == null ? 255 : occlusion.value(pixel, occlusionChannel);
        }

        int roughness(int pixel) {
            if (!roughnessRead) { roughness = packer.map(material.roughnessMap()); roughnessRead = true; }
            return scaled(roughness, pixel, roughnessChannel, roughnessFactor);
        }

        int metallic(int pixel) {
            if (!metallicRead) { metallic = packer.map(material.metallicMap()); metallicRead = true; }
            return scaled(metallic, pixel, metallicChannel, metallicFactor);
        }

        int subsurface(int pixel) {
            if (!subsurfaceRead) { subsurface = packer.map(material.subsurface()); subsurfaceRead = true; }
            return scaled(subsurface, pixel, GodotMaterial.RED, subsurfaceStrength);
        }

        private static int scaled(Map8 map, int pixel, int channel, float factor) {
            if (map == null) { return Math.clamp(Math.round(factor * 255), 0, 255); }
            int value = map.value(pixel, channel);
            return factor == 1 ? value : Math.clamp(Math.round(value * factor), 0, 255);
        }
    }

    private static int encode(float component) { return Math.clamp(Math.round((component * .5f + .5f) * 255), 0, 255); }
}
