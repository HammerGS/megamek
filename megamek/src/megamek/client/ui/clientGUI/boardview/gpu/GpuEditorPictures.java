/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.widgets.Texture;

/** The editor's picture files as HUD textures: read off the GPU thread, uploaded within a frame's budget. */
final class GpuEditorPictures {
    private final ExecutorService reader = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Editor pictures");
        thread.setDaemon(true);
        return thread;
    });
    /** In the order asked for, which is also the order the one reader finishes them in. */
    private final Map<String, Future<MaterialPixels>> reading = new LinkedHashMap<>();
    private final Map<String, Texture> pictures = new HashMap<>();
    private final BiConsumer<String, Exception> failed;

    /** {@code failed} hears of a file that could not be read. The file may be asked for again. */
    GpuEditorPictures(BiConsumer<String, Exception> failed) {
        this.failed = failed;
    }

    /** Whether the file's picture has arrived or is on its way. */
    boolean contains(String file) {
        return pictures.containsKey(file) || reading.containsKey(file);
    }

    void load(String file) {
        reading.put(file, reader.submit(() -> file.startsWith("decal/") ? DecalInk.read(file)
              : MaterialPixels.decode(Files.readAllBytes(Path.of(file)), 0)));
    }

    /** The file's picture, or {@code null} until it has arrived. */
    Texture get(String file) {
        return pictures.get(file);
    }

    /** The files whose pictures have arrived. */
    List<String> arrived() {
        return List.copyOf(pictures.keySet());
    }

    void unload(String file) {
        Texture picture = pictures.remove(file);
        if (picture != null) { picture.dispose(); }
    }

    /** Uploads pictures that have been read until {@code millis} have passed. It never waits for the reader. */
    void update(int millis) {
        long end = System.nanoTime() + millis * 1_000_000L;
        var next = reading.entrySet().iterator();
        while (next.hasNext()) {
            var entry = next.next();
            if (!entry.getValue().isDone()) { return; }
            next.remove();
            try {
                MaterialPixels image = entry.getValue().get();
                pictures.put(entry.getKey(), UiPixels.rgba(image.width(), image.height(), GpuTextures.rgba(image),
                      Texture.Filter.LINEAR));
            } catch (ExecutionException failure) {
                failed.accept(entry.getKey(), failure);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return;
            }
            if (System.nanoTime() >= end) { return; }
        }
    }

    void clear() {
        reading.values().forEach(read -> read.cancel(false));
        reading.clear();
        pictures.values().forEach(Texture::dispose);
        pictures.clear();
    }

    void dispose() {
        clear();
        reader.shutdownNow();
    }
}
