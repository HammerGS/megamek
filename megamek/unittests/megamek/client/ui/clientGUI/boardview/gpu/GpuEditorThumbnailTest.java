/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import megamek.common.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GpuEditorThumbnailTest {
    @TempDir
    Path folder;

    @Test
    void rgbaRowsKeepOrientationAndAlphaIncludingTransparentColours() throws Exception {
        var file = folder.resolve("category/model.png").toFile();
        byte[] rgba = { -1, 0, 0, -1, 0, -1, 0, -128, 0, 0, -1, 0, 11, 22, 33, 44 };
        assertTrue(GpuEditorThumbnail.write(file, rgba, 2, 2));
        var image = ImageIO.read(file);
        assertArrayEquals(new int[] { 0xffff0000, 0x8000ff00, 0x000000ff, 0x2c0b1621 },
              image.getRGB(0, 0, 2, 2, null, 0, 2));
        var original = Files.readAllBytes(file.toPath());
        rgba[0] -= 2;
        rgba[7] += 2;
        assertFalse(GpuEditorThumbnail.write(file, rgba, 2, 2));
        assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        rgba[7]++;
        assertTrue(GpuEditorThumbnail.write(file, rgba, 2, 2));
        assertEquals(0x8300ff00, ImageIO.read(file).getRGB(1, 0));
        assertTrue(GpuEditorThumbnail.write(file, rgba, 1, 4));
        assertEquals(4, ImageIO.read(file).getHeight());
    }

    @Test
    void shippedCardWinsAndOldWorkerCannotRecreateAClearedCard() throws Exception {
        var data = Configuration.dataDir();
        var config = Configuration.configDir();
        try {
            Configuration.setDataDir(folder.resolve("data").toFile());
            Configuration.setConfigDir(folder.resolve("config").toFile());
            String id = GpuEditorThumbnail.category("test");
            byte[] rgba = { -1, 0, 0, -1 };
            var save = GpuEditorThumbnail.save(id, rgba, 1, 1);
            save.run();
            var cached = GpuEditorThumbnail.picture(id);
            assertTrue(cached.isFile());
            var shipped = folder.resolve("data/board-editor/thumbnails/category/test.png").toFile();
            GpuEditorThumbnail.write(shipped, rgba, 1, 1);
            assertEquals(shipped, GpuEditorThumbnail.picture(id));
            GpuEditorThumbnail.clearCache();
            save.run();
            assertFalse(cached.exists());
            assertEquals(shipped, GpuEditorThumbnail.picture(id));
        } finally {
            Configuration.setDataDir(data);
            Configuration.setConfigDir(config);
        }
    }
}
