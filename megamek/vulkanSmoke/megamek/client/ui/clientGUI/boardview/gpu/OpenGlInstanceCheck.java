/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.InstanceFixture.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43C.*;

import java.io.IOException;

import org.lwjgl.opengl.GL;
import org.megamek.render.GlInstancePass;
import org.megamek.render.InstancePass;

/** Optional desktop comparison. Headless Vulkan and macOS do not require an OpenGL compute context. */
final class OpenGlInstanceCheck {
    private OpenGlInstanceCheck() { }

    static void run() throws IOException {
        if (!glfwInit()) { throw new IllegalStateException("GLFW initialization failed"); }
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Instance comparison", 0, 0);
            if (window == 0) { throw new IllegalStateException("Comparison requires desktop OpenGL 4.3"); }
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            String placement = VulkanShaders.placement();
            int compact = GpuGlProgram.compute("compact", InstancePass.compact(InstancePass.Target.OPENGL));
            int cull = GpuGlProgram.compute("cull", InstancePass.cull(InstancePass.Target.OPENGL, placement));
            if (compact == 0 || cull == 0) {
                glDeleteProgram(compact);
                glDeleteProgram(cull);
                throw new IllegalStateException("OpenGL instance shader link failed");
            }
            try (var pass = new GlInstancePass(compact, cull)) {
                verify("OpenGL " + glGetString(GL_RENDERER), data -> checkBuffers(pass, data));
            }
        } finally {
            GL.setCapabilities(null);
            if (window != 0) { glfwDestroyWindow(window); }
            glfwTerminate();
        }
    }

    private static void checkBuffers(GlInstancePass pass, int[][] data) {
        int[] b = new int[data.length];
        glGenBuffers(b);
        try {
            for (int i = 0; i < data.length; i++) {
                glBindBuffer(GL_SHADER_STORAGE_BUFFER, b[i]);
                glBufferData(GL_SHADER_STORAGE_BUFFER, data[i], GL_DYNAMIC_COPY);
            }
            pass.compact(b[SOURCE], b[COMPACT], b[JOBS], data[JOBS].length / InstancePass.JOB_WORDS);
            pass.cull(b[SOURCE], b[VISIBLE], b[JOBS], b[PARTS], b[BOUNDS], PLANES, MIN_RADIUS,
                  new int[] { 0, data[GROUP_A].length / InstancePass.COMMAND_WORDS },
                  new int[] { b[GROUP_A], b[GROUP_B] }, 2, data[PARTS].length / InstancePass.PART_WORDS);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            for (int i = 0; i < data.length; i++) {
                glBindBuffer(GL_SHADER_STORAGE_BUFFER, b[i]);
                glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, 0L, data[i]);
            }
            int error = glGetError();
            if (error != GL_NO_ERROR) { throw new IllegalStateException("OpenGL error " + error); }
        } finally {
            glDeleteBuffers(b);
        }
    }
}
