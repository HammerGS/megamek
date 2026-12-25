/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;
import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import java.util.zip.CRC32C;
import javax.swing.SwingUtilities;

import megamek.client.ui.widgets.Image;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.Light;
import megamek.common.planetaryConditions.PlanetaryConditions;
import megamek.common.planetaryConditions.Weather;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanOcclusion;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanTarget;

/**
 * Repeatedly install, draw and drop a real board on the same device and target, including the final teardown, then
 * inspect boards in lobby insets.
 */
final class VulkanLifetimeCheck {
    private VulkanDevice.MemoryUsage empty;
    private VulkanShadow wide, near;
    private VulkanBoardRenderer.Time time;
    private VulkanOcclusion ambient;
    private long checksum, colorDepth;
    private int completed;
    private boolean load, expectOcclusion;

    static void verify(String filter, BoardCamera camera, Supplier<VulkanScene.Revision> prepare, int cycles)
          throws Exception {
        var reference = measure(filter, camera, prepare, VulkanTarget.Mode.READBACK, cycles);
        var display = measure(filter, camera, prepare, VulkanTarget.Mode.DISPLAY, 1);
        if (reference.colorDepth != display.colorDepth) {
            throw new AssertionError("Display and readback colour or depth differ");
        }
        System.out.printf("Matching display colour and depth, %d fewer target bytes%n",
              reference.empty.imageBytes() - display.empty.imageBytes());
        lobby(filter);
    }

    /**
     * The lobby inspects one board after another, each in an inset with its own session on the desktop's device. The
     * second board has the first one's size and raises one hex: its inset must draw and pick that hex at its own
     * height, and no inspection may leave an allocation behind.
     */
    private static void lobby(String filter) throws Exception {
        var raised = new Coords(2, 2);
        try (var gpu = VulkanDevice.open(filter); var cache = new VulkanPipelineCache(gpu, Path.of("cache"))) {
            for (int level : new int[] { 0, 3 }) {
                var board = Board.createEmptyBoard(6, 5);
                board.getHex(raised).setLevel(level);
                record Inspection(BoardSource.Frame frame, BoardSource.UiPreferences preferences,
                      BoardSource.Frame dusk) { }
                var capture = new FutureTask<>(() -> {
                    var conditions = new PlanetaryConditions();
                    conditions.setLight(Light.DUSK_DAWN);
                    conditions.setWeather(Weather.HEAVY_RAIN);
                    try (var source = new GpuMapSource(GpuBoardWindow.previewGame(board, new PlanetaryConditions()),
                          null, null);
                          var later = new GpuMapSource(GpuBoardWindow.previewGame(board, conditions), null, null)) {
                        return new Inspection(source.takeFrame(), source.uiPreferences(), later.takeFrame());
                    }
                });
                SwingUtilities.invokeAndWait(capture);
                var frame = capture.get().frame();
                var dusk = capture.get().dusk();
                var saved = capture.get().preferences();
                if (frame.scene().tile(raised).elevation() != level) { throw new AssertionError("Unexpected board"); }
                var display = saved.display();
                // Only the desktop's swapchain can wait out a rescaled inset. Keep it at full resolution.
                var preferences = new BoardSource.UiPreferences(saved.scale(), saved.reportKeywords(),
                      saved.reportFilterKeywords(), saved.minimapEnabled(), saved.contactsEnabled(),
                      saved.conditionsVisible(), saved.turnDetails(), saved.binds(), saved.graphics(), saved.overlays(),
                      saved.movementColors(), saved.nameplates(), new BoardDisplaySettings(display.switches(), 1,
                      display.antiAliasing(), display.normalMaps(), display.depthCues(), display.vignette()));
                var camera = new BoardCamera();
                camera.resize(WIDTH, HEIGHT);
                camera.reset(frame.scene());
                var inset = new VulkanLobbyPreview(camera, frame, preferences, null);
                VulkanBoardSession.run(gpu, cache, null, VulkanTarget.Mode.READBACK, camera, ignored -> inset.install(),
                      false, false, null, view -> {
                          inset.attach(view);
                          if (!inset.update(frame, preferences, 1, 0, null, Float.NaN, null, new Image())) {
                              throw new AssertionError("Attached inset did not update");
                          }
                          var target = view.target();
                          try (var readback = new VulkanBuffer(gpu, target.readbackBytes(),
                                VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                              if (level == 0) { shadowZoom(view, camera, readback); }
                              var cmd = view.commands().begin();
                              view.accept(cmd, target);
                              target.copyTo(cmd, readback.handle(), 0);
                              VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                    VK_ACCESS_TRANSFER_WRITE_BIT);
                              view.commands().submit();
                              view.commands().await();
                              var at = BoardGeometry.center(raised, level);
                              var point = at.cpy().prj(new Matrix4(view.board().projection()));
                              int x = (int) ((1 + point.x) * WIDTH / 2), y = (int) ((1 - point.y) * HEIGHT / 2);
                              int id = readback.mapped().getInt(4 * (WIDTH * HEIGHT + y * WIDTH + x));
                              var pick = inset.pick(x, y);
                              if (id != VulkanScene.id(view.board().scene(), raised) || pick == null
                                    || !raised.equals(pick.coords())
                                    || Math.abs(pick.height() - at.z) > BoardGeometry.level() / 2) {
                                  throw new AssertionError("Level " + level + " inset drew " + id + ", picked " + pick);
                              }
                          }
                          // New conditions reach the open inset's renderer without reloading its board.
                          var renderer = view.board();
                          inset.update(dusk, preferences, 1, 0, null, Float.NaN, null, new Image());
                          if (view.board() != renderer || !view.board().atmosphere().equals(dusk.scenarioAtmosphere())
                                || dusk.scenarioAtmosphere().equals(frame.scenarioAtmosphere())) {
                              throw new AssertionError("The inset kept its first conditions");
                          }
                          return false;
                      });
                inset.dispose();
                if (gpu.memoryUsage().count() != 0) {
                    throw new AssertionError("Inspection left allocations: " + gpu.memoryUsage());
                }
            }
        }
        System.out.println("Verified two same-size lobby insets drawing and picking their own terrain, following new"
              + " conditions and leaving no allocation");
    }

