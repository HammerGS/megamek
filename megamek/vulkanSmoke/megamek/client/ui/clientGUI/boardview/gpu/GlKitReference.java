/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL41C.*;

import java.nio.ByteBuffer;
import java.util.Arrays;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.megamek.render.InstancePass;

/** Desktop reference for the kit pass. One hidden context on the caller's thread, direct draws of CPU-visible instances. */
final class GlKitReference implements AutoCloseable {
    private static final int VERTEX_FLOATS = 16;
    private final int width, height, shadowSize;
    private final float[] lightRows = new float[12];
    private final ByteBuffer plane;
    private final int[] attachments = new int[3], textureNames = new int[4];
    private VulkanTextures loaded;
    private long window;
    private boolean ready;
    private int program, view, eye, light, levelClock, framebuffer, vao, mesh, elements, placements;
    private int shadowProgram, shadowLight, shadowFramebuffer, edge;

    GlKitReference(String vertex, String fragment, String shadowVertex, String shadowFragment,
          int width, int height, int shadowSize, float[] illumination) {
        this.width = width;
        this.height = height;
        this.shadowSize = shadowSize;
        plane = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(width, height), Integer.BYTES));
        if (!glfwInit()) { throw new IllegalStateException("GLFW initialization failed"); }
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 1);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
            window = glfwCreateWindow(32, 32, "Kit comparison", 0, 0);
            if (window == 0) { throw new IllegalStateException("Kit comparison requires desktop OpenGL 4.1"); }
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            ready = true;
            shadowProgram = link(shadowVertex, shadowFragment);
            glUseProgram(shadowProgram);
            shadowLight = glGetUniformLocation(shadowProgram, "u_light[0]");
            glUniform1i(glGetUniformLocation(shadowProgram, "u_albedo"), 0);
            glUniform1i(glGetUniformLocation(shadowProgram, "u_edgeAlbedo"), 4);
            program = link(vertex, fragment);
            glUseProgram(program);
            view = glGetUniformLocation(program, "u_view");
            eye = glGetUniformLocation(program, "u_eye");
            light = glGetUniformLocation(program, "u_light[0]");
            levelClock = glGetUniformLocation(program, "u_levelClock");
            glUniform4fv(glGetUniformLocation(program, "u_illumination[0]"), Arrays.copyOf(illumination, 8));
            glUniform1i(glGetUniformLocation(program, "u_albedo"), 0);
            glUniform1i(glGetUniformLocation(program, "u_finish"), 1);
            glUniform1i(glGetUniformLocation(program, "u_shadow"), 2);
            glUniform1i(glGetUniformLocation(program, "u_metal"), 3);
            glUniform1i(glGetUniformLocation(program, "u_edgeAlbedo"), 4);
            glUniform1i(glGetUniformLocation(program, "u_edgeFinish"), 5);
            glUniform1i(glGetUniformLocation(program, "u_edgeMetal"), 7);
            edge = glGenSamplers();
            glSamplerParameteri(edge, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            glSamplerParameteri(edge, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glSamplerParameteri(edge, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            // Each layer of the last 1x1 metal mip holds one byte.
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
            glGenTextures(textureNames);
            createShadowTarget();
            createTarget();
            createGeometry();
            glDisable(GL_DITHER);
            glDisable(GL_MULTISAMPLE);
            glDisable(GL_CULL_FACE);
            glDisable(GL_POLYGON_OFFSET_FILL);
            glEnable(GL_DEPTH_TEST);
            glClearDepth(1.0);
            glDepthFunc(GL_LESS);
            check("Create kit reference");
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static int link(String vertex, String fragment) {
        int program = glCreateProgram();
        try {
            attach(program, GL_VERTEX_SHADER, vertex);
            attach(program, GL_FRAGMENT_SHADER, fragment);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
                throw new IllegalStateException("Kit program link failed\n" + glGetProgramInfoLog(program));
            }
            return program;
        } catch (RuntimeException | Error failure) {
            glDeleteProgram(program);
            throw failure;
        }
    }

    private static void attach(int program, int type, String source) {
        int shader = glCreateShader(type);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                throw new IllegalStateException("Kit shader compile failed\n" + glGetShaderInfoLog(shader));
            }
            glAttachShader(program, shader);
        } finally {
            glDeleteShader(shader);
        }
    }

    private void createTarget() {
        framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glGenRenderbuffers(attachments);
        int[] formats = { GL_RGBA8, GL_R32UI, GL_DEPTH_COMPONENT32F };
        for (int i = 0; i < formats.length; i++) {
            int slot = i == 2 ? GL_DEPTH_ATTACHMENT : GL_COLOR_ATTACHMENT0 + i;
            glBindRenderbuffer(GL_RENDERBUFFER, attachments[i]);
            glRenderbufferStorage(GL_RENDERBUFFER, formats[i], width, height);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, slot, GL_RENDERBUFFER, attachments[i]);
        }
        glDrawBuffers(new int[] { GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1 });
        checkFramebuffer("kit");
    }

    private void createShadowTarget() {
        int shadowTexture = textureNames[2];
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, shadowTexture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT32F, shadowSize, shadowSize, 0,
              GL_DEPTH_COMPONENT, GL_FLOAT, 0L);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        shadowFramebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, shadowFramebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, shadowTexture, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        checkFramebuffer("kit shadow");
    }

    private static void checkFramebuffer(String name) {
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Incomplete " + name + " FBO " + status);
        }
    }

    private void createGeometry() {
        vao = glGenVertexArrays();
        glBindVertexArray(vao);
        elements = glGenBuffers();
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, elements);
        mesh = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, mesh);
        attribute(0, 3, 0, false);
        attribute(1, 3, 3, false);
        attribute(2, 2, 6, false);
        attribute(3, 4, 8, false);
        attribute(4, 4, 12, false);
        placements = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, placements);
        attribute(14, 4, 0, true);
        attribute(15, 4, 4, true);
        attribute(12, 4, 12, true);
    }

    private static void attribute(int location, int size, int offset, boolean instance) {
        int stride = instance ? InstancePass.INSTANCE_FLOATS : VERTEX_FLOATS;
        glVertexAttribPointer(location, size, GL_FLOAT, false, stride * Float.BYTES, (long) offset * Float.BYTES);
        glEnableVertexAttribArray(location);
        if (instance) { glVertexAttribDivisor(location, 1); }
    }

    private void bind(int unit, int texture) {
        glActiveTexture(GL_TEXTURE4 + unit);
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        glBindSampler(4 + unit, edge);
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
    }

    private void upload(int unit, int format, int layers, ByteBuffer data) {
        int target = GL_TEXTURE_2D_ARRAY;
        bind(unit, textureNames[unit]);
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_REPEAT);
        glTexParameteri(target, GL_TEXTURE_MAX_LEVEL, VulkanTextures.LEVELS - 1);
        int channels = format == GL_R8 ? 1 : 4;
        for (int level = 0; level < VulkanTextures.LEVELS; level++) {
            int size = VulkanTextures.SIZE >> level;
            var mip = data.slice(VulkanTextures.offset(level, layers, channels), size * size * layers * channels);
            glTexImage3D(target, level, format, size, size, layers, 0, channels == 1 ? GL_RED : GL_RGBA,
                  GL_UNSIGNED_BYTE, mip);
        }
    }

    /** Reference renders for checking subpixel coverage of isolated branches and cutout texels. */
    final class Reference {
        private final KitView view, leaving;
        private final VulkanTextures textures;
        private final ByteBuffer pixels;
        private final ByteBuffer[] probes = new ByteBuffer[6];

        private Reference(KitView view, VulkanTextures textures, KitView leaving) {
            this.view = view;
            this.leaving = leaving;
            this.textures = textures;
            pixels = render(view, leaving, textures, view.glCamera(), 0, true);
        }

        ByteBuffer pixels() { return pixels; }

        private int probe(int variant, int offset) {
            if (probes[variant] == null) {
                float sign = (variant & 1) == 0 ? -1 : 1;
                float cutoffDelta = 0;
                var camera = view.glCamera();
                if (variant < 2) {
                    cutoffDelta = sign * .5f / 255;
                } else {
                    // One raster grid unit at most, capped at 1/256 pixel. The kit cameras are orthographic.
                    float step = Math.scalb(sign, -Math.max(8, glGetInteger(GL_SUBPIXEL_BITS)));
                    if (variant < 4) { camera[12] += 2 * step / width; }
                    else { camera[13] += 2 * step / height; }
                }
                // Probes compare IDs only, so they can sample the original shadow map.
                var frame = render(view, leaving, textures, camera, cutoffDelta, false);
                probes[variant] = frame.slice(plane.capacity(), plane.capacity()).order(frame.order());
            }
            return probes[variant].getInt(offset);
        }

        boolean cutoffBoundary(int offset, int foreground) {
            return probe(0, offset) == foreground && probe(1, offset) == 0;
        }

        boolean rasterBoundary(int offset, int actual) {
            for (int probe = 2; probe < probes.length; probe++) {
                if (probe(probe, offset) == actual) { return true; }
            }
            return false;
        }
    }

    Reference compare(KitView view, VulkanTextures textures) { return compare(view, textures, null); }

    Reference compare(KitView view, VulkanTextures textures, KitView leaving) {
        return new Reference(view, textures, leaving);
    }

    private void uploadGeometry(KitView kit, float cutoffDelta) {
        var vertices = kit.vertices.clone();
        var surfaces = loaded.surfaceData();
        for (int at = 12; at < vertices.length; at += VERTEX_FLOATS) {
            // The neutral daylight reference takes roughness directly, including on painted and night-lit panels.
            if (vertices[at] >= 1 << 24) {
                vertices[at] = surfaces[(int) (vertices[at] - (1 << 24)) + 8];
            }
            if (vertices[at + 2] > 0) { vertices[at + 2] += cutoffDelta; }
        }
        glBindBuffer(GL_ARRAY_BUFFER, mesh);
        glBufferData(GL_ARRAY_BUFFER, vertices, GL_STREAM_DRAW);
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, kit.indices, GL_STREAM_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER, placements);
        glBufferData(GL_ARRAY_BUFFER, kit.direct, GL_STREAM_DRAW);
    }

    private static void draw(KitView kit) {
        glDrawElementsInstanced(GL_TRIANGLES, kit.indices.length, GL_UNSIGNED_INT, 0L,
              kit.direct.length / InstancePass.INSTANCE_FLOATS);
    }

    /** Returns new native-order planes of RGBA8, unsigned ID and float depth with a top-left origin. */
    private ByteBuffer render(KitView incoming, KitView leaving, VulkanTextures textures, float[] camera,
          float cutoffDelta, boolean updateShadow) {
        if (!ready) { throw new IllegalStateException("Closed OpenGL kit reference"); }
        if (loaded != textures) {
            upload(0, GL_SRGB8_ALPHA8, textures.layers(), textures.albedo());
            upload(1, GL_RGBA8, textures.layers(), textures.finish());
            if (textures.metalLayers() == 0) {
                bind(3, textureNames[0]);
            } else {
                upload(3, GL_R8, textures.metalLayers(), textures.metal());
            }
            check("Upload kit textures");
            loaded = textures;
        }
        uploadGeometry(incoming, cutoffDelta);
        System.arraycopy(camera, 20, lightRows, 0, lightRows.length);
        if (updateShadow) {
            glBindFramebuffer(GL_FRAMEBUFFER, shadowFramebuffer);
            glViewport(0, 0, shadowSize, shadowSize);
            glUseProgram(shadowProgram);
            glUniform4fv(shadowLight, lightRows);
            glClear(GL_DEPTH_BUFFER_BIT);
            draw(incoming);
            check("Render kit shadow");
        }
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glViewport(0, 0, width, height);
        glUseProgram(program);
        glUniform4fv(light, lightRows);
        glUniform1f(levelClock, camera[19]);
        glUniformMatrix4fv(view, false, Arrays.copyOf(camera, 16));
        glUniform3f(eye, camera[16], camera[17], camera[18]);
        glClearBufferfv(GL_COLOR, 0, new float[] { .035f, .055f, .075f, 1 });
        glClearBufferuiv(GL_COLOR, 1, new int[4]);
        glClearBufferfv(GL_DEPTH, 0, new float[] { 1, 0, 0, 0 });
        draw(incoming);
        if (leaving != null) {
            // Both levels share the incoming camera, dissolve clock and depth buffer.
            uploadGeometry(leaving, cutoffDelta);
            draw(leaving);
        }
        var result = BufferUtils.createByteBuffer(Math.multiplyExact(3, plane.capacity()));
        glReadBuffer(GL_COLOR_ATTACHMENT0);
        read(result, 0, GL_RGBA, GL_UNSIGNED_BYTE);
        glReadBuffer(GL_COLOR_ATTACHMENT1);
        read(result, 1, GL_RED_INTEGER, GL_UNSIGNED_INT);
        read(result, 2, GL_DEPTH_COMPONENT, GL_FLOAT);
        check("Render kit reference");
        return result;
    }

    private void read(ByteBuffer result, int index, int format, int type) {
        glReadPixels(0, 0, width, height, format, type, plane);
        int row = width * Integer.BYTES;
        for (int y = 0; y < height; y++) {
            result.put(index * plane.capacity() + y * row, plane, (height - 1 - y) * row, row);
        }
    }

    private static void check(String operation) {
        int error = glGetError();
        if (error != GL_NO_ERROR) { throw new IllegalStateException(operation + " OpenGL error " + error); }
    }

    @Override
    public void close() {
        if (ready) {
            glUseProgram(0);
            glDeleteProgram(program);
            glDeleteProgram(shadowProgram);
            glDeleteVertexArrays(vao);
            glDeleteBuffers(mesh);
            glDeleteBuffers(elements);
            glDeleteBuffers(placements);
            glDeleteFramebuffers(framebuffer);
            glDeleteFramebuffers(shadowFramebuffer);
            glDeleteRenderbuffers(attachments);
            glDeleteTextures(textureNames);
            glDeleteSamplers(edge);
            loaded = null;
            GL.setCapabilities(null);
            ready = false;
        }
        if (window != 0) {
            glfwDestroyWindow(window);
            window = 0;
        }
        glfwTerminate();
    }
}
