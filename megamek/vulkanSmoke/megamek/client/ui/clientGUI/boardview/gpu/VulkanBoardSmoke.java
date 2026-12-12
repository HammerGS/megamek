/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.InstanceFixture.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanInstancePass.Slice;

/** Headless compute checks. Coherent memory and readback are confined to this verification task. */
public final class VulkanBoardSmoke {
    private VulkanBoardSmoke() { }

    public static void main(String[] args) throws IOException {
        var shaders = Path.of(args[0]);
        try (var gpu = VulkanDevice.open(args.length > 1 ? args[1] : "");
              // Each fixture uses three descriptor sets, freed with the pass.
              var pass = new VulkanInstancePass(gpu.handle(), VK_NULL_HANDLE, 9,
                    shader(shaders, "compact"), shader(shaders, "cull"))) {
            System.out.println("Vulkan " + gpu.name() + ", portability subset " + gpu.portability());
            verify(gpu.name(), data -> run(gpu, pass, data, 0, 0, 0));
            verifyMasks(gpu, pass);
        }
        if (Boolean.getBoolean("compareOpenGl")) { OpenGlInstanceCheck.run(); }
    }

    static ByteBuffer shader(Path dir, String name) throws IOException {
        byte[] bytes = Files.readAllBytes(dir.resolve(name + ".spv"));
        return ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder()).put(bytes).flip();
    }

    /** A draws a transition and an entirely omitted command. B draws the settled current level. */
    private static void verifyMasks(VulkanDevice gpu, VulkanInstancePass pass) {
        int[] masks = { 0, 2, 4, 3, 1 }; // permanent, outgoing, omitted, shared, incoming
        float began = 2.5f;
        int unit = Float.floatToIntBits(1);
        int[] source = new int[masks.length * INSTANCE_FLOATS];
        int[][] data = {
              source, new int[masks.length * InstancePass.JOB_WORDS],
              { 0, 5, 0, 0, 2, 1, 0, 5, 0, 5, 0, 6 }, { 0, 0, 0, unit },
              new int[source.length], new int[11 * INSTANCE_FLOATS],
              { 3, 5, 0, 0, 0, 3, 1, 0, 0, 5 }, { 3, 5, 0, 0, 6 }
        };
        for (int i = 0; i < masks.length; i++) {
            InstancePass.writeJob(data[JOBS], i, i, i, 1, masks[i]);
            int at = i * INSTANCE_FLOATS;
            source[at + 3] = source[at + 4] = source[at + 6] = unit;
            source[at + 7] = Float.floatToIntBits(i + 1); // detect unwanted stamp resets
            source[at + 13] = Float.floatToIntBits(100 + i);
        }
        int[] expected = new int[data[VISIBLE].length];
        int[] order = { 0, 1, 3, 4, -1, -1, 0, 3, 4 };
        for (int i = 0; i < order.length; i++) {
            if (order[i] >= 0) {
                System.arraycopy(source, order[i] * INSTANCE_FLOATS, expected, i * INSTANCE_FLOATS, INSTANCE_FLOATS);
            }
        }
        expected[INSTANCE_FLOATS + 7] = Float.floatToIntBits(-began);
        expected[3 * INSTANCE_FLOATS + 7] = Float.floatToIntBits(began);
        run(gpu, pass, data, 1, 2, began);
        if (data[GROUP_A][1] != 4 || data[GROUP_A][6] != 0 || data[GROUP_B][1] != 3) {
            throw new AssertionError("Incorrect masked run counts");
        }
        int diff = Arrays.mismatch(expected, data[VISIBLE]);
        if (diff >= 0) { throw new AssertionError("Incorrect masked instance at word " + diff); }
        if (!Arrays.equals(source, data[COMPACT])) { throw new AssertionError("Level masks changed raw compaction"); }
        System.out.println("Vulkan matched transition and settled run counts, stamps and instance order");
    }

    private static void run(VulkanDevice gpu, VulkanInstancePass pass, int[][] data,
          int currentMask, int previousMask, float began) {
        int alignment = Math.max(16, Math.toIntExact(gpu.storageAlignment()));
        int[] offsets = new int[data.length];
        int size = 0;
        for (int i = 0; i < data.length; i++) {
            offsets[i] = (size + alignment - 1) & -alignment;
            size = offsets[i] + data[i].length * Integer.BYTES;
        }
        int usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT
              | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
        try (var buffer = new VulkanBuffer(gpu, size, usage, true);
              var commands = new VulkanCommands(gpu)) {
            var words = buffer.mapped().asIntBuffer();
            var s = new Slice[data.length];
            for (int i = 0; i < data.length; i++) {
                words.put(offsets[i] / Integer.BYTES, data[i]);
                s[i] = new Slice(buffer.handle(), offsets[i], (long) data[i].length * Integer.BYTES);
            }
            var cmd = commands.begin();
            long compact = pass.bindings(s[SOURCE], s[COMPACT], s[JOBS], s[GROUP_A], s[PARTS], s[BOUNDS]);
            long first = pass.bindings(s[SOURCE], s[VISIBLE], s[JOBS], s[GROUP_A], s[PARTS], s[BOUNDS]);
            long second = pass.bindings(s[SOURCE], s[VISIBLE], s[JOBS], s[GROUP_B], s[PARTS], s[BOUNDS]);
            int firstCount = data[GROUP_A].length / InstancePass.COMMAND_WORDS;
            pass.compact(cmd, compact, data[JOBS].length / InstancePass.JOB_WORDS);
            pass.cull(cmd, first, PLANES, MIN_RADIUS, 0, firstCount, currentMask, previousMask, began);
            pass.cull(cmd, second, PLANES, MIN_RADIUS, firstCount, data[GROUP_B].length / InstancePass.COMMAND_WORDS,
                  currentMask, 0, began);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
            commands.submit();
            commands.await();
            for (int i = 0; i < data.length; i++) {
                words.get(offsets[i] / Integer.BYTES, data[i]);
            }
        }
    }
}
