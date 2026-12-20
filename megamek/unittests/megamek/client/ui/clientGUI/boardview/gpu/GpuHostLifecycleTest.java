/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.field;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import megamek.client.ui.clientGUI.ClientGUI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GpuHostLifecycleTest {
    @Test
    void failedDeviceStartupClosesOnceAndReportsTheOriginalFailure() throws Exception {
        var failure = new IllegalStateException("No matching device");
        var closed = new AtomicInteger();
        var result = new CompletableFuture<Throwable>();
        GpuHost.Scene scene = new GpuHost.Scene() {
            @Override public String title() { return "Test"; }
            @Override public void closeRequested() { GpuHost.end(this); }
            @Override public void ended(Throwable error) { result.complete(error); }
        };
        GpuHost.desktopRenderer = new GpuHost.DesktopRenderer() {
            @Override public void render(GpuHost.Root root) { throw failure; }
            @Override public void play(GpuBoardWindow game) { throw new AssertionError("Unexpected board"); }
            @Override public void close() {
                closed.incrementAndGet();
                throw new IllegalStateException("Simulated cleanup failure");
            }
        };
        GpuHost.show(scene);
        assertSame(failure, result.get(10, TimeUnit.SECONDS));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(1, closed.get());
        assertFalse(GpuHost.isOpen());
        assertFalse(GpuHost.isShowing(scene));
        assertNull(GpuHost.desktopRenderer);
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2 })
    void failedBoardLookupReleasesTheRendererAtPresentationOrOnRetry(int failingLookup) throws Exception {
        var gui = mock(ClientGUI.class);
        var failure = new IllegalStateException("Board state is unavailable");
        var attempts = new AtomicInteger();
        when(gui.getCurrentBoardState()).thenAnswer(call -> {
            if (attempts.incrementAndGet() == failingLookup) { throw failure; }
            return Optional.empty();
        });
        var board = GpuDialogFixture.present(gui, null, null);
        try (var owner = mockStatic(GpuNativeDialogOwner.class)) {
            var opening = board.startStandalone(42);
            assertNull(opening.get(5, TimeUnit.SECONDS));
            assertSame(failure, field(board, "startupFailure"));
            Timer timer = field(board, "startupTimer");
            assertFalse(timer.isRunning());
            assertEquals(failingLookup, attempts.get());
        } finally {
            SwingUtilities.invokeAndWait(() -> GpuBoardWindow.closeFor(gui));
            GpuDialogFixture.dismiss();
        }
    }

    @Test
    void screenshotReadsTopToBottomRgbaWithoutMovingTheMappedBuffer(@TempDir File directory) throws IOException {
        File shot = new File(directory, "probe.png");
        var pixels = ByteBuffer.allocateDirect(20);
        pixels.putInt(0).putInt(0xff0000ff).putInt(0x00ff0080).putInt(0x0000ff40).putInt(0x12345600);
        pixels.position(4).order(ByteOrder.LITTLE_ENDIAN);
        GpuHost.savePixels(shot, 2, 2, pixels);
        var image = ImageIO.read(shot);
        assertEquals(0xffff0000, image.getRGB(0, 0));
        assertEquals(0xff00ff00, image.getRGB(1, 0));
        assertEquals(0xff0000ff, image.getRGB(0, 1));
        assertEquals(0xff123456, image.getRGB(1, 1));
        assertEquals(4, pixels.position());
        assertEquals(ByteOrder.LITTLE_ENDIAN, pixels.order());
    }
}
