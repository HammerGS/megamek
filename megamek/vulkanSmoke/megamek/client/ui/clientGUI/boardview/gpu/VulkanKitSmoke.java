/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** Verify the complete compute -> indirect -> color, ID and depth sequence. No CPU visibility readback. */
public final class VulkanKitSmoke {
    private static final int WIDTH = 1024, HEIGHT = 768;
    private static final String[] NAMES = { "industrial", "modular", "trees" };

    private VulkanKitSmoke() { }

    public static void main(String[] args) throws IOException {
        String filter = args.length > 0 ? args[0] : "";
        boolean present = Boolean.getBoolean("present");
        long start = System.nanoTime();
        var frames = new VulkanModel[NAMES.length * 3];
        var trees = KitFrame.trees(3);
        for (int lod = 0; lod < 3; lod++) {
            frames[lod] = KitFrame.load(true, lod);
            frames[lod + 3] = KitFrame.load(false, lod);
            frames[lod + 6] = trees.get(lod);
        }
        long built = System.nanoTime();
        var textures = VulkanTextures.pack(frames);
        // Packing vertices appends per-material parameters. Finish that table before uploading it.
        var views = new KitView[frames.length];
        for (int i = 0; i < frames.length; i++) {
            views[i] = new KitView(frames[i], textures, frames[i - i % 3].bounds(), i >= 6, WIDTH, HEIGHT);
        }
        var light = VulkanCamera.illumination(BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS), BoardAtmosphere.DEFAULTS);
        long packed = System.nanoTime();
        boolean show = Boolean.getBoolean("showWindow");
        try (var window = present ? VulkanWindow.standalone("MegaMek kits", WIDTH, HEIGHT, show) : null;
              var gpu = present ? window.openDevice(filter) : VulkanDevice.open(filter);
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"));
              var commands = new VulkanCommands(gpu);
              var timings = present ? null : new VulkanTimings(gpu, commands, 4);
              var target = new VulkanTarget(gpu, WIDTH, HEIGHT);
              var shadow = new VulkanShadow(gpu, 2048);
              var openSky = new VulkanSkyVisibility(gpu);
              var materials = new VulkanMaterials(gpu, textures.layout(), shadow,
                    new VulkanMaterials.Sky(openSky, new float[8]), textures.surfaceData());
              var compute = new VulkanInstancePass(gpu.handle(), cache.handle(), 2,
                    shader("compact"), shader("cull"));
              var structures = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                    shader("mesh.vert"), shader("mesh.frag"), false);
              var foliage = VulkanMeshPass.specialized(gpu, cache.handle(), target.renderPass(), materials,
                    shader("mesh.vert"), shader("mesh.frag"), 1);
              var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                    shader("shadow.vert"), shader("shadow.frag"), true);
              var swapchain = present ? new VulkanSwapchain(gpu) : null;
              var reference = present ? null : new VulkanBuffer(gpu, WIDTH * HEIGHT * 12,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var readback = present ? null : new VulkanBuffer(gpu, WIDTH * HEIGHT * 12,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            materials.parameters(new float[0], BoardGeometry.width(), BoardGeometry.level(), light,
                  BoardRelief.metres(1), -1, null);
            boolean offsets = Boolean.getBoolean("explicitOffsets");
            System.out.printf("%s, firstInstance %s, indirect limit %d, pipeline cache loaded %s, saved %s%n",
                  gpu.name(), gpu.indirectFirstInstance(), gpu.indirectLimit(), cache.loaded(), cache.save());
            System.out.printf("Kit preparation ms: geometry %.1f, textures %.1f (%d layers, %d staging bytes)%n",
                  (built - start) / 1e6, (packed - built) / 1e6, textures.layers(), materials.uploadBytes());
            var failures = new AssertionError("Vulkan image comparisons failed");
            var output = Path.of("captures", gpu.name().replaceAll("[^A-Za-z0-9-]+", "-"));
            var transition = present ? null : new KitTransition(WIDTH, HEIGHT);
            KitView previous = null;
            for (int i = 0; i < frames.length; i++) {
                var mesh = i >= 6 ? foliage : structures;
                String label = NAMES[i / 3] + "-lod" + i % 3;
                var view = views[i];
                if (!present && i == 6) { KitFrame.verifyCanopy(frames[i], textures, view.vertices); }
                boolean sweep = !present && i % 3 != 0;
                if (sweep) {
                    view.transition(1);
                    view.camera[19] = 1 + TreeLod.DISSOLVE;
                }
                int bytes = Math.addExact(view.uploadBytes(gpu), i == 0 ? materials.uploadBytes() : 0);
                if (sweep) {
                    previous.transition(-1);
                    bytes = Math.addExact(bytes, previous.uploadBytes(gpu));
                }
                try (var uploads = new VulkanUploads(gpu, commands, bytes)) {
                    var cmd = uploads.begin();
                    if (timings != null) { timings.begin(cmd); }
                    try (var batch = view.upload(gpu, compute, uploads, offsets);
                          var old = sweep ? previous.upload(gpu, compute, uploads, offsets) : null) {
                        if (i == 0) {
                            materials.upload(uploads, textures.albedo(), textures.finish(), textures.metal());
                        }
                        uploads.finish();
                        if (timings != null) { timings.mark(cmd); }
                        // The light and casters stay fixed when the camera or framebuffer changes.
                        batch.cull(cmd, view.lightPlanes, view.minRadius);
                        VulkanInstancePass.beforeDraw(cmd);
                        shadow.begin(cmd);
                        depth.bind(cmd, shadow.size(), shadow.size(), view.camera);
                        batch.draw(cmd, depth);
                        shadow.end(cmd);
                        VulkanInstancePass.beforeRewrite(cmd);
                        if (present) {
                            if (!present(window, swapchain, commands, target, mesh, batch, view, i)) { return; }
                            continue;
                        }
                        timings.mark(cmd);
                        int calls = draw(cmd, target, mesh, batch, view, timings);
                        timings.mark(cmd);
                        read(cmd, target, readback, commands);
                        if (timings.read()) {
                            System.out.printf("%s GPU ms: upload %.3f, shadow %.3f, camera cull %.3f, draw %.3f%n", label,
                                  timings.elapsedNanos(0) / 1e6, timings.elapsedNanos(1) / 1e6,
                                  timings.elapsedNanos(2) / 1e6, timings.elapsedNanos(3) / 1e6);
                        }
                        System.out.printf("%s %d triangles x %d objects in %d indirect calls%n",
                              label, view.indices.length / 3, view.objects, calls);
                        transition.endpoint(readback.mapped());
                        try {
                            verifyDraws(commands, target, mesh, readback, reference, batch, view, null, null, label, output);
                            if (i == 0) { verifyParallelView(commands, target, mesh, readback, batch, view); }
                            if (i == 6) {
                                verifyUpdates(gpu, compute, commands, target, mesh, readback, view, frames[i].bounds(), offsets);
                            }
                            if (sweep) {
                                sweep(commands, target, mesh, readback, batch, view, old, previous, transition,
                                      reference, label, output);
                            }
                        } catch (AssertionError mismatch) {
                            failures.addSuppressed(mismatch);
                        }
                        previous = view;
                    }
                }
            }
            if (failures.getSuppressed().length != 0) { throw failures; }
        }
        KitFrame.verifyIndexedPlacement();
    }

    private static void read(VkCommandBuffer cmd, VulkanTarget target, VulkanBuffer readback, VulkanCommands commands) {
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
    }

    // Moving the nominal eye without changing an orthographic projection must leave every view ray parallel.
    private static void verifyParallelView(VulkanCommands commands, VulkanTarget target, VulkanMeshPass mesh,
          VulkanBuffer readback, VulkanIndexedBatch batch, KitView view) {
        var pixels = readback.mapped();
        byte[] before = new byte[pixels.remaining()];
        pixels.duplicate().get(before);
        float[] shifted = view.camera.clone();
        shifted[16] += 10_000;
        var cmd = commands.begin();
        target.begin(cmd);
        mesh.bind(cmd, WIDTH, HEIGHT, shifted);
        batch.draw(cmd, mesh);
        target.end(cmd);
        read(cmd, target, readback, commands);
        int change = pixels.mismatch(ByteBuffer.wrap(before));
        if (change >= 0) { throw new AssertionError("Orthographic eye affected attachment byte " + change); }
    }

    /** Split the last two trees into a separate draw. The reference image already contains every tree ID. */
    private static void verifyUpdates(VulkanDevice gpu, VulkanInstancePass compute, VulkanCommands commands,
          VulkanTarget target, VulkanMeshPass mesh, VulkanBuffer readback, KitView view, float[] bounds, boolean offsets) {
        var pixels = readback.mapped().asIntBuffer();
        int[] ids = new int[WIDTH * HEIGHT];
        pixels.get(ids.length, ids);
        int fixed = view.objects - 2, capacity = 1025, indices = view.indices.length;
        var data = new VulkanScene.Batch(view.vertices, view.indices,
              Arrays.copyOf(view.direct, (fixed + capacity) * INSTANCE_FLOATS),
              new int[] { 0, 0, fixed, 0, fixed, fixed, 2, 0 },
              new int[] { 0, 1, 0, 0, 1, 1, 0, fixed }, bounds,
              new int[] { indices, fixed, 0, 0, 0, indices, 2, 0, 0, fixed }, null);
        // Give each side of the 64 KiB boundary a visible, distinct ID. Zero-scale padding is culled.
        float[] records = new float[capacity * INSTANCE_FLOATS];
        int last = records.length - INSTANCE_FLOATS;
        System.arraycopy(view.direct, fixed * INSTANCE_FLOATS, records, 0, INSTANCE_FLOATS);
        System.arraycopy(view.direct, (fixed + 1) * INSTANCE_FLOATS, records, last, INSTANCE_FLOATS);
        records[13] += view.objects;
        records[last + 13] += view.objects;
        try (var uploads = new VulkanUploads(gpu, commands, data.uploadBytes(gpu))) {
            var upload = uploads.begin();
            try (var batch = data.upload(gpu, compute, uploads, offsets)) {
                uploads.finish();
                record Patch(int offset, int count, int firstId, int lastId, float[] values) { }
                int firstId = fixed + 1, lastId = fixed + 2;
                float[] pair = Arrays.copyOfRange(view.direct, fixed * INSTANCE_FLOATS, view.objects * INSTANCE_FLOATS);
                float[] tail = Arrays.copyOfRange(pair, INSTANCE_FLOATS, pair.length);
                for (Patch patch : List.of(
                      new Patch(0, 0, 0, 0, new float[0]),
                      new Patch(0, capacity, firstId + view.objects, lastId + view.objects, records),
                      new Patch(capacity - 1, capacity, firstId + view.objects, lastId, tail),
                      new Patch(1, 1, firstId + view.objects, 0, new float[0]),
                      new Patch(0, 2, firstId, lastId, pair))) {
                    var cmd = patch.count == 0 ? upload : commands.begin();
                    batch.beginUpdates(cmd);
                    batch.patchRun(cmd, 1, patch.offset, patch.count, patch.values, patch.values.length);
                    batch.endUpdates(cmd);
                    VulkanInstancePass.beforeRewrite(cmd);
                    draw(cmd, target, mesh, batch, view, null);
                    read(cmd, target, readback, commands);
                    for (int p = 0; p < ids.length; p++) {
                        int actual = pixels.get(ids.length + p);
                        int expected = ids[p] == firstId ? patch.firstId : ids[p] == lastId ? patch.lastId : ids[p];
                        // Removing a tree may reveal the background, a fixed tree or the surviving first tree.
                        boolean removed = ids[p] > fixed && expected == 0;
                        boolean revealed = (actual >= 0 && actual <= fixed) || actual == patch.firstId;
                        if (removed ? !revealed : actual != expected) {
                            throw new AssertionError("Run length " + patch.count + " at pixel " + p
                                  + ", original ID " + ids[p] + ", got " + actual);
                        }
                    }
                }
            }
        }
        System.out.println("Vulkan tree IDs matched after clear, 1025-instance replacement, tail edit, shrink and restore");
    }

    private static void sweep(VulkanCommands commands, VulkanTarget target, VulkanMeshPass mesh, VulkanBuffer readback,
          VulkanIndexedBatch current, KitView view, VulkanIndexedBatch old, KitView previous, KitTransition transition,
          VulkanBuffer reference, String label, Path output) throws IOException {
        for (int step = 0; step <= 4; step++) {
            var cmd = commands.begin();
            if (step == 0) {
                // The arriving level retains the visibility from its endpoint and supplies the shadow.
                old.cull(cmd, previous.planes, previous.minRadius);
                VulkanInstancePass.beforeDraw(cmd);
            }
            float progress = step * .25f;
            view.camera[19] = 1 + progress * TreeLod.DISSOLVE;
            target.begin(cmd);
            mesh.bind(cmd, target.width(), target.height(), view.camera);
            current.draw(cmd, mesh);
            old.draw(cmd, mesh);
            target.end(cmd);
            read(cmd, target, readback, commands);
            transition.check(readback.mapped(), progress);
            if (step == 2) {
                verifyDraws(commands, target, mesh, readback, reference, current, view, old, previous,
                      label + "-mid", output);
            }
        }
    }

    /** Compare all three attachments against direct draws that skip the GPU compaction and indirect commands. */
    private static void verifyDraws(VulkanCommands commands, VulkanTarget target, VulkanMeshPass mesh,
          VulkanBuffer readback, VulkanBuffer reference, VulkanIndexedBatch current, KitView view,
          VulkanIndexedBatch old, KitView previous, String label, Path output) throws IOException {
        var cmd = commands.begin();
        target.begin(cmd);
        mesh.bind(cmd, WIDTH, HEIGHT, view.camera);
        view.drawVisible(cmd, current);
        if (old != null) { previous.drawVisible(cmd, old); }
        target.end(cmd);
        read(cmd, target, reference, commands);
        KitPixels.verify(label, WIDTH, HEIGHT, readback.mapped(), reference.mapped(), view.objects, output);
    }

    private static int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanMeshPass mesh,
          VulkanIndexedBatch batch, KitView view, VulkanTimings timings) {
        batch.cull(cmd, view.planes, view.minRadius);
        VulkanInstancePass.beforeDraw(cmd);
        if (timings != null) { timings.mark(cmd); }
        target.begin(cmd);
        mesh.bind(cmd, target.width(), target.height(), view.camera);
        int calls = batch.draw(cmd, mesh);
        target.end(cmd);
        return calls;
    }

    private static boolean present(VulkanWindow window, VulkanSwapchain swapchain, VulkanCommands commands,
          VulkanTarget output, VulkanMeshPass mesh, VulkanIndexedBatch batch, KitView view, int index) {
        if (index == 3) { window.resize(800, 600); }
        if (index == 6) { window.resize(WIDTH, HEIGHT); }
        int shown = 0;
        boolean interrupt = index == 0;
        int frames = Boolean.getBoolean("showWindow") ? 90 : 5;
        BiConsumer<VkCommandBuffer, VulkanTarget> render = (cmd, target) -> {
            view.resize(target.width(), target.height());
            view.update(0.25f);
            draw(cmd, target, mesh, batch, view, null);
            // The next slot reuses this batch's visibility and indirect ranges on the same queue.
            VulkanInstancePass.beforeRewrite(cmd);
        };
        try {
            commands.submit(); // Static shadow, once per revision. Subsequent draws use the same queue.
            for (int i = 0; i < frames + 20 && shown < frames; i++) {
                if (!window.poll(output, swapchain)) { return false; }
                if (interrupt) {
                    // A failed map inset can leave a render pass open after acquisition. The lobby must
                    // still be able to draw the very next frame on this same window and device.
                    var problem = new IllegalStateException("Simulated preview failure");
                    try {
                        swapchain.present(output, (cmd, target) -> {
                            target.begin(cmd, 0, 0, 0);
                            throw problem;
                        });
                    } catch (IllegalStateException failure) {
                        if (failure != problem || failure.getSuppressed().length != 0) { throw failure; }
                        interrupt = false;
                    }
                    continue;
                }
                boolean sync = shown < 1 || shown >= 3;
                // Exercise the actual startup mode before the first manual toggle.
                if (index != 0 || shown != 0) { swapchain.vsync(sync); }
                if (swapchain.present(output, render)) {
                    if (swapchain.vsync() != (sync || !swapchain.vsyncAdjustable())) {
                        throw new AssertionError("Unexpected presentation mode on frame " + shown);
                    }
                    shown++;
                }
            }
            if (shown != frames) { throw new IllegalStateException("Swapchain did not recover on resize"); }
            System.out.printf("Presented %d frames at %d x %d%n", shown, window.width(), window.height());
            return true;
        } finally {
            commands.await();
            swapchain.await();
        }
    }
}
