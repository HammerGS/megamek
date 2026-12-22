/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import megamek.common.Configuration;

/** Board material definitions, image preparation and CPU asset work shared by Vulkan and the editor. */
final class GpuAssets {
    /** The marked box's model and material id: what a missing or unreadable model draws as, in every view. */
    static final String MISSING = "missing-asset";
    static final float MATERIAL_ANISOTROPY = 8;
    static final String ICE = "terrain/ice/ice-sheet";
    static final List<String> TUNDRA_CARPETS = List.of("tundra-ground", "tundra-ground-variant");

    private final File textures = GpuMaterialMaps.boardTextures();
    private final Map<String, GodotMaterial> definitions = new HashMap<>();
    private final Map<String, Float> coverages = new HashMap<>();
    private GpuMaterialCatalog catalog;
    private LavaEmission lavaEmission;
    private BoardScene.Pixels incline;
    private BoardScene.Pixels highIncline;

    /** A board material's Godot 4 Standard definition, read once per asset owner (asset reload makes a fresh owner). */
    GodotMaterial definition(String name) {
        return definitions.computeIfAbsent(name, key -> {
            File file = new File(textures, key + ".tres");
            return GpuMaterialMaps.read(requireFile(file), textures);
        });
    }

    GpuMaterialCatalog catalog() {
        if (catalog == null) { catalog = GpuMaterialCatalog.read(new File(textures, "materials.json")); }
        return catalog;
    }

    /**
     * How many times its catalogued ground a loose material's texture covers: 1 at its catalogued width, 2 at twice
     * that width. Every renderer that repeats the material in world space multiplies its repeat by this.
     */
    float coverage(String name) {
        return coverages.computeIfAbsent(name, key -> {
            int[] size = GpuMaterialMaps.size(definition(key).albedo());
            return catalog().coverage(key, size[0], size[1]);
        });
    }

    /** The road repeat in metres: {@link BoardRelief#detailMetres}(1), one hex width (30 m) over 5. */
    private static final float ROAD_REPEAT_METRES = 30f / 5;

    /**
     * How many road repeats one repeat of a road material covers: its catalogued {@code metres} in road repeats, or
     * one without them, widened with its texture ({@link #coverage}). Its road, bridge deck and tunnel floor multiply
     * the road repeat by this.
     */
    float roadCoverage(String name) {
        float metres = catalog().loose(name).metres();
        return coverage(name) * (Float.isNaN(metres) ? 1 : metres / ROAD_REPEAT_METRES);
    }

    /**
     * How many road repeats one repeat of a sculpted material covers ({@link #sculptTile}, its catalogued metres), for
     * the road paint that lays it beside its own ground (a sandy verge) or on its own.
     */
    float sculptCoverage(String name) { return sculptTile(name) / ROAD_REPEAT_METRES; }

    private static String sculptName(String name) { return "terrain/surfaces/" + name; }

    float iceCoverage() { return coverage(ICE); }

    static String magmaName(boolean molten) { return molten ? "terrain/lava/lava-flow" : "terrain/lava/lava-crust"; }

    /** The exported linear emission's scale and area mean, owned with the corresponding material maps. */
    record LavaEmission(float scale, float red, float green, float blue) { }

    LavaEmission lavaEmission() {
        if (lavaEmission != null) { return lavaEmission; }
        GodotMaterial lava = definition(magmaName(true));
        File emission = lava.emission();
        if (emission == null) { throw new IllegalArgumentException("Molten lava needs its emission map: " + lava.file); }
        // The Godot material's emission energy is the exported linear emission's scale.
        float scale = lava.emissionEnergy();
        if (scale < 0) { throw new IllegalArgumentException("Lava emission energy must be nonnegative: " + lava.file); }
        // Area lighting and the visible melt must use the same linear radiance, independent of coverage in alpha.
        var pixels = GpuMaterialMaps.packPixels(lava, GpuMaterialMaps.Layout.MOLTEN_HEAT);
        int texels = pixels.width() * pixels.height();
        long red = 0, green = 0, blue = 0;
        for (int pixel = 0; pixel < texels; pixel++) {
            red += pixels.value(pixel, 0);
            green += pixels.value(pixel, 1);
            blue += pixels.value(pixel, 2);
        }
        double factor = scale / (255.0 * texels);
        lavaEmission = new LavaEmission(scale, (float) (red * factor), (float) (green * factor), (float) (blue * factor));
        return lavaEmission;
    }

