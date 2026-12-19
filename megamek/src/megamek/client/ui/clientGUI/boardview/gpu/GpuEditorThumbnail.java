/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.ScreenUtils;
import megamek.client.ui.clientGUI.boardview.BoardArtwork;
import megamek.client.ui.clientGUI.boardview.gpu.GpuEditorTerrainPreviews.Sample;
import megamek.common.Configuration;
import megamek.common.board.BoardEditorBlueprint;
import megamek.logging.MMLogger;

/**
 * A palette card that shows a model: the entry's {@code id} and the {@code asset} drawn.
 * <p>
 * A card the editor draws (a model's, a sample board's) has a picture by its id ({@link #picture}): the shipped one, else
 * the one the editor kept in the user's folder when it first drew the card ({@link #cache}). The editor draws a card only
 * while it has neither ({@link GpuBoardEditor}).
 * <p>
 * {@link #bake} draws the shipped pictures again, exactly as the editor draws a card without one: every model card, and
 * the sample cards of the default theme. Nothing notices a model or a surface that changed after its picture was drawn:
 * run it (Gradle {@code bakeEditorThumbnails}) after changing what the palette shows, or the palette keeps the old
 * picture. Reload assets forgets the kept ones ({@link #clearCache}).
 */
record GpuEditorThumbnail(String id, String asset) {
    private static final MMLogger LOGGER = MMLogger.create(GpuEditorThumbnail.class);
    /** A change of at most this many levels in every channel of every pixel is a redraw of the same picture. */
    private static final int SAME = 2;

    /** An object's card, unless it has a picture of its own or is a decal. */
    static GpuEditorThumbnail of(BoardEditorBlueprint.Asset asset) {
        return asset.thumbnail().isEmpty() && asset.kind().equals("prop")
              ? new GpuEditorThumbnail(asset.id(), asset.id()) : null;
    }

    /** A design's card, unless it has a picture of its own or shows a sample board (a design without a model, a generated building). */
    static GpuEditorThumbnail of(BoardEditorBlueprint.Variant variant) {
        return variant.thumbnail().isEmpty() && !variant.asset().isEmpty() && !BoardMultiHexBuilding.supports(variant.asset())
              ? new GpuEditorThumbnail(variant.id(), variant.asset()) : null;
    }

    /** A category tile's id. */
    static String category(String id) { return "category/" + id; }

    /**
     * A sample card's id: a theme's card (no {@code component}), else the component in that theme in its default
     * {@code look} (""), a design (a variant id), a preset ("preset:id") or a field's choice.
     */
    static String sample(String theme, String component, String look) {
        return "sample/" + (theme.isEmpty() ? "grass" : theme) + (component.isEmpty() ? "" : "/" + component)
              + (look.isEmpty() ? "" : "/" + look);
    }

    /** The picture of the card named: the shipped one, else the one kept at its first draw; null while it has neither. */
    static File picture(String id) {
        File shipped = file(shipped(), id);
        if (shipped.isFile()) { return shipped; }
        File kept = file(cache(), id);
        return kept.isFile() ? kept : null;
    }

    /** Keeps the picture the editor drew for the card named, for the next time the card shows. */
    static void cache(String id, FrameBuffer drawn) {
        int width = drawn.getWidth(), height = drawn.getHeight();
        try {
            drawn.bind();
            byte[] rgba;
            try { rgba = ScreenUtils.getFrameBufferPixels(0, 0, width, height, true); }
            finally { FrameBuffer.unbind(); }
            cache(id, rgba, width, height);
        } catch (RuntimeException failure) { LOGGER.warn(failure, "No kept editor picture of {}", id); }
    }

    private static volatile int generation;

    /** A queued save from before Reload must never recreate a stale card. */
    static Runnable save(String id, byte[] rgba, int width, int height) {
        int drawn = generation;
        return () -> {
            synchronized (GpuEditorThumbnail.class) {
                if (drawn == generation) { cache(id, rgba, width, height); }
            }
        };
    }

    /** Vulkan readbacks already run top to bottom. Publish only complete PNGs to the palette. */
    private static void cache(String id, byte[] rgba, int width, int height) {
        try {
            write(file(cache(), id), rgba, width, height);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn(failure, "No kept editor picture of {}", id);
        }
    }

    /** Forgets the kept pictures: what they show may have changed. */
    static synchronized void clearCache() {
        generation++;
        removeOthers(cache(), cache(), List.of());
    }

    static File shipped() { return new File(Configuration.dataDir(), "board-editor/thumbnails"); }

    private static File cache() { return new File(Configuration.configDir(), "board-editor-thumbnails"); }

    /** An id's file: its path below the folder, any character a theme or a value brings and a path cannot hold replaced. */
    private static File file(File folder, String id) { return new File(folder, id.replaceAll("[^\\w/ -]", "_") + ".png"); }

