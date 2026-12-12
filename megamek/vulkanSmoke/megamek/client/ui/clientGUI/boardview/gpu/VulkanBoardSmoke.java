/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.InstanceFixture.*;
import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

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
              // Each of the two fixtures uses three descriptor sets, freed with the pass.
              var pass = new VulkanInstancePass(gpu.handle(), VK_NULL_HANDLE, 6,
                    shader(shaders, "compact"), shader(shaders, "cull"))) {
            System.out.println("Vulkan " + gpu.name() + ", portability subset " + gpu.portability());
            verify(gpu.name(), data -> run(gpu, pass, data));
        }
        if (Boolean.getBoolean("compareOpenGl")) { OpenGlInstanceCheck.run(); }
    }

    static ByteBuffer shader(Path dir, String name) throws IOException {
        byte[] bytes = Files.readAllBytes(dir.resolve(name + ".spv"));
        return ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder()).put(bytes).flip();
    }

    private static void run(VulkanDevice gpu, VulkanInstancePass pass, int[][] data) {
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
            pass.cull(cmd, first, PLANES, MIN_RADIUS, 0, firstCount);
            pass.cull(cmd, second, PLANES, MIN_RADIUS, firstCount, data[GROUP_B].length / InstancePass.COMMAND_WORDS);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
            commands.submit();
            commands.await();
            for (int i = 0; i < data.length; i++) {
                words.get(offsets[i] / Integer.BYTES, data[i]);
            }
        }
    }
}