    /**
     * Work on the common pool, so at most its parallelism runs at once; without at least two of its threads (where
     * supplyAsync's default would start a thread per task) the work runs at once, on the calling thread. Whoever asks
     * for the result ({@link #joined}) before a pool thread took the work runs it itself: at a load the pool is busy
     * with long work (material packs, model files), and the render thread would wait behind all of it for a few
     * milliseconds of its own.
     */
    static <T> CompletableFuture<T> pooled(Supplier<T> work) {
        return pooled(work, pool());
    }

    /** Queue in the owning pool while allowing a caller of {@link #joined} to claim pending work. */
    static <T> CompletableFuture<T> pooled(Supplier<T> work, Executor executor) {
        Pooled<T> task = new Pooled<>(work);
        executor.execute(task);
        return task;
    }

    /** {@link #pooled} work: run once, by the pool or by the thread that joins it first. */
    private static final class Pooled<T> extends CompletableFuture<T> implements Runnable {
        private final Supplier<T> work;
        private final java.util.concurrent.atomic.AtomicBoolean taken = new java.util.concurrent.atomic.AtomicBoolean();

        Pooled(Supplier<T> work) { this.work = work; }

        @Override
        public void run() {
            if (isDone() || !taken.compareAndSet(false, true)) { return; }
            try {
                complete(work.get());
            } catch (Throwable failure) {
                completeExceptionally(failure);
            }
        }
    }

    /** {@link #pooled}'s executor. */
    private static Executor pool() {
        return ForkJoinPool.getCommonPoolParallelism() > 1 ? ForkJoinPool.commonPool() : Runnable::run;
    }

