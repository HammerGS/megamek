/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
