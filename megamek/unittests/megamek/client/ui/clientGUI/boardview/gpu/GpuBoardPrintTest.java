/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;

import megamek.common.board.Board;
import megamek.common.planetaryConditions.Atmosphere;
import megamek.common.planetaryConditions.AtmosphericTaint;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GpuBoardPrintTest {
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void threeBandsKeepTheirColoursAndCropToThePage(boolean space, @TempDir Path folder) throws Exception {
        var scene = BoardScenes.scene(Board.createEmptyBoard(1, 8));
        Path file = folder.resolve("board.jpg");
        var done = new CompletableFuture<Void>();
        var request = new GpuBoardPrint.Request(scene, file, () -> done.complete(null), done::completeExceptionally);
        var print = new GpuBoardPrint(request, BoardAtmosphere.DEFAULTS);
        int side = GpuBoardPrint.TILE_SIZE;
        int plane = side * side * 4;
        var pixels = ByteBuffer.allocate(2 * plane);
        int[] colours = { 0xff0000ff, 0x00ff0080, 0x0000ffff };
        try {
            print.render(() -> {
                int colour = colours[print.tile()[1] / side];
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < GpuBoardPrint.HEX_WIDTH_PIXELS; x++) {
                        int offset = (y * side + x) * 4;
                        pixels.putInt(offset, colour);
                        pixels.putInt(plane + offset, x < 120 ? 0 : 1);
                    }
                }
                return pixels;
            }, space);
        } finally {
            print.dispose();
        }
        assertTrue(done.isDone() && !done.isCompletedExceptionally());
        var page = ImageIO.read(file.toFile());
        assertEquals(300, page.getWidth());
        assertEquals(2210, page.getHeight());
        closeTo(space ? 0xff0000 : 0xffffff, page.getRGB(80, 130));
        closeTo(0xff0000, page.getRGB(150, 130));
        closeTo(0x7fff7f, page.getRGB(150, side + 130));
        closeTo(0x0000ff, page.getRGB(150, 2 * side + 100));
    }

    private static void closeTo(int expected, int actual) {
        for (int shift = 0; shift < 24; shift += 8) {
            assertEquals((expected >>> shift) & 255, (actual >>> shift) & 255, 3, "JPEG colour channel");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void cancellationKeepsNoPartialFile(boolean beforeFirstTile, @TempDir Path folder) throws Exception {
        Path file = folder.resolve("cancelled.jpg");
        var result = new CompletableFuture<Exception>();
        var scene = BoardScenes.scene(Board.createEmptyBoard(1, 8));
        var request = new GpuBoardPrint.Request(scene, file, () -> result.complete(null), result::complete);
        var print = new GpuBoardPrint(request, BoardAtmosphere.DEFAULTS);
        if (beforeFirstTile) { print.cancel(); }
        try {
            print.render(() -> {
                assertFalse(print.cancelled());
                print.cancel();
                return ByteBuffer.allocate(GpuBoardPrint.TILE_SIZE * GpuBoardPrint.TILE_SIZE * 4);
            }, true);
        } finally {
            print.dispose();
        }
        assertTrue(result.getNow(null) instanceof CancellationException);
        assertFalse(Files.exists(file));
    }


    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void printPreservesTheChosenLightingWithoutWeather(boolean moonlight) {
        var weather = new BoardAtmosphere.Effects(.9f, .8f, .7f, .6f, .5f, .4f, 135);
        var original = new BoardAtmosphere.Settings(22.5f, .9f, .8f, 4, .7f, -1.25f, weather,
              Atmosphere.VERY_HIGH, 40, moonlight, AtmosphericTaint.TOXIC_CAUSTIC, 1.7f);

        var printable = GpuBoardPrint.lightingOnly(original);

        assertEquals(22.5f, printable.hour());
        assertEquals(-1.25f, printable.exposure());
        assertEquals(moonlight, printable.moonlight());
        assertEquals(1.7f, printable.gravity(), "Printing preserves the terrain's gravity-dependent presentation");
        assertEquals(0, printable.clouds());
        assertEquals(0, printable.fog());
        assertEquals(0, printable.haze());
        assertEquals(BoardAtmosphere.Effects.NONE, printable.effects(), "Rain, snow, hail, sand, lightning and wind are excluded");
        assertFalse(printable.effects().hasParticles());
        assertEquals(0, BoardAtmosphere.wetness(printable), "Weather cannot add rain sheen to the printed terrain");
        assertEquals(Atmosphere.STANDARD, printable.pressure());
        assertEquals(AtmosphericTaint.BREATHABLE, printable.taint(), "Atmospheric tint is excluded from a printed board");
        assertEquals(weather, original.effects());
        assertTrue(original.clouds() > 0 && original.fog() > 0 && original.haze() > 0,
              "The source atmosphere is unchanged");
    }
}
