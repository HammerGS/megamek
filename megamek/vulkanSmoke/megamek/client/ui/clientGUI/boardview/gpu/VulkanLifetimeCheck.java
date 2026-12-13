/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.util.function.Supplier;
import java.util.zip.CRC32C;

import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanDevice;

/** Repeatedly install, draw and drop a real board on the same device and target, including the final teardown. */
final class VulkanLifetimeCheck {
    private VulkanDevice.MemoryUsage empty;
    private long checksum;
    private int completed;
    private boolean load;

    static void verify(String filter, BoardCamera camera, Supplier<VulkanScene.Revision> prepare, int cycles)
          throws IOException {
        var check = new VulkanLifetimeCheck();
        VulkanBoardSession.run(filter, null, camera, () -> check.load ? prepare.get() : null, false,
              Boolean.getBoolean("explicitOffsets"), false, view -> {
                  if (view.board() != null) {
                      check.draw(view);
                      check.load = false;
                      return true;
                  }
                  check.retired(view.gpu());
                  check.load = true;
                  return check.completed < cycles;
              });
    }

    private void draw(VulkanBoardSession view) {
        var target = view.target();
        var usage = view.gpu().memoryUsage();
        int bytes = Math.multiplyExact(12, Math.multiplyExact(target.width(), target.height()));
        try (var readback = new VulkanBuffer(view.gpu(), bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var frame = VulkanBoardPreview.render(view.board(), target, view.commands(), readback, 0);
            var hash = new CRC32C();
            hash.update(frame.duplicate());
            long value = hash.getValue();
            if (completed == 0) { checksum = value; }
            if (checksum != value) { throw new AssertionError("Colour, ID or depth changed after reload " + completed); }
        }
        System.out.printf("Installed %d: %s, peak including readback %d bytes, frame %08x, refracted %d pixels%n",
              ++completed, usage, view.gpu().peakAllocationBytes(), checksum, view.board().snapshotPixels());
    }

    private void retired(VulkanDevice gpu) throws IOException {
        var remaining = gpu.memoryUsage();
        if (empty == null) { empty = remaining; }
        // Diagnostic only. JVM collection is advisory, so report heap and direct memory separately from Vulkan.
        var direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
              .filter(pool -> pool.getName().equals("direct")).findFirst().orElseThrow();
        long before = direct.getMemoryUsed();
        System.gc();
        // The reference handler releases direct buffers asynchronously.
        try {
            Thread.sleep(100);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted during memory sampling");
        }
        var runtime = Runtime.getRuntime();
        System.out.printf("Retired %d: %s, Java heap %d, direct buffers %d -> %d bytes%n",
              completed, remaining, runtime.totalMemory() - runtime.freeMemory(), before, direct.getMemoryUsed());
        if (!remaining.equals(empty)) {
            throw new AssertionError("Retained " + (remaining.bytes() - empty.bytes()) + " Vulkan bytes after board close");
        }
    }
}
