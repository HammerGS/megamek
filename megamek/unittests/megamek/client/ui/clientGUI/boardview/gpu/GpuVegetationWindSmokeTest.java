/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;

/** Measure the actual vertex outputs, including the shared gust clock and every vegetation mesh LOD. */
@Tag("on-demand")
class GpuVegetationWindSmokeTest {
    @Test
    void strongerWindMovesFasterAndBendsMoreWithoutMovingRoots() {
        var failure = new AtomicReference<Throwable>();
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try { checkClock(); checkPlants(); }
                catch (Throwable error) { failure.set(error); }
                finally { Gdx.app.exit(); }
            }
        }, GpuBoardWindow.configuration(false));
        if (failure.get() != null) { throw new AssertionError("Vegetation wind response", failure.get()); }
    }

    private static void checkClock() throws Exception {
        var terrain = new GpuTerrain();
        var phase = GpuTerrain.class.getDeclaredField("vegetationPhase");
        phase.setAccessible(true);
        try {
            float previous = 0, breeze = 0;
            for (float strength : new float[] { 0, .25f, .5f, .75f, 1 }) {
                float before = phase.getFloat(terrain);
                terrain.setWind(new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, 115));
                terrain.animate(0, List.of());
                assertEquals(before, phase.getFloat(terrain), "Changing strength must not jump gust phase");
                terrain.animate(.1f, List.of());
                float step = phase.getFloat(terrain) - before;
                assertTrue(step > previous, "Stronger wind must advance the gust faster");
                if (strength == .25f) { breeze = step; }
                if (strength == 1) { assertTrue(step > breeze * 2, "Maximum wind must be visibly faster than a breeze"); }
                previous = step;
            }
            terrain.animate(10000, List.of());
            assertTrue(phase.getFloat(terrain) >= 0 && phase.getFloat(terrain) < MathUtils.PI2,
                  "Long sessions must retain a bounded animation phase");
        } finally { terrain.dispose(); }
    }

    private static void checkPlants() {
        int grass = program(true, 1), plants = program(false, 8);
        int vao = GL30.glGenVertexArrays(), buffer = GL15.glGenBuffers();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, buffer);
        GL15.glBufferData(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 4L * Float.BYTES, GL15.GL_STREAM_READ);
        GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, buffer);
        GL11.glEnable(GL30.GL_RASTERIZER_DISCARD);
        // The ground map the grass places itself on (GpuGroundMap): everything grows there (red the meadow, alpha a
        // field's crops), on flat ground at height 0.
        int cover = texture(grass, "u_groundCover", (byte) 255), height = texture(grass, "u_groundHeight", (byte) 0);
        try {
            // Grass, wheat and maize (template parts 0 to 2) in the grass program (GpuGroundCover); reeds in their own.
            for (int kind = 0; kind <= 3; kind++) {
                boolean reeds = kind == 3;
                int shader = reeds ? plants : grass;
                GL20.glUseProgram(shader);
                Vector3 base = reeds ? new Vector3() : new Vector3(0, 0, kind);
                // A reed stands on its instance's root; grass, wheat and maize where their tile puts them
                // (terrain-grass.glsl): the first tile of a row where this part grows, its root its base in calm air.
                Vector3 root = reeds ? REED_ROOT : null;
                GL20.glUniform1f(GL20.glGetUniformLocation(shader, "u_coverPixels"), 600);
                for (int tile = 0; root == null && tile < 256; tile++) {
                    GL20.glUniform3f(GL20.glGetUniformLocation(shader, "u_coverRun"), tile, 0, 1);
                    root = sample(shader, 0, 0, base);
                }
                assertTrue(root != null, "Kind " + kind + " grows on a tile of the row");
                float previousSpan = -1;
                for (float strength : new float[] { 0, .25f, .5f, .75f, 1 }) {
                    float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
                    Vector3 calm = null;
                    for (int phase = 0; phase < 64; phase++) {
                        float gustPhase = phase * MathUtils.PI2 / 64;
                        for (int lod = 0; lod < (reeds ? 3 : 1); lod++) {
                            GL20.glUniform1f(GL20.glGetUniformLocation(shader, "u_biomeLod"), lod);
                            // Keep this tier visible without changing the tested root or wind.
                            GL20.glUniform1f(GL20.glGetUniformLocation(shader, "u_coverPixels"),
                                  !reeds || lod == 0 ? 600 : lod == 1 ? 160 : 48);
                            Vector3 foot = sample(shader, strength, gustPhase, base);
                            assertTrue(foot != null && foot.sub(root).len() < .000001f,
                                  "A gust cannot move the root at any LOD");
                            Vector3 tip = sample(shader, strength, gustPhase,
                                  reeds ? new Vector3(0, 0, 1.1f) : new Vector3(0, 1, kind));
                            assertTrue(tip != null, "The plant grows to its tip");
                            tip.sub(root);
                            assertTrue(tip.z > 0, "The centreline must stay above its support");
                            if (lod != 0) { continue; }
                            if (reeds) {
                                var middle = sample(shader, strength, gustPhase, new Vector3(0, 0, .55f));
                                assertTrue(middle.z > root.z && tip.z > middle.z - root.z,
                                      "Strong gusts must not fold sedge tips back under the leaves");
                            }
                            if (strength == 0) {
                                if (calm == null) { calm = tip; }
                                assertEquals(calm, tip, "Calm plants must stay still as time advances");
                            }
                            float angle = (float) Math.atan2(tip.x * .8f + tip.y * .6f, tip.z);
                            low = Math.min(low, angle); high = Math.max(high, angle);
                        }
                    }
                    float span = high - low;
                    assertTrue(span > previousSpan + .005f, "Angular sway must grow throughout the slider for kind " + kind);
                    previousSpan = span;
                    if (kind == 1 && strength == 1) {
                        assertTrue(span > .23f && high < 1, "A passing gust bends the ears without flattening wheat");
                    }
                    if (kind == 0 && strength == 1) {
                        assertTrue(high > 1.47f && high < 1.57f, "Maximum grass retains its nearly horizontal bend");
                    }
                }
            }
            assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
        } finally {
            GL11.glDisable(GL30.GL_RASTERIZER_DISCARD);
            GL20.glUseProgram(0);
            GL30.glBindBufferBase(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, 0);
            GL15.glBindBuffer(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0);
            GL15.glDeleteBuffers(buffer);
            GL30.glBindVertexArray(0);
            GL30.glDeleteVertexArrays(vao);
            GL11.glDeleteTextures(cover);
            GL11.glDeleteTextures(height);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL20.glDeleteProgram(grass); GL20.glDeleteProgram(plants);
        }
    }

    /** The reeds' instance root (attribute 14, terrain-biome-vegetation.glsl). */
    private static final Vector3 REED_ROOT = new Vector3(.17f, .23f, .1f);
    private static final List<Integer> SAMPLERS = List.of(GL20.GL_SAMPLER_2D, GL20.GL_SAMPLER_3D, GL20.GL_SAMPLER_CUBE,
          GL20.GL_SAMPLER_2D_SHADOW, GL30.GL_SAMPLER_2D_ARRAY, GL30.GL_SAMPLER_2D_ARRAY_SHADOW, GL31.GL_SAMPLER_BUFFER,
          GL30.GL_INT_SAMPLER_2D, GL30.GL_UNSIGNED_INT_SAMPLER_2D, GL30.GL_UNSIGNED_INT_SAMPLER_2D_ARRAY);

    private static int program(boolean grass, int units) {
        String source = """
              #version 330 core
              uniform mat4 u_projViewTrans;
              uniform mat4 u_worldTrans;
              uniform mat3 u_normalMatrix;
              layout(location = 0) in vec3 a_position;
              layout(location = 1) in vec3 a_normal;
              layout(location = 2) in vec4 a_color;
              out vec4 v_color;
              void main() {
                  vec4 pos = u_worldTrans * vec4(a_position, 1.0);
                  vec3 normal = normalize(u_normalMatrix * a_normal);
                  v_color = a_color;
                  gl_Position = pos;
              }
              """;
        // Production vegetation inherits this boundary helper from the shared light model.
        source = source.replace("void main() {", GpuShaderSource.read("color-space.glsl") + "\nvoid main() {");
        int shader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        GL20.glShaderSource(shader, grass ? GpuGroundCover.vertex(source) : GpuBiomeVegetation.vertex(source));
        GL20.glCompileShader(shader);
        assertEquals(GL11.GL_TRUE, GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS), GL20.glGetShaderInfoLog(shader));
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, shader);
        // The place the vertex stage gives the template's point; a plant that does not grow leaves it at (2, 2, 2).
        GL30.glTransformFeedbackVaryings(program, new String[] { "gl_Position" }, GL30.GL_INTERLEAVED_ATTRIBS);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(shader);
        assertEquals(GL11.GL_TRUE, GL20.glGetProgrami(program, GL20.GL_LINK_STATUS), GL20.glGetProgramInfoLog(program));
        GL20.glUseProgram(program);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "u_projViewTrans"), false, new Matrix4().val);
        for (String uniform : List.of("u_worldMetre", "u_metre", "u_levelHeight", "u_coverHexWidth", "u_grassHeight")) {
            GL20.glUniform1f(GL20.glGetUniformLocation(program, uniform), 1);
        }
        // Every share of the cover drawn; the ground map 20,000 units across, centred on the origin, its height 0.
        GL20.glUniform2f(GL20.glGetUniformLocation(program, "u_coverShare"), 1, 1);
        GL20.glUniform4f(GL20.glGetUniformLocation(program, "u_groundMap"), -10000, -10000, 1 / 20000f, 1);
        GL20.glUniform2f(GL20.glGetUniformLocation(program, "u_groundLevels"), 0, 1);
        // Each sampler on a unit of its own (samplers of two types may not share one), from `units`.
        var size = BufferUtils.createIntBuffer(1);
        var type = BufferUtils.createIntBuffer(1);
        for (int i = 0, unit = units; i < GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS); i++) {
            String name = GL20.glGetActiveUniform(program, i, size, type);
            if (SAMPLERS.contains(type.get(0))) { GL20.glUniform1i(GL20.glGetUniformLocation(program, name), unit++); }
        }
        return program;
    }

    /** A 1x1 texture of {@code value} in every channel, bound to the unit of {@code program}'s {@code sampler}. */
    private static int texture(int program, String sampler, byte value) {
        int unit = GL20.glGetUniformi(program, GL20.glGetUniformLocation(program, sampler));
        int texture = GL11.glGenTextures();
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        var pixel = BufferUtils.createByteBuffer(4);
        pixel.put(new byte[] { value, value, value, value }).flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        return texture;
    }

    /** Where the vertex stage puts {@code point} in this wind; null where the plant does not grow. */
    private static Vector3 sample(int program, float strength, float phase, Vector3 point) {
        GL20.glUniform3f(GL20.glGetUniformLocation(program, "u_wind"), .8f, .6f, strength);
        GL20.glUniform2f(GL20.glGetUniformLocation(program, "u_prevailingDirection"), .8f, .6f);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "u_vegetationPhase"), phase);
        GL20.glVertexAttrib4f(14, REED_ROOT.x, REED_ROOT.y, REED_ROOT.z, .33f);
        GL20.glVertexAttrib3f(0, point.x, point.y, point.z);
        GL20.glVertexAttrib3f(1, 0, -1, 0);
        GL20.glVertexAttrib4f(2, 1, 1, 1, 1);
        GL30.glBeginTransformFeedback(GL11.GL_POINTS);
        GL11.glDrawArrays(GL11.GL_POINTS, 0, 1);
        GL30.glEndTransformFeedback();
        float[] data = new float[4];
        GL15.glGetBufferSubData(GL30.GL_TRANSFORM_FEEDBACK_BUFFER, 0, data);
        for (float value : data) { assertTrue(Float.isFinite(value), "Non-finite vegetation shader output"); }
        return data[0] == 2 && data[1] == 2 && data[2] == 2 ? null : new Vector3(data[0], data[1], data[2]);
    }
}
