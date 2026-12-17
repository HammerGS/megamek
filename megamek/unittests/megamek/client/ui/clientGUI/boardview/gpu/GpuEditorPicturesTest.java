/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

import megamek.client.ui.gdx.UiPixels;
import megamek.client.ui.widgets.Texture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GpuEditorPicturesTest {
    @TempDir
    Path folder;

    private final List<int[]> made = new ArrayList<>();
    private int disposed;

    @BeforeEach
    void install() {
        UiPixels.maker((width, height, format, pixels, levels, anisotropy, kept) -> {
            made.add(new int[] { width, height, pixels.getInt(pixels.position()), levels });
            return new UiPixels.Page() {
                @Override public int getWidth() { return width; }
                @Override public int getHeight() { return height; }
                @Override public Filter getFilter() { return Filter.LINEAR; }
                @Override public void setFilter(Filter filter) { }
                @Override public void changed(int top, int rows) { }
                @Override public void dispose() { disposed++; }
            };
        });
    }

    @AfterEach
    void restore() { UiPixels.maker(null); }

    /** Waits for the reader as the editor's frames would. */
    private static void arrive(GpuEditorPictures pictures, String file) throws InterruptedException {
        for (int frame = 0; frame < 2000 && pictures.contains(file) && pictures.get(file) == null; frame++) {
            pictures.update(2);
            Thread.sleep(1);
        }
    }

    @Test
    void aPictureArrivesAsAnUnscaledPageAndLeavesWithItsTexture() throws Exception {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0x4080C0);
        String file = folder.resolve("card.png").toString();
        ImageIO.write(image, "png", Path.of(file).toFile());
        List<String> failures = new ArrayList<>();
        var pictures = new GpuEditorPictures((name, failure) -> failures.add(name));
        try {
            assertFalse(pictures.contains(file));
            pictures.load(file);
            assertTrue(pictures.contains(file));
            arrive(pictures, file);
            Texture picture = pictures.get(file);
            assertNotNull(picture);
            assertEquals(List.of(file), pictures.arrived());
            // An opaque picture gains full alpha; a card is drawn near its own size, without smaller copies.
            assertEquals(1, made.size());
            assertEquals(3, made.getFirst()[0]);
            assertEquals(2, made.getFirst()[1]);
            assertEquals(0x4080C0FF, made.getFirst()[2]);
            assertEquals(0, made.getFirst()[3]);
            pictures.unload(file);
            assertNull(pictures.get(file));
            assertEquals(1, disposed);
            assertTrue(failures.isEmpty());
        } finally {
            pictures.dispose();
        }
    }

    @Test
    void aFileThatCannotBeReadIsReportedAndMayBeAskedForAgain() throws Exception {
        String file = folder.resolve("missing.png").toString();
        List<String> failures = new ArrayList<>();
        var pictures = new GpuEditorPictures((name, failure) -> failures.add(name));
        try {
            pictures.load(file);
            arrive(pictures, file);
            assertEquals(List.of(file), failures);
            assertFalse(pictures.contains(file));
            assertTrue(made.isEmpty());
        } finally {
            pictures.dispose();
        }
    }
}
