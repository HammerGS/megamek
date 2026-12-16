/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.InstanceFixture.*;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.io.IOException;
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
        // A pipeline builder may change its own view of the baked stage without affecting later boards.
        var first = shader("compact");
        first.position(first.limit());
        var next = shader("compact");
        if (!next.isReadOnly() || next.position() != 0 || next.getInt(0) != 0x07230203) {
            throw new AssertionError("SPIR-V bytes or cursor leaked between shader requests");
        }
        try (var gpu = VulkanDevice.open(args.length > 0 ? args[0] : "");
              // Each fixture uses three descriptor sets, freed with the pass.
              var pass = new VulkanInstancePass(gpu.handle(), VK_NULL_HANDLE, 15,
                    shader("compact"), shader("cull"))) {
            System.out.println("Vulkan " + gpu.name() + ", portability subset " + gpu.portability());
            verify(gpu.name(), data -> run(gpu, pass, data, 0, 0, 0, false));
            verifyMasks(gpu, pass);
            verifyGroups(gpu, pass);
            verifySingles(gpu, pass);
        }
        if (Boolean.getBoolean("compareOpenGl")) { OpenGlInstanceCheck.run(); }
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
        run(gpu, pass, data, 1, 2, began, false);
        if (data[GROUP_A][1] != 4 || data[GROUP_A][6] != 0 || data[GROUP_B][1] != 3) {
            throw new AssertionError("Incorrect masked run counts");
        }
        int diff = Arrays.mismatch(expected, data[VISIBLE]);
        if (diff >= 0) { throw new AssertionError("Incorrect masked instance at word " + diff); }
        if (!Arrays.equals(source, data[COMPACT])) { throw new AssertionError("Level masks changed raw compaction"); }
        System.out.println("Vulkan matched transition and settled run counts, stamps and instance order");
    }

    /** Identical meshes at different depths share one draw, including the partial work group at its end. */
    private static void verifyGroups(VulkanDevice gpu, VulkanInstancePass pass) {
        int n = 67;
        int[] source = new int[n * INSTANCE_FLOATS];
        int one = Float.floatToIntBits(1), two = Float.floatToIntBits(2);
        int[][] data = {
              source, { 0, 0, n, 1 }, { 0, 1, 0, 0, 0, 1, 0, n },
              { 0, 0, 0, one, one, two, two, 0, two, 0, 0, 0, two, one, one, 0, one, 0, 0, 0 },
              new int[source.length], new int[2 * source.length],
              { 3, 0, 0, 0, 0 }, { 3, 0, 0, 0, n }
        };
        int[] expected = new int[source.length];
        int kept = 0;
        for (int i = 0; i < n; i++) {
            int at = i * INSTANCE_FLOATS;
            source[at + 3] = source[at + 4] = source[at + 6] = one;
            source[at + 13] = Float.floatToIntBits(100 + i);
            if (i % 3 == 0) { source[at + 12] = one; } // A tagged plant, even with no wind.
            source[at + 15] = Float.floatToIntBits(i % 4);
            if (i % 4 == 1) { continue; }
            int dest = kept++ * INSTANCE_FLOATS;
            System.arraycopy(source, at, expected, dest, INSTANCE_FLOATS);
            if (i % 3 == 0) { expected[dest + 15] = 0; }
            expected[dest + 7] = Float.floatToIntBits(i % 4 == 0 ? 2 : i % 4 == 2 ? -1 : 0);
        }
        run(gpu, pass, data, 0, 0, 0, true);
        for (int draw = 0; draw < 2; draw++) {
            int first = draw * expected.length;
            int diff = Arrays.mismatch(expected, 0, expected.length, data[VISIBLE], first, first + expected.length);
            if (diff >= 0 || data[GROUP_A + draw][1] != kept) {
                throw new AssertionError("Incorrect per-group count or stamp at word " + diff);
            }
        }
        System.out.println("Vulkan matched per-group detail levels, transitions and placement order");
    }

    /** Compare packed draws to the scan, including a partial work group and the first long job after it. */
    private static void verifySingles(VulkanDevice gpu, VulkanInstancePass pass) {
        int singles = 65, draws = singles + 1, records = singles + 67;
        int one = Float.floatToIntBits(1), two = Float.floatToIntBits(2);
        int[] source = new int[records * INSTANCE_FLOATS];
        int[] commands = new int[(draws + 2) * InstancePass.COMMAND_WORDS];
        Arrays.fill(commands, -1); // Detect misplaced count writes at either end of the command slice.
        int[][] data = {
              source, new int[draws * InstancePass.JOB_WORDS], new int[2 * draws * InstancePass.PART_WORDS],
              { 0, two, 0, one, one, two, two, 0, two, one, one, 0 },
              new int[source.length], new int[2 * source.length], commands, commands.clone()
        };
        for (int i = 0; i < records; i++) {
            place(source, i, i % 9 == 0 ? 20 : 0, -12, i % 3 == 0 ? -1 : 1, 1, false, i % 7 == 0);
            source[i * INSTANCE_FLOATS + 15] = Float.floatToIntBits(i & 1);
        }
        for (int i = 0; i < draws; i++) {
            int length = i == singles ? records - singles : i == 11 ? 0 : 1;
            InstancePass.writeJob(data[JOBS], i, i, i, length, i == singles - 1 ? 1 : i % 5);
            InstancePass.writePart(data[PARTS], i, i, 1, 0, i);
            InstancePass.writePart(data[PARTS], draws + i, i, 1, 0, records + i);
        }
        run(gpu, pass, data, 1, 2, 3, false, singles);
        int diff = Arrays.mismatch(data[VISIBLE], 0, source.length, data[VISIBLE], source.length, 2 * source.length);
        if (diff >= 0) { throw new AssertionError("Packed placement differs at word " + diff); }
        int stride = InstancePass.COMMAND_WORDS;
        if (!Arrays.equals(commands, data[GROUP_B]) || commands[1] != -1 || commands[(draws + 1) * stride + 1] != -1
              || commands[12 * stride + 1] != 0 || commands[singles * stride + 1] != 1
              || commands[draws * stride + 1] <= 1) {
            throw new AssertionError("Packed command counts or offsets differ");
        }
        System.out.println("Vulkan matched single-instance commands, masks, wind and the following multi-instance scan");
    }

    private static void run(VulkanDevice gpu, VulkanInstancePass pass, int[][] data,
          int currentMask, int previousMask, float began, boolean groups) {
        run(gpu, pass, data, currentMask, previousMask, began, groups, 0);
    }

    private static void run(VulkanDevice gpu, VulkanInstancePass pass, int[][] data,
          int currentMask, int previousMask, float began, boolean groups, int singles) {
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
            int secondCount = data[GROUP_B].length / InstancePass.COMMAND_WORDS;
            if (singles > 0) {
                // Ambient wind only. No shock fronts follow this fixture's bounds table.
                float[] wind = new float[InstancePass.WIND_FLOATS];
                wind[0] = .25f;
                wind[1] = .4f;
                wind[2] = .2f;
                wind[3] = .1f;
                wind[4] = .3f;
                int draws = firstCount - 2;
                pass.cull(cmd, first, PLANES, MIN_RADIUS, 0, draws, currentMask, previousMask, began, 1, wind, 1, 0);
                pass.cull(cmd, second, PLANES, MIN_RADIUS, draws, draws, currentMask, previousMask, began, 1, wind, 1,
                      singles);
            } else if (groups) {
                pass.cullGroups(cmd, first, PLANES, MIN_RADIUS, 0, firstCount, 1);
                pass.cullGroups(cmd, second, PLANES, MIN_RADIUS, firstCount, secondCount, 1);
            } else {
                pass.cull(cmd, first, PLANES, MIN_RADIUS, 0, firstCount, currentMask, previousMask, began);
                pass.cull(cmd, second, PLANES, MIN_RADIUS, firstCount, secondCount, currentMask, 0, began);
            }
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
            commands.submit();
            commands.await();
            for (int i = 0; i < data.length; i++) {
                words.get(offsets[i] / Integer.BYTES, data[i]);
            }
        }
    }
}