    /** The result of {@link #pooled} work, or the work's own failure. */
    static <T> T joined(CompletableFuture<T> work) {
        if (work instanceof Pooled<T> task) { task.run(); }
        try {
            return work.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) { throw cause; }
            if (failure.getCause() instanceof Error cause) { throw cause; }
            throw failure;
        }
    }

    /** The close view's pixel, metres: the look every zoom averages (closeLevel). */
    static final float CLOSE_PIXEL = .1f;

    /**
     * The mip level the close view ({@link #CLOSE_PIXEL}) reads of a
     * {@code width}-texel map repeating every {@code tile} metres: the finer of the two its trilinear filter blends, so
     * every coarser level carries all the spread the close view averages.
     */
    static int closeLevel(int width, float tile) {
        return Math.max(0, (int) Math.floor(Math.log(CLOSE_PIXEL * width / tile) / Math.log(2) + 1e-4));
    }

    /**
     * The GGX alpha^2 (roughness^4, light-model.glsl) that unit normals averaging to length l add to their own mean: a
     * von Mises-Fisher lobe of concentration kappa = l (3 - l^2) / (1 - l^2) adds 1 / (2 kappa), and normals that cancel
     * read fully rough.
     * Agreement within the float sums' rounding (1e-6, finer than two neighbouring 8-bit normals) adds nothing: the
     * fourth root would turn it into visible roughness on a smooth surface.
     */
    static float spreadAlpha2(float l) {
        if (l >= .999999f) { return 0; }
        float l2 = l * l;
        return (1 - l2) / Math.max(2 * l * (3 - l2), 1e-6f);
    }

    /** A byte as a value in [0, 1], as GGX alpha^2 (roughness^4) and as a signed tangent normal component. */
    private static final float[] UNIT = new float[256], ALPHA2 = new float[256], SIGNED = new float[256];

    static {
        for (int code = 0; code < 256; code++) {
            UNIT[code] = code / 255f;
            ALPHA2[code] = UNIT[code] * UNIT[code] * UNIT[code] * UNIT[code];
            SIGNED[code] = code / 127.5f - 1;
        }
    }

    /**
     * The mip levels below 0 of one unit of a data array's layers, level 0 being the layers themselves (width by height
     * RGBA8 texels). Every channel holds the exact means of level 0 over its texels, reduced level by level. Where
     * {@code roughness} names a layer's roughness channel (-1 for none), layer 0 is the unit's normal: tangent X, Y and
     * Z in RGB, or X and Y alone where it names layer 0's own B (Z rebuilt). Up to the close view's level {@code close}
     * ({@link #closeLevel}) the normal is its unit normals' mean direction and the roughness its plain mean, as the
     * close view has always shaded them. Above it, the levels average the close level's unit normals, unnormalised (the length
     * is their agreement; X and Y alone stay renormalised, as a shader rebuilds Z), and its roughness as alpha^2, which
     * those normals' spread widens ({@link #spreadAlpha2}): the close view averaged.
     */
    static List<List<ByteBuffer>> mipmaps(List<ByteBuffer> layers, int width, int height, int[] roughness, int close) {
        int count = layers.size();
        boolean normal = Arrays.stream(roughness).anyMatch(channel -> channel >= 0), packed = roughness[0] >= 0;
        int normalChannels = normal ? (packed ? 2 : 3) : 0;
        // Level 1 straight from level 0's bytes, each later level from the one before; the channels the normal writes
        // keep no means of their own.
        float[][] means = new float[count * 4][], normals = new float[0][];
        boolean even = width % 2 == 0 && height % 2 == 0;
        byte[] texels = new byte[width * height * 4];
        for (int layer = 0; layer < count; layer++) {
            layers.get(layer).get(0, texels);
            if (layer == 0 && normal) {
                normals = even ? halvedNormals(texels, width, height, packed) : unitNormals(texels, width * height, packed);
                for (int axis = 0; !even && axis < 3; axis++) { normals[axis] = halved(normals[axis], width, height); }
            }
            for (int channel = layer == 0 ? normalChannels : 0; channel < 4; channel++) {
                float[] decode = channel == roughness[layer] && close == 0 ? ALPHA2 : UNIT;
                means[layer * 4 + channel] = even ? halved(texels, channel, width, height, decode)
                      : halved(decoded(texels, channel, decode), width, height);
            }
        }
        var mipmaps = new ArrayList<List<ByteBuffer>>();
        for (int layer = 0; layer < count; layer++) { mipmaps.add(new ArrayList<>()); }
        for (int level = 1, w = Math.max(1, width >> 1), h = Math.max(1, height >> 1); ; level++) {
            boolean averaged = level > close;
            float[] lengths = normal ? lengths(normals) : null;
            for (int layer = 0; layer < count; layer++) {
                byte[] bytes = new byte[w * h * 4];
                for (int channel = 0; channel < 4; channel++) {
                    if (layer == 0 && channel < normalChannels) {
                        encodeNormal(normals[channel], packed || !averaged ? lengths : null, bytes, channel);
                    } else if (channel == roughness[layer] && averaged) {
                        encodeRoughness(means[layer * 4 + channel], lengths, bytes, channel);
                    } else {
                        encode(means[layer * 4 + channel], bytes, channel);
                    }
                }
                mipmaps.get(layer).add(ByteBuffer.wrap(bytes));
            }
            if (w == 1 && h == 1) { return mipmaps; }
            if (level == close) {
                // The close view's level: its unit normals and its roughness as alpha^2 are what the coarser levels average.
                for (int texel = 0; normal && texel < lengths.length; texel++) {
                    float scale = lengths[texel] > 1e-6f ? 1 / lengths[texel] : 0;
                    for (float[] axis : normals) { axis[texel] *= scale; }
                }
                for (int layer = 0; layer < count; layer++) {
                    if (roughness[layer] < 0) { continue; }
                    float[] values = means[layer * 4 + roughness[layer]];
                    for (int texel = 0; texel < values.length; texel++) {
                        values[texel] = values[texel] * values[texel] * values[texel] * values[texel];
                    }
                }
            }
            for (int index = 0; index < means.length; index++) {
                if (means[index] != null) { means[index] = halved(means[index], w, h); }
            }
            for (int axis = 0; axis < normals.length; axis++) { normals[axis] = halved(normals[axis], w, h); }
            w = Math.max(1, w >> 1);
            h = Math.max(1, h >> 1);
        }
    }

    /** One channel's level 1 from level 0's RGBA bytes: the mean of each 2 by 2 texels' decoded values. */
    private static float[] halved(byte[] texels, int channel, int width, int height, float[] decode) {
        int halfWidth = Math.max(1, width >> 1), halfHeight = Math.max(1, height >> 1);
        float[] half = new float[halfWidth * halfHeight];
        for (int y = 0; y < halfHeight; y++) {
            int row0 = Math.min(2 * y, height - 1) * width, row1 = Math.min(2 * y + 1, height - 1) * width;
            for (int x = 0; x < halfWidth; x++) {
                int x0 = Math.min(2 * x, width - 1), x1 = Math.min(2 * x + 1, width - 1);
                half[y * halfWidth + x] = .25f * (decode[texels[(row0 + x0) * 4 + channel] & 255]
                      + decode[texels[(row0 + x1) * 4 + channel] & 255] + decode[texels[(row1 + x0) * 4 + channel] & 255]
                      + decode[texels[(row1 + x1) * 4 + channel] & 255]);
            }
        }
        return half;
    }

    /** The mean unit normal of each 2 by 2 texels of a normal layer's RGB (or RG, Z rebuilt) bytes: level 1. */
    private static float[][] halvedNormals(byte[] texels, int width, int height, boolean packed) {
        int halfWidth = Math.max(1, width >> 1), halfHeight = Math.max(1, height >> 1);
        float[][] half = new float[3][halfWidth * halfHeight];
        for (int y = 0; y < halfHeight; y++) {
            int row0 = Math.min(2 * y, height - 1) * width, row1 = Math.min(2 * y + 1, height - 1) * width;
            for (int x = 0; x < halfWidth; x++) {
                int x0 = Math.min(2 * x, width - 1), x1 = Math.min(2 * x + 1, width - 1);
                int at = y * halfWidth + x;
                addUnitNormal(texels, row0 + x0, packed, half, at);
                addUnitNormal(texels, row0 + x1, packed, half, at);
                addUnitNormal(texels, row1 + x0, packed, half, at);
                addUnitNormal(texels, row1 + x1, packed, half, at);
            }
        }
        return half;
    }

    /** A quarter of one texel's unit normal, added to the sums at {@code at}. */
    private static void addUnitNormal(byte[] texels, int texel, boolean packed, float[][] sums, int at) {
        float x = SIGNED[texels[texel * 4] & 255], y = SIGNED[texels[texel * 4 + 1] & 255];
        float z = packed ? (float) Math.sqrt(Math.max(0, 1 - x * x - y * y)) : SIGNED[texels[texel * 4 + 2] & 255];
        float length = (float) Math.sqrt(x * x + y * y + z * z);
        float scale = length > 0 ? .25f / length : 0;
        sums[0][at] += x * scale;
        sums[1][at] += y * scale;
        sums[2][at] += z * scale;
    }

    /** One channel of RGBA bytes, decoded. */
    private static float[] decoded(byte[] texels, int channel, float[] decode) {
        float[] values = new float[texels.length / 4];
        for (int texel = 0; texel < values.length; texel++) { values[texel] = decode[texels[texel * 4 + channel] & 255]; }
        return values;
    }

    /** Each texel's unit normal from a normal layer's RGB (or RG, Z rebuilt) bytes. */
    private static float[][] unitNormals(byte[] texels, int count, boolean packed) {
        float[][] normals = new float[3][count];
        for (int texel = 0; texel < count; texel++) {
            addUnitNormal(texels, texel, packed, normals, texel);
            for (float[] axis : normals) { axis[texel] *= 4; }
        }
        return normals;
    }

    /**
     * One array's next mip level: each texel the mean of the 2 by 2 texels it covers. Along an odd side each covers its
     * share of the texels (2.5 of 5), so every level keeps the mean of level 0.
     */
    private static float[] halved(float[] source, int width, int height) {
        int halfWidth = Math.max(1, width >> 1), halfHeight = Math.max(1, height >> 1);
        if (width % 2 != 0 || height % 2 != 0) {
            return resampled(resampled(source, width, height, halfWidth, true), halfWidth, height, halfHeight, false);
        }
        float[] half = new float[halfWidth * halfHeight];
        for (int y = 0; y < halfHeight; y++) {
            int row0 = Math.min(2 * y, height - 1) * width, row1 = Math.min(2 * y + 1, height - 1) * width;
            for (int x = 0; x < halfWidth; x++) {
                int x0 = Math.min(2 * x, width - 1), x1 = Math.min(2 * x + 1, width - 1);
                half[y * halfWidth + x] = .25f * (source[row0 + x0] + source[row0 + x1] + source[row1 + x0] + source[row1 + x1]);
            }
        }
        return half;
    }

    /** A box filter along one side, to {@code size} texels: each the area-weighted mean of the texels it covers. */
    private static float[] resampled(float[] source, int width, int height, int size, boolean across) {
        int length = across ? width : height, lines = across ? height : width;
        float[] target = new float[across ? size * height : width * size];
        double scale = (double) length / size;
        for (int line = 0; line < lines; line++) {
            for (int out = 0; out < size; out++) {
                double start = out * scale, end = start + scale, sum = 0;
                for (int in = (int) start; in < Math.min(length, (int) Math.ceil(end)); in++) {
                    float value = across ? source[line * width + in] : source[in * width + line];
                    sum += value * (Math.min(end, in + 1) - Math.max(start, in));
                }
                target[across ? line * size + out : out * width + line] = (float) (sum / scale);
            }
        }
        return target;
    }

    private static float[] lengths(float[][] normals) {
        float[] lengths = new float[normals[0].length];
        for (int texel = 0; texel < lengths.length; texel++) {
            lengths[texel] = (float) Math.sqrt(normals[0][texel] * normals[0][texel] + normals[1][texel] * normals[1][texel]
                  + normals[2][texel] * normals[2][texel]);
        }
        return lengths;
    }

    private static void encode(float[] means, byte[] level, int channel) {
        for (int texel = 0; texel < means.length; texel++) { level[texel * 4 + channel] = toByte(means[texel] * 255); }
    }

    /** Signed components, renormalised by {@code lengths} where given. */
    private static void encodeNormal(float[] components, float[] lengths, byte[] level, int channel) {
        for (int texel = 0; texel < components.length; texel++) {
            float component = components[texel];
            if (lengths != null) { component = lengths[texel] > 1e-6f ? component / lengths[texel] : 0; }
            level[texel * 4 + channel] = toByte(component * 127.5f + 127.5f);
        }
    }

    private static void encodeRoughness(float[] alpha2, float[] lengths, byte[] level, int channel) {
        for (int texel = 0; texel < alpha2.length; texel++) {
            float widened = Math.min(1, alpha2[texel] + spreadAlpha2(lengths[texel]));
            level[texel * 4 + channel] = toByte((float) Math.sqrt(Math.sqrt(widened)) * 255);
        }
    }

    private static byte toByte(float value) { return (byte) Math.round(Math.clamp(value, 0f, 255f)); }

    record Animation<T>(List<T> frames, float[] ends, float duration) {
        T at(float time) {
            return frames.get(index(time));
        }

        int index(float time) {
            float position = time % duration;
            for (int index = 0; index < ends.length; index++) {
                if (position < ends[index]) {
                    return index;
                }
            }
            return frames.size() - 1;
        }

        float blend(float time, int index) {
            float start = index == 0 ? 0 : ends[index - 1];
            return Math.clamp((time % duration - start) / (ends[index] - start), 0, 1);
        }
    }

    /**
     * The metres one repeat of a sculpted-terrain material covers: its catalogued repeat at its catalogued width, widened
     * with the texture ({@link #coverage}). Array-backed materials need it without uploading a second set of 2D textures.
     */
    float sculptTile(String name) {
        String material = sculptName(name);
        definition(material);
        float metres = catalog().loose(material).metres();
        if (Float.isNaN(metres)) { throw new IllegalArgumentException("A sculpted material needs its catalogued metres: " + name); }
        return metres * coverage(material);
    }

    private static File requireFile(File file) {
        if (!file.exists()) {
            throw new IllegalArgumentException("Missing required Enhanced terrain asset: "
                  + file.getPath().replace('\\', '/'));
        }
        return file;
    }

    /** Original rim lightness mask for drops up to two levels, without normalization or generated normals. */
    BoardScene.Pixels inclineMask() {
        if (incline == null) {
            incline = loadRimMask("terrain/classic/incline-dark");
        }
        return incline;
    }

    /** The coarser lightness mask of a drop above two levels, the board's own high-incline split. */
    BoardScene.Pixels highInclineMask() {
        if (highIncline == null) {
            highIncline = loadRimMask("terrain/classic/high-incline-dark");
        }
        return highIncline;
    }

    private BoardScene.Pixels loadRimMask(String asset) {
        try {
            return new BoardScene.Pixels(ImageIO.read(requireFile(definition(asset).albedo())));
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot load the cliff-top rim mask", error);
        }
    }

    /** A file of the Classic tileset, such as a liquid animation the board plays and the minimap shows. */
    static File tilesetFile(String path) {
        return new File(Configuration.dataDir(), "models/board/classic/" + path);
    }

    /** A themed water's pixel at {@code at}: the plain water's linear luminance in its {@link BoardLiquid.Tone}. */
    static void tone(float[] pixels, int at, BoardLiquid.Tone tone) {
        float luminance = .2126f * pixels[at] + .7152f * pixels[at + 1] + .0722f * pixels[at + 2];
        pixels[at] = Math.min(1, luminance * tone.red());
        pixels[at + 1] = Math.min(1, luminance * tone.green());
        pixels[at + 2] = Math.min(1, luminance * tone.blue());
    }

    static Animation<BoardScene.Pixels> readWater(File file) {
        return readAnimation(file, true);
    }

    /** Compose optimized GIF patches with their disposal and timing; foam retains its transparent coverage. */
    static Animation<BoardScene.Pixels> readAnimation(File file, boolean fillEdges) {
        ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
        try (ImageInputStream input = ImageIO.createImageInputStream(file)) {
            reader.setInput(input);
            var stream = reader.getStreamMetadata().getAsTree("javax_imageio_gif_stream_1.0");
            var screen = child(stream, "LogicalScreenDescriptor");
            int width = attribute(screen, "logicalScreenWidth"), height = attribute(screen, "logicalScreenHeight");
            BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int count = reader.getNumImages(true);
            List<BoardScene.Pixels> frames = new ArrayList<>();
            float[] ends = new float[count];
            float duration = 0;
            for (int index = 0; index < count; index++) {
                var metadata = reader.getImageMetadata(index).getAsTree("javax_imageio_gif_image_1.0");
                var control = child(metadata, "GraphicControlExtension");
                var descriptor = child(metadata, "ImageDescriptor");
                String disposal = control.getAttributes().getNamedItem("disposalMethod").getNodeValue();
                int left = attribute(descriptor, "imageLeftPosition"), top = attribute(descriptor, "imageTopPosition");
                BufferedImage patch = reader.read(index);
                BufferedImage previous = null;
                if (disposal.equals("restoreToPrevious")) {
                    previous = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                    previous.setData(canvas.getData());
                }
                Graphics2D graphics = canvas.createGraphics();
                try {
                    graphics.drawImage(patch, left, top, null);
                    frames.add(fillEdges ? waterFrame(canvas) : new BoardScene.Pixels(canvas));
                    if (disposal.equals("restoreToBackgroundColor")) {
                        graphics.setComposite(AlphaComposite.Clear);
                        graphics.fillRect(left, top, patch.getWidth(), patch.getHeight());
                    }
                } finally {
                    graphics.dispose();
                }
                if (previous != null) {
                    canvas = previous;
                }
                duration += Math.max(0.02f, attribute(control, "delayTime") / 100f);
                ends[index] = duration;
            }
            return new Animation<>(List.copyOf(frames), ends, duration);
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot decode board liquid animation " + file, exception);
        } finally {
            reader.dispose();
        }
    }

    /** The mesh defines the shoreline; repeating hex-shaped alpha would pinch a scrolling waterfall. */
    private static BoardScene.Pixels waterFrame(BufferedImage canvas) {
        BufferedImage frame = new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_ARGB);
        List<Integer> filledRows = new ArrayList<>();
        for (int y = 0; y < canvas.getHeight(); y++) {
            int left = 0, right = canvas.getWidth() - 1;
            while (left < right && (canvas.getRGB(left, y) >>> 24) == 0) {
                left++;
            }
            while (right > left && (canvas.getRGB(right, y) >>> 24) == 0) {
                right--;
            }
            if ((canvas.getRGB(left, y) >>> 24) == 0) { continue; }
            filledRows.add(y);
            int color = canvas.getRGB(left, y);
            for (int x = 0; x < canvas.getWidth(); x++) {
                int pixel = canvas.getRGB(Math.max(left, Math.min(right, x)), y);
                // Mars water dithers transparency inside the hex too; material opacity replaces that 2D mask.
                if ((pixel >>> 24) != 0) { color = pixel; }
                frame.setRGB(x, y, color);
            }
        }
        if (filledRows.isEmpty()) { throw new IllegalArgumentException("Empty liquid image"); }
        // Some themed GIFs also have a completely transparent row above or below the hex.
        for (int y = 0; y < canvas.getHeight(); y++) {
            if ((frame.getRGB(0, y) >>> 24) != 0) { continue; }
            int nearest = filledRows.getFirst();
            for (int row : filledRows) {
                if (Math.abs(row - y) < Math.abs(nearest - y)) { nearest = row; }
            }
            for (int x = 0; x < canvas.getWidth(); x++) { frame.setRGB(x, y, frame.getRGB(x, nearest)); }
        }
        return new BoardScene.Pixels(frame);
    }

    private static org.w3c.dom.Node child(org.w3c.dom.Node parent, String name) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeName().equals(name)) {
                return node;
            }
        }
        throw new IllegalArgumentException("Missing GIF metadata: " + name);
    }

    private static int attribute(org.w3c.dom.Node node, String name) {
        return Integer.parseInt(node.getAttributes().getNamedItem(name).getNodeValue());
    }
}