    /** Exercise both sides of the crop threshold regardless of viewport size and the high-shadow setting. */
    private static void shadowZoom(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback) {
        var shadows = view.filters().shadows();
        float original = camera.camera.zoom;
        float fit = view.board().camera().lightSpan() / (shadows.wide.size() * ShadowGrid.NEAR_PIXELS);
        camera.camera.zoom = 2 * fit;
        camera.update();
        VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        if (shadows.near != null) { throw new AssertionError("Wide view allocated a near shadow map"); }
        camera.camera.zoom = .5f * fit;
        camera.update();
        VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        var crop = shadows.near;
        if (crop == null || crop == shadows.wide) { throw new AssertionError("Missing close-up shadow map"); }
        camera.camera.zoom = 2 * fit;
        camera.update();
        VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        if (shadows.near != crop) { throw new AssertionError("Discarded the near map on zoom out"); }
        camera.camera.zoom = original;
        camera.update();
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
                  var shadows = view.filters().shadows();
                  if (shadows.near != null || shadows.wide != null) { throw new AssertionError("Retained a shadow map"); }
                  check.wide = check.near = null;
                  check.time = null;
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
        if (time != null) { view.board().resume(time); }
        var shadows = view.filters().shadows();
        if (shadows.wide == null || wide != null && shadows.wide != wide) {
            throw new AssertionError("Board map absent or recreated on terrain replacement");
        }
        wide = shadows.wide;
        if (shadows.near != near) {
            throw new AssertionError("Near map created or replaced before the first frame");
        }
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
            near = shadows.near;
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
            var next = view.board().time();
            if (time != null && time.ocean() != next.ocean()) {
                throw new AssertionError("Terrain replacement restarted the ocean");
            }
            time = next;
        }
        System.out.printf("Installed %d: %s, peak including readback %d bytes, frame %08x, refracted %d pixels%n",
              ++completed, usage, view.gpu().peakAllocationBytes(), checksum, view.board().snapshotPixels());
    }

    private static BufferPoolMXBean directBuffers() {
        return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
              .filter(pool -> pool.getName().equals("direct")).findFirst().orElseThrow();
    }

    /** Sample outside the timing loop without forcing a collection. Local memory overlaps buffers and images. */
    static void reportMemory(VulkanDevice gpu) {
        var memory = gpu.memoryUsage();
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        System.out.printf("Memory bytes heapUsed=%d direct=%d deviceLocal=%d buffers=%d images=%d peakVulkan=%d%n",
              heap, directBuffers().getMemoryUsed(), memory.localBytes(), memory.bufferBytes(), memory.imageBytes(),
              gpu.peakAllocationBytes());
    }

    private void retired(VulkanDevice gpu) throws IOException {
        var remaining = gpu.memoryUsage();
        if (empty == null) { empty = remaining; }
        // Diagnostic only. JVM collection is advisory, so report heap and direct memory separately from Vulkan.
        var direct = directBuffers();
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