    /**
     * Writes the shipped pictures into the folder named (the data folder's, if none), and removes those of no card: the
     * model cards, the category tiles, the themes' cards and the default theme's presets, designs and default looks.
     */
    static void bake(GpuEditorPreviews renderer, File folder) throws IOException, InterruptedException {
        record Drawing(int width, int height, int scale, Supplier<Future<byte[]>> request) { }
        var cards = new LinkedHashMap<File, Drawing>();
        var blueprint = BoardEditorBlueprint.get();
        Stream.concat(blueprint.assets().stream().map(GpuEditorThumbnail::of),
              blueprint.variants().stream().map(GpuEditorThumbnail::of)).filter(Objects::nonNull)
              .forEach(card -> cards.put(file(folder, card.id),
                    new Drawing(GpuEditorModelPreviews.CARD_WIDTH, GpuEditorModelPreviews.CARD_HEIGHT,
                          GpuEditorModelPreviews.SCALE, () -> renderer.model(card.asset, GpuEditorModelPreviews.STRAIGHT, 0, false))));
        BiConsumer<String, Sample> terrain = (id, sample) -> cards.put(file(folder, id),
              new Drawing(GpuEditorTerrainPreviews.WIDTH, GpuEditorTerrainPreviews.HEIGHT, 1,
                    () -> sample.render(renderer)));
        blueprint.categories().forEach(entry -> terrain.accept(category(entry.id()), Sample.category(entry)));
        Stream.of(List.of("grass"), BoardArtwork.themes(), blueprint.specialThemes()).flatMap(List::stream).distinct()
              .forEach(theme -> terrain.accept(sample(theme, "", ""), new Sample(theme, "", "")));
        for (var component : blueprint.components()) {
            String id = component.id();
            Consumer<String> look = name -> terrain.accept(sample("", id, name), new Sample("", id, name));
            component.presets().forEach(preset -> look.accept("preset:" + preset.id()));
            var designs = blueprint.variants(id);
            if (!designs.isEmpty()) { look.accept(""); }
            designs.stream().filter(design -> design.thumbnail().isEmpty() && of(design) == null)
                  .forEach(design -> look.accept(design.id()));
        }

        // The worker reuses one attachment set. Retire each card before requesting another.
        int written = 0, missing = 0;
        for (var entry : cards.entrySet()) {
            var card = entry.getValue();
            try {
                // Live model cards render at double resolution. Keep the shipped palette at its native dimensions.
                var pixels = card.request.get();
                var image = new MaterialPixels(card.width * card.scale, card.height * card.scale, pixels.get());
                var rgba = GpuLinearImage.resize(image, card.width, card.height, true, true);
                if (write(entry.getKey(), rgba, card.width, card.height)) { written++; }
            } catch (ExecutionException | IOException | RuntimeException failure) {
                missing++;
                LOGGER.warn(failure, "No picture of {}", entry.getKey());
            }
        }
        int removed = removeOthers(folder, folder, cards.keySet());
        System.out.println(cards.size() + " cards in " + folder + ": " + written + " written, " + removed + " removed, "
              + missing + " without a picture");
        if (missing != 0) { throw new IOException("Missing " + missing + " editor pictures"); }
    }

    /** Publish a complete, upright RGBA card only when its pixels changed. */
    static boolean write(File file, byte[] rgba, int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        ByteBuffer.wrap(rgba).asIntBuffer().get(pixels);
        for (int i = 0; i < pixels.length; i++) { pixels[i] = Integer.rotateRight(pixels[i], 8); }
        if (file.isFile() && same(file, pixels, width, height)) { return false; }
        var folder = Files.createDirectories(file.toPath().getParent());
        var temporary = Files.createTempFile(folder, "card-", ".tmp");
        try {
            if (!ImageIO.write(image, "png", temporary.toFile())) { throw new IOException("No PNG writer"); }
            Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
        return true;
    }

    private static boolean same(File file, int[] pixels, int width, int height) throws IOException {
        var stored = ImageIO.read(file);
        if (stored == null || stored.getWidth() != width || stored.getHeight() != height) { return false; }
        int[] before = stored.getRGB(0, 0, width, height, null, 0, width);
        for (int i = 0; i < pixels.length; i++) {
            for (int shift = 0; shift < 32; shift += 8) {
                if (Math.abs((pixels[i] >>> shift & 255) - (before[i] >>> shift & 255)) > SAME) { return false; }
            }
        }
        return true;
    }

    /** Removes the pictures under {@code folder} that are none of {@code kept}, and the folders this empties; their number. */
    private static int removeOthers(File root, File folder, Collection<File> kept) {
        int removed = 0;
        File[] files = folder.listFiles();
        if (files == null) { return 0; }
        for (File file : files) {
            if (file.isDirectory()) { removed += removeOthers(root, file, kept); }
            else if (file.getName().endsWith(".png") && !kept.contains(file) && file.delete()) { removed++; }
        }
        if (!folder.equals(root) && folder.list().length == 0) { folder.delete(); }
        return removed;
    }
}
