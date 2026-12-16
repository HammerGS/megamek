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
import org.megamek.render.vulkan.VulkanOcclusion;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanTarget;

/** Repeatedly install, draw and drop a real board on the same device and target, including the final teardown. */
final class VulkanLifetimeCheck {
    private VulkanDevice.MemoryUsage empty;
    private VulkanShadow near;
    private VulkanOcclusion ambient;
    private long checksum, colorDepth;
    private int completed;
    private boolean load, expectOcclusion;

    static void verify(String filter, BoardCamera camera, Supplier<VulkanScene.Revision> prepare, int cycles)
          throws IOException {
        var reference = measure(filter, camera, prepare, VulkanTarget.Mode.READBACK, cycles);
        var display = measure(filter, camera, prepare, VulkanTarget.Mode.DISPLAY, 1);
        if (reference.colorDepth != display.colorDepth) {
            throw new AssertionError("Display and readback colour or depth differ");
        }
        System.out.printf("Matching display colour and depth, %d fewer target bytes%n",
              reference.empty.imageBytes() - display.empty.imageBytes());
    }

    private static VulkanLifetimeCheck measure(String filter, BoardCamera camera, Supplier<VulkanScene.Revision> prepare,
          VulkanTarget.Mode mode, int cycles) throws IOException {
        var check = new VulkanLifetimeCheck();
        VulkanBoardSession.run(filter, null, mode, camera, ignored -> check.prepare(prepare), false,
              Boolean.getBoolean("explicitOffsets"), null, view -> {
                  if (view.board() != null) {
                      check.draw(view);
                      // Exercise a direct terrain replacement first, then fully retire each board.
                      check.load = check.completed == 1 && cycles > 1;
                      return true;
                  }
                  if (view.filters().shadows().near != null) { throw new AssertionError("Retained a near map"); }
                  check.near = null;
                  check.retired(view.gpu());
                  check.load = true;
                  return check.completed < cycles;
              });
        return check;
    }

    private VulkanScene.Revision prepare(Supplier<VulkanScene.Revision> prepare) {
        if (!load) { return null; }
        var revision = prepare.get();
        expectOcclusion = revision.meshDraws() > 0 && !BoardBackdrop.hasSpaceTiles(revision.picking().scene());
        return revision;
    }

    private void draw(VulkanBoardSession view) {
        var shadows = view.filters().shadows();
        if (shadows.near == null || near != null && shadows.near != near) {
            throw new AssertionError("Near map absent or recreated on terrain replacement");
        }
        near = shadows.near;
        if (expectOcclusion) {
            view.board().switches(view.board().switches().with(BoardSwitch.AMBIENT_OCCLUSION, true));
            if (shadows.ambient == null || ambient != null && shadows.ambient != ambient) {
                throw new AssertionError("Occlusion kernels absent before recording or recreated");
            }
            ambient = shadows.ambient;
        }
        var target = view.target();
        var usage = view.gpu().memoryUsage();
        int bytes = target.readbackBytes();
        try (var readback = new VulkanBuffer(view.gpu(), bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var frame = VulkanBoardPreview.render(view.board(), target, view.commands(), readback, 0);
            var hash = new CRC32C();
            hash.update(frame.duplicate());
            long value = hash.getValue();
            if (completed == 0) {
                checksum = value;
                int plane = target.width() * target.height() * Integer.BYTES;
                hash.reset();
                hash.update(frame.slice(0, plane));
                hash.update(frame.slice(bytes - plane, plane));
                colorDepth = hash.getValue();
            }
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
