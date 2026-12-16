/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.ScreenUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Track actual colour/heat pixels through the shipping projection and advection, including rotated falls. */
@Tag("on-demand")
class GpuMagmaFlowSmokeTest {
    private static final int SIZE = 256;

    @Test
    void moltenFeaturesFollowLocalCurrentsAndAllFallsDescend() {
        var failure = new AtomicReference<Throwable>();
        var config = GpuBoardWindow.configuration(false);
        config.setWindowedMode(SIZE, SIZE);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try { checkMotion(); }
                catch (Throwable error) { failure.set(error); }
                finally { Gdx.app.exit(); }
            }
        }, config);
        if (failure.get() != null) { throw new AssertionError("Molten flow direction", failure.get()); }
    }

    private static void checkMotion() {
        var assets = new GpuAssets();
        var quad = new Mesh(true, 4, 0, new VertexAttribute(VertexAttributes.Usage.Position, 2, "a_position"));
        quad.setVertices(new float[] { -1, -1, 1, -1, -1, 1, 1, 1 });
        var shader = GpuGlsl.compile("magma-flow-motion-test", """
              in vec2 a_position;
              out vec2 v_position;
              void main() { v_position = a_position; gl_Position = vec4(a_position, 0.0, 1.0); }
              """, """
              in vec2 v_position;
              out vec4 fragColor;
              uniform vec3 u_face, u_right, u_up;
              uniform vec2 u_current;
              uniform float u_fallSpeed, u_channels;
              const float u_normalMaps = 0.0;
              """ + GpuShaderSource.magma(true) + """
              void main() {
                  vec3 world = vec3(7.0, -5.0, 3.0) + (u_right * v_position.x + u_up * v_position.y) * 6.0;
                  float shore = .4, bank;
                  vec4 sheet = u_fallSpeed > 0.0
                        ? vec4(v_position.x, -v_position.y * 6.0 / u_fallSpeed, 1.0, 1.0) : vec4(0.0);
                  if (u_channels > 0.0) {
                      sheet.y += 1.2;
                      sheet.w = abs(fract(v_position.x * 2.0 + .5) * 2.0 - 1.0);
                  }
                  float coverage;
                  Volcanic material = magmaFlowSurface(world, u_face, u_face, u_current, sheet, shore, bank, coverage);
                  // Independent channels catch a moving heat layer detached from the visible cooling skin.
                  fragColor = vec4(material.albedo.r, material.heat.x, coverage, 1.0);
                  if (u_channels > 0.0) {
                      fragColor.r = .4 + .4 * magmaRim(sheet.x, sheet.y - u_magmaTime, sheet.w, 0.0);
                  }
              }
              """);
        try {
            var maps = assets.fullSizeMaps();
            assertNotNull(maps, "Use the shipped lava maps");
            maps.data().bind(0); maps.color().bind(2);
            shader.bind();
            shader.setUniformi("u_fullSizeData", 0);
            shader.setUniformi("u_fullSizeColor", 2);
            float[] layers = GpuAssets.magmaLayers(true);
            shader.setUniformf("u_magmaLayers", layers[0], layers[1], layers[2], layers[3]);
            float[] crust = GpuAssets.magmaLayers(false);
            shader.setUniformf("u_magmaCrustLayers", crust[0], crust[1], crust[2]);
            shader.setUniformi("u_magmaOcean", 1);
            shader.setUniformf("u_magmaOceanScale", 0);
            shader.setUniformf("u_metre", 1);
            shader.setUniformf("u_magmaCoverage", assets.coverage(GpuAssets.magmaName(true)));
            Gdx.gl.glViewport(0, 0, SIZE, SIZE);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            for (int direction = 0; direction < 6; direction++) {
                double angle = direction * Math.PI / 3;
                float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
                shader.setUniformf("u_face", Vector3.Z);
                shader.setUniformf("u_right", Vector3.X);
                shader.setUniformf("u_up", Vector3.Y);
                shader.setUniformf("u_current", .025f * x, .025f * y);
                assertMotion(shader, quad, x, y, "river direction " + direction);
                for (float steepness : new float[] { .65f, 1f }) {
                    // World Z is screen up on the fall; a back face uses the same physical downhill direction.
                    var face = new Vector3(x * steepness, y * steepness,
                          (float) Math.sqrt(1 - steepness * steepness));
                    var right = new Vector3(-y, x, 0);
                    var up = new Vector3(face).crs(right);
                    shader.setUniformf("u_right", right);
                    shader.setUniformf("u_up", up);
                    for (int side : new int[] { 1, -1 }) {
                        shader.setUniformf("u_face", new Vector3(face).scl(side));
                        assertMotion(shader, quad, 0, -1, "fall " + direction + "/" + steepness + "/" + side);
                    }
                }
            }
            // A hanging sheet has a travel-time coordinate. Increasing speed packs flight times closer.
            for (int speed : new int[] { 3, 6 }) {
                shader.setUniformf("u_fallSpeed", speed);
                assertEquals(speed * .1 * SIZE / 12, assertMotion(shader, quad, 0, -1, "sheet " + speed, 1.3f), .6);
            }
            checkSplits(shader, quad);
            shader.setUniformf("u_fallSpeed", 0);
            shader.setUniformf("u_face", Vector3.Z);
            shader.setUniformf("u_right", Vector3.X);
            shader.setUniformf("u_up", Vector3.Y);
            // The 12 m view resolves six different speeds in an accelerating reach. Fixed-speed layers
            // previously locked several adjacent currents to the same screen displacement.
            for (int pixels = 2; pixels <= 7; pixels++) {
                float speed = pixels * 12f / SIZE / .1f;
                shader.setUniformf("u_current", speed / 96, 0);
                assertEquals(pixels, assertMotion(shader, quad, 1, 0, "speed ramp " + pixels, 2.1f), .6,
                      "The crust and melt must accelerate with the local current");
            }
            assertIntactTransport(shader, quad);
            assertNoStationaryPulse(shader, quad);
            assertSkinResponse(shader, quad);
            shader.setUniformf("u_current", .025f, 0);
            byte[] start = render(shader, quad, .17f);
            for (float time : new float[] { 1.17f, 2.57f, 4.17f, 8.17f, 12.17f }) {
                assertTrue(difference(start, render(shader, quad, time)) > 3,
                      "The material must advance, not repeat a stationary short loop at " + time);
            }
            // The old handoff moved downstream in short pairs, yet the same patches returned every 1.4 s.
            // Compare several starting times. A longer trip should not bring the river back to its starting image.
            double halfPeriod = 0, period = 0;
            for (int step = 0; step < 12; step++) {
                float time = .17f + step * 1.07f;
                assertMotion(shader, quad, 1, 0, "sustained river at " + step, time);
                byte[] before = render(shader, quad, time);
                halfPeriod += difference(before, render(shader, quad, time + .7f));
                period += difference(before, render(shader, quad, time + 1.4f));
            }
            assertTrue(period > .9 * halfPeriod, "Periodic return of the river texture: " + period / halfPeriod);
            double largestJump = 0;
            for (int step = 0; step < 160; step++) {
                float time = step * .05f;
                largestJump = Math.max(largestJump,
                      difference(render(shader, quad, time), render(shader, quad, time + .001f)));
            }
            System.out.println("Largest 1 ms material change across 8 seconds: " + largestJump);
            assertTrue(largestJump < .8, "Continuous flow must not flash the material: " + largestJump);

            // Two nearby slow currents differ by less than a centimetre per second. Scaling a texture
            // jump by local speed used to sweep many texels between them, drawing rings around still spots.
            shader.setUniformf("u_current", .003f, 0);
            byte[] weak = render(shader, quad, 5.6f);
            shader.setUniformf("u_current", .0031f, 0);
            double shear = difference(weak, render(shader, quad, 5.6f));
            assertTrue(shear < 3, "A small change in current must preserve neighbouring features: " + shear);
            shader.setUniformf("u_current", 0, 0);
            assertArrayEquals(render(shader, quad, .17f), render(shader, quad, 12.27f),
                  "A closed pool has convection from its wave field, not an invented global current");
            var ocean = new GpuOcean(true);
            try {
                byte[] previous = null;
                for (int step = 0; step < 9; step++) {
                    float time = .17f + step;
                    byte[] now = renderPool(shader, quad, ocean, maps, time);
                    if (step == 0) {
                        // Hold the FFT fixed and translate the river. Its eddies must travel with the skin.
                        assertIntactTransport(shader, quad);
                        shader.setUniformf("u_current", 0, 0);
                    }
                    if (previous != null) {
                        double change = difference(previous, now);
                        System.out.println("Zero-current pool at " + time + " mean material change: " + change);
                        assertTrue(change > 6, "Both the skin and melt must visibly circulate in a still pool");
                    }
                    assertArrayEquals(now, render(shader, quad, time), "Rendering another view cannot advance the pool");
                    double delta = difference(now, renderPool(shader, quad, ocean, maps, time + 1f / 60));
                    assertTrue(delta < 3, "Pool detail must move continuously over a single frame: " + delta);
                    previous = now;
                }
            } finally { ocean.dispose(); }
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally { shader.dispose(); quad.dispose(); assets.dispose(); }
    }

    private static void assertIntactTransport(ShaderProgram shader, Mesh quad) {
        // Follow one patch well inside a single parcel's lifetime. With no change in waves or velocity,
        // the hot seams and rock must translate together, even across the nonlinear texture warp.
        int travel = 40;
        shader.setUniformf("u_current", travel * 12f / SIZE / .8f / 96, 0);
        byte[] first = render(shader, quad, .25f), moved = render(shader, quad, 1.05f);
        double maxDrift = 0;
        for (int channel = 0; channel < 2; channel++) {
            long error = 0;
            for (int y = 96; y < 160; y++) {
                for (int x = 96; x < 160; x++) {
                    int index = (y * SIZE + x) * 4 + channel;
                    error += Math.abs((first[index] & 255) - (moved[index + travel * 4] & 255));
                }
            }
            double drift = error / (64.0 * 64);
            System.out.println("Transport error over 40 pixels, channel " + channel + ": " + drift);
            maxDrift = Math.max(maxDrift, drift);
        }
        assertTrue(maxDrift < 1, "Constant flow must carry intact features: " + maxDrift);
    }

    /** A new texture can still soften in the same spot on every handoff. Subtract actual downstream
     * travel first, then compare the local changes at the former 3.6 s cadence over four cycles. */
    private static void assertNoStationaryPulse(ShaderProgram shader, Mesh quad) {
        int travel = 4, steps = 45;
        float dt = .08f;
        shader.setUniformf("u_current", travel * 12f / SIZE / dt / 96, 0);
        double[] previous = new double[steps * 64];
        double sum = 0, squares = 0, pairs = 0;
        byte[] before = render(shader, quad, .17f);
        for (int step = 0; step < 4 * steps; step++) {
            byte[] after = render(shader, quad, .17f + (step + 1) * dt);
            for (int patch = 0; patch < 64; patch++) {
                int left = patch % 8 * 31, bottom = patch / 8 * 32;
                int change = 0;
                for (int y = bottom; y < bottom + 32; y++) {
                    for (int x = left; x < left + 31; x++) {
                        int at = (y * SIZE + x) * 4 + 1;
                        change += Math.abs((before[at] & 255) - (after[at + travel * 4] & 255));
                    }
                }
                int slot = step % steps * 64 + patch;
                sum += change;
                squares += (double) change * change;
                pairs += previous[slot] * change;
                previous[slot] = change;
            }
            before = after;
        }
        double mean = sum / (4 * previous.length);
        double variance = squares / (4 * previous.length) - mean * mean;
        double repeat = (pairs / (3 * previous.length) - mean * mean) / variance;
        System.out.println("Downstream heat change correlation at 3.6 s: " + repeat);
        assertTrue(Math.abs(repeat) < .20, "Texture transitions pulse in place: " + repeat);
    }

    private static void assertSkinResponse(ShaderProgram shader, Mesh quad) {
        // The centre of the view is x = 7 m. At the reference instant, vary only the current
        // feeding that patch. Stretch should expose more melt, and compression should cover it.
        shader.setUniformf("u_current", 50f / (127 * 16), 0);
        shader.setUniformi("u_magmaField", 3);
        double stretched = exposedHeat(shader, quad, 35);
        double steady = exposedHeat(shader, quad, 50);
        double compressed = exposedHeat(shader, quad, 65);
        shader.setUniformf("u_magmaFieldMap", 0, 0, 0, 0);
        System.out.println("Exposed heat under stretch, steady flow and compression: "
              + stretched + ", " + steady + ", " + compressed);
        assertTrue(stretched > steady + 1 && steady > compressed + 1, "Crust must respond to changing current");
    }

    private static double exposedHeat(ShaderProgram shader, Mesh quad, int inflow) {
        // Texel centres at 5, 7 and 9 metres. Use the board's signed current format and linear sampler.
        byte[] pixels = { -1, 0, (byte) (128 + inflow), -128, -1, 0, (byte) 178, -128, -1, 0, (byte) 178, -128 };
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE3);
        var field = GpuWaterShader.Field.upload(new WaterField(3, 1, 2, 2, 0, pixels, null), false);
        try {
            field.texture.bind(3);
            shader.setUniformf("u_magmaFieldMap", field.scaleX, field.scaleY, field.offsetX, field.offsetY);
            byte[] frame = render(shader, quad, 0);
            long heat = 0;
            for (int y = 96; y < 160; y++) {
                for (int x = 112; x < 144; x++) {
                    heat += frame[(y * SIZE + x) * 4 + 1] & 255;
                }
            }
            return heat / (32.0 * 64);
        } finally {
            field.dispose();
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        }
    }

    private static byte[] renderPool(ShaderProgram shader, Mesh quad, GpuOcean ocean, GpuAssets.MaterialArrays maps,
          float time) {
        ocean.update(time, Vector3.Zero, BoardAtmosphere.STANDARD_GRAVITY);
        assertNotNull(ocean.texture(), "Use the real FFT in zero-current pools");
        maps.data().bind(0); maps.color().bind(2);
        ocean.texture().bind(1);
        shader.bind();
        shader.setUniformf("u_magmaOceanScale", 1f / GpuOcean.LAVA_PATCH);
        return render(shader, quad, time);
    }

    private static void assertMotion(ShaderProgram shader, Mesh quad, float x, float y, String description) {
        assertMotion(shader, quad, x, y, description, .17f);
    }

    private static double assertMotion(ShaderProgram shader, Mesh quad, float x, float y, String description, float time) {
        byte[] before = render(shader, quad, time), after = render(shader, quad, time + .1f);
        double displacement = 0;
        for (int channel = 0; channel < 2; channel++) {
            int bestX = 0, bestY = 0;
            double bestError = Double.POSITIVE_INFINITY;
            // Find the displacement of texture features, independently of the shader's UV/rotation conventions.
            for (int dy = -16; dy <= 16; dy++) {
                for (int dx = -16; dx <= 16; dx++) {
                    double error = 0;
                    for (int row = 32; row < SIZE - 32; row += 3) {
                        for (int col = 32; col < SIZE - 32; col += 3) {
                            int first = before[(row * SIZE + col) * 4 + channel] & 255;
                            int second = after[((row + dy) * SIZE + col + dx) * 4 + channel] & 255;
                            error += (first - second) * (first - second);
                        }
                    }
                    if (error < bestError) { bestError = error; bestX = dx; bestY = dy; }
                }
            }
            double distance = Math.hypot(bestX, bestY);
            displacement += distance;
            System.out.println(description + " channel " + channel + " motion: " + bestX + ", " + bestY);
            assertTrue(distance >= 2, description + " must visibly transport its texture");
            assertTrue((bestX * x + bestY * y) / distance > .85,
                  description + " must carry colour and heat downstream; got " + bestX + ", " + bestY);
        }
        return displacement / 2;
    }

    private static double difference(byte[] first, byte[] second) {
        long sum = 0;
        for (int i = 0; i < first.length; i += 4) {
            sum += Math.abs((first[i] & 255) - (second[i] & 255));
            sum += Math.abs((first[i + 1] & 255) - (second[i + 1] & 255));
        }
        return sum / (first.length / 2.0);
    }

    private static void checkSplits(ShaderProgram shader, Mesh quad) {
        shader.setUniformf("u_channels", 1);
        int center = (SIZE / 2 * SIZE + SIZE / 2) * 4 + 2;
        int narrowest = SIZE, widest = 0;
        for (int step = 0; step < 32; step++) {
            byte[] frame = render(shader, quad, step * .25f);
            byte[] later = render(shader, quad, step * .25f + .125f);
            int gap = 0;
            for (int x = -SIZE / 8; x < SIZE / 8; x++) {
                int at = center + x * 4;
                if ((frame[at] & 255) < 128) { gap++; }
                // Splash launches use the same bulk flow, before the fragment texture frays its edge.
                float across = (2f * x + 1) / SIZE;
                float time = 1.2f - 1f / SIZE - step * .25f;
                float rim = GpuWaterfall.lavaRim(across, time, 4 * Math.abs(across));
                assertEquals(.4f + .4f * rim, (frame[at - 2] & 255) / 255f, .005f);
                // At 6 m/s the same opening moves down 1/16 of the 12 m view in 1/8 second.
                assertEquals(frame[at] & 255, later[at - SIZE / 16 * SIZE * 4] & 255, 2);
            }
            narrowest = Math.min(narrowest, gap);
            widest = Math.max(widest, gap);
        }
        assertEquals(0, narrowest, "Adjacent streams must rejoin");
        assertTrue(widest > SIZE / 16, "The same streams must open a visible gap");
        shader.setUniformf("u_channels", 0);
    }

    private static byte[] render(ShaderProgram shader, Mesh quad, float time) {
        shader.setUniformf("u_magmaTime", time);
        quad.render(shader, GL20.GL_TRIANGLE_STRIP);
        return ScreenUtils.getFrameBufferPixels(0, 0, SIZE, SIZE, false);
    }
}
