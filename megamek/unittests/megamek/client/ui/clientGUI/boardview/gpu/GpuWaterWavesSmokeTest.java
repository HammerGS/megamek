/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.lwjgl.opengl.GL11;

@Tag("on-demand")
class GpuWaterWavesSmokeTest {
    private static final int SIZE = GpuOcean.SIZE, TEXELS = SIZE * SIZE;
    private static final float FRAME = 1 / 60f;
    /** Half a minute: whitecaps settle on their cover within about fifteen seconds of a change of wind. */
    private static final int FOAM_FRAMES = 1800;

    @Test
    void halfPrecisionTransformMatchesIndependentDoublePrecisionDft() {
        run(ocean -> {
            double[][] trigonometry = GpuOceanTest.trigonometry();
            var checks = new ArrayList<Executable>();
            for (float gravity : new float[] { .0981f, 9.81f, 98.1f }) {
                for (float strength : new float[] { 0, .5f, 1 }) {
                    // Release prior wind transitions: each reference describes the spectrum actually being drawn.
                    ocean.dispose();
                    float time = 1.25f;
                    ocean.update(time, new Vector3(.8f, .6f, strength), gravity);
                    assertNotNull(ocean.spectrum());
                    float[] spectrum = read(ocean.spectrum());
                    for (int cascade = 0; cascade < GpuOcean.PATCHES.length; cascade++) {
                        double choppiness = cascade == 0 ? 1 + .8f * strength : cascade == 1 ? 1.1f : .6f;
                        var fields = GpuOceanTest.referenceFields(spectrum, cascade, time, gravity, trigonometry);
                        var expected = GpuOceanTest.finishSurface(fields, cascade, choppiness);
                        String label = "gravity " + gravity + " wind " + strength + " cascade " + cascade;
                        float[] actual = read(ocean.waves(cascade));
                        float[] shape = cascade == 0 ? read(ocean.displacement()) : null;
                        int at = cascade;
                        Budget calm = calmTail(strength, cascade) ? whiteNoise(spectrum, cascade, time, gravity) : null;
                        checks.add(() -> checkPrecision(label, expected, actual, shape, calm != null ? calm
                              : crest(gravity, strength, at) ? halfStores(label, expected, fields, at, choppiness)
                              : LIMITS));
                    }
                }
            }
            checks.add(() -> assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError()));
            assertAll("All 27 representative FFT fields", checks);
        });
    }

    @Test
    void halfPrecisionHighFrequencySlopesMatchTheKnownSpectrum() {
        run(ocean -> {
            var wind = new Vector3(.8f, .6f, .5f);
            ocean.update(0, wind, 9.81f);
            int[][] modes = { { 25, 0 }, { 0, 25 }, { 17, 19 } };
            float[] input = new float[TEXELS * GpuOcean.PATCHES.length * 4];
            for (int cascade = 0; cascade < modes.length; cascade++) {
                GpuOceanTest.addMode(input, cascade, modes[cascade][0], modes[cascade][1],
                      GpuOcean.PATCHES[cascade] / SIZE * .125f);
            }
            var buffer = BufferUtils.newFloatBuffer(input.length);
            buffer.put(input).flip();
            ocean.spectrum().bind(0);
            // The existing RGBA16F seed target; no new target, format or production injection hook.
            GL11.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, 0, SIZE * modes.length, SIZE,
                  GL20.GL_RGBA, GL20.GL_FLOAT, buffer);
            assertArrayEquals(input, read(ocean.spectrum()), "The binary amplitudes must survive seed storage exactly");
            float time = 1.25f;
            ocean.update(time, wind, 9.81f);
            assertArrayEquals(input, read(ocean.spectrum()), "The steady wind must use the injected spectrum");
            double[][] trigonometry = GpuOceanTest.trigonometry();
            var checks = new ArrayList<Executable>();
            for (int cascade = 0; cascade < modes.length; cascade++) {
                double choppiness = cascade == 0 ? 1.4f : cascade == 1 ? 1.1f : .6f;
                var expected = GpuOceanTest.referenceSurface(input, cascade, time, 9.81f, choppiness, trigonometry);
                String label = "known mode (" + modes[cascade][0] + "," + modes[cascade][1] + ") cascade " + cascade;
                float[] actual = read(ocean.waves(cascade));
                float[] shape = cascade == 0 ? read(ocean.displacement()) : null;
                checks.add(() -> checkPrecision(label, expected, actual, shape, LIMITS));
            }
            checks.add(() -> assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError()));
            assertAll("All three controlled FFT fields", checks);
        });
    }

    @Test
    void lowGravityCrestPrecisionSeparatesTransformAndFinishError() {
        run(ocean -> {
            String renderer = Gdx.gl.glGetString(GL20.GL_RENDERER);
            System.out.println("FFT precision renderer: " + renderer);
            String expectedRenderer = System.getProperty("megamek.gpu.expectedRenderer");
            if (expectedRenderer != null) { assertEquals(expectedRenderer, renderer); }
            double[][] trigonometry = GpuOceanTest.trigonometry();
            var checks = new ArrayList<Executable>();
            for (float strength : new float[] { .5f, 1 }) {
                ocean.dispose();
                float time = 1.25f, gravity = .0981f;
                ocean.update(time, new Vector3(.8f, .6f, strength), gravity);
                assertNotNull(ocean.spectrum());
                double choppiness = 1 + .8f * strength;
                // The actual stored h0 is common to both paths: initial seed-generation/half-storage error is excluded.
                float[] spectrum = read(ocean.spectrum());
                double[][] fields = GpuOceanTest.referenceFields(spectrum, 0, time, gravity, trigonometry);
                var reference = GpuOceanTest.finishSurface(fields, 0, choppiness);
                double[][] work = finalWorkFields(ocean, 0);
                var reconstructed = GpuOceanTest.finishSurface(work, 0, choppiness);
                float[] actual = read(ocean.waves(0)), shape = read(ocean.displacement());
                savePrecisionFields(strength, time, gravity, (float) choppiness, spectrum, work, actual, shape);
                String label = "low-gravity wind " + strength;
                checks.add(() -> {
                    // The one-store errors give the complete path's budget (#halfStores); the other stage errors
                    // are diagnostic.
                    var budget = halfStores(label, reference, fields, 0, choppiness);
                    comparePrecision(label + " upstream: DFT vs work reconstructed in double",
                          reference, reconstructed, null, null);
                    comparePrecision(label + " finish: double reconstruction vs GPU finish",
                          reconstructed, measuredSurface(actual), shape, null);
                    checkPrecision(label + " complete path", reference, actual, shape, budget);
                });
            }
            checks.add(() -> assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError()));
            assertAll("Both compressed low-gravity crest cases", checks);
        });
    }

    /** Retain the existing readbacks before assertions, so later numerical isolation needs no repeat GPU run. */
    private static void savePrecisionFields(float strength, float time, float gravity, float choppiness,
          float[] spectrum, double[][] work, float[] actual, float[] shape) {
        Path path = Path.of(System.getProperty("megamek.gpu.screenshots", "build/gpu-board-review"),
              "ocean-precision", "low-gravity-wind-" + strength + ".bin");
        try {
            Files.createDirectories(path.getParent());
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
                // OCN1, big endian: size/cascades, patch/time/gravity/wind/choppiness, then length-prefixed arrays.
                out.writeInt(0x4f434e31);
                out.writeInt(SIZE);
                out.writeInt(GpuOcean.PATCHES.length);
                for (float value : new float[] { GpuOcean.PATCHES[0], time, gravity, strength, choppiness }) {
                    out.writeFloat(value);
                }
                for (float[] values : new float[][] { spectrum, actual, shape }) {
                    out.writeInt(values.length);
                    for (float value : values) { out.writeFloat(value); }
                }
                // Centered fields: every value came from binary16 and remains exact in float32.
                for (double[] values : work) {
                    out.writeInt(values.length);
                    for (double value : values) { out.writeFloat((float) value); }
                }
            }
            System.out.println("FFT native fields: " + path.toAbsolutePath());
        } catch (IOException error) { throw new AssertionError("Save actual FFT precision inputs", error); }
    }

    /** Borrow only the existing final RGBA16F work texture; the ocean retains all resource ownership. */
    private static double[][] finalWorkFields(GpuOcean ocean, int cascade) {
        try {
            var field = GpuOcean.class.getDeclaredField("work");
            field.setAccessible(true);
            var work = (FrameBuffer[]) field.get(ocean);
            assertEquals(2, work.length);
            // simulate starts in work[0]; its two axes each run log2(SIZE) ping-pong passes, ending in work[0].
            Texture texture = work[0].getColorBufferTexture();
            assertEquals(SIZE * GpuOcean.PATCHES.length, texture.getWidth());
            assertEquals(SIZE, texture.getHeight());
            texture.bind(0);
            assertEquals(GL30.GL_RGBA16F,
                  GL11.glGetTexLevelParameteri(GL20.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT));
            float[] values = read(texture);
            double[][] fields = new double[3][TEXELS];
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    int source = (y * texture.getWidth() + cascade * SIZE + x) * 4;
                    int sign = ((x + y) & 1) == 0 ? 1 : -1;
                    // oceanSample removes frequency centering; RGB are height, displacement X, displacement Y.
                    for (int channel = 0; channel < fields.length; channel++) {
                        fields[channel][y * SIZE + x] = sign * (double) values[source + channel];
                    }
                }
            }
            return fields;
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Read the existing final FFT work texture", error);
        }
    }

    private static GpuOceanTest.Surface measuredSurface(float[] actual) {
        double[] height = new double[TEXELS], slopeX = new double[TEXELS], slopeY = new double[TEXELS];
        for (int p = 0; p < TEXELS; p++) {
            height[p] = actual[p * 4 + 2];
            slopeX[p] = actual[p * 4];
            slopeY[p] = actual[p * 4 + 1];
        }
        return new GpuOceanTest.Surface(height, slopeX, slopeY, null);
    }

    /** Relative RMS errors of height and of vector slope, and the normals' RMS and largest error in degrees. */
    private record Budget(double height, double slope, double normalRms, double normalMax) {
        Budget max(Budget other) {
            return new Budget(Math.max(height, other.height), Math.max(slope, other.slope),
                  Math.max(normalRms, other.normalRms), Math.max(normalMax, other.normalMax));
        }
    }

    /** Predeclared quality limits: keep the old height budget, apply it to slopes, and bound local normal errors. */
    private static final Budget LIMITS = new Budget(.01, .01, .25, 1);

    /*
     * Two cases cannot meet LIMITS through the RGBA16F transform, which the user kept on 2026-12-03 (water as it is,
     * cheap over exact). Their limits are derived from binary16, an 11-bit significand: each store rounds a value to
     * within 2^-11 of itself to nearest, 2^-10 toward zero. Neither is ever stricter than LIMITS.
     */

    /** Low gravity's first cascade under wind: its folded crests take a texel's slope far past its neighbours'. */
    private static boolean crest(float gravity, float wind, int cascade) {
        return cascade == 0 && gravity < 1 && wind > 0;
    }

    /** A calm sea's finest cascade, which holds only the swell's faint tail. */
    private static boolean calmTail(float wind, int cascade) {
        return cascade == 2 && wind == 0;
    }

    /**
     * A calm tail's slope limit. Each of the {@link #STORES} rounds every value relative to itself, toward zero at
     * worst: noise of 2^-10 of the field's energy, which the transform spreads evenly over its modes. The slope weighs
     * each mode by k^2, the swell's energy sits at small k: relative slope error 2^-10 sqrt(16) sqrt(mean k^2 / k_e^2),
     * k_e^2 the field's energy-weighted k^2 (sum k^2 |h|^2 / sum |h|^2). The other limits stay those of LIMITS.
     */
    private static Budget whiteNoise(float[] spectrum, int cascade, float time, float gravity) {
        double[][] modes = GpuOceanTest.heightSpectrum(spectrum, cascade, time, gravity);
        double energy = 0, weighted = 0, k2s = 0;
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int p = y * SIZE + x;
                double kx = GpuOceanTest.waveNumber(x, cascade), ky = GpuOceanTest.waveNumber(y, cascade);
                double k2 = kx * kx + ky * ky;
                double h2 = modes[0][p] * modes[0][p] + modes[1][p] * modes[1][p];
                energy += h2;
                weighted += k2 * h2;
                k2s += k2;
            }
        }
        double slope = Math.scalb(1.0, -10) * Math.sqrt(STORES * (k2s / TEXELS) / (weighted / energy));
        return LIMITS.max(new Budget(0, slope, 0, 0));
    }

    /** A frame's RGBA16F stores of a field: the spectrum, 2 x 7 butterfly passes (SIZE 128), the finish. */
    private static final int STORES = 16;

    /**
     * A crest's limits. One store rounds each value to binary16 over the value's own range: its error is that of the
     * ideal transform stored once in half floats (GpuOceanTest#halfFields), the worse of rounding to nearest-even and
     * toward zero, which the crest's fold amplifies. Each of the {@link #STORES} adds such a rounding, independently,
     * so the errors add in quadrature: every limit is sqrt(16) = 4 times the one store's error.
     */
    private static Budget halfStores(String label, GpuOceanTest.Surface reference, double[][] fields, int cascade,
          double choppiness) {
        Budget once = null;
        for (boolean towardZero : new boolean[] { false, true }) {
            var stored = GpuOceanTest.finishSurface(GpuOceanTest.halfFields(fields, towardZero), cascade, choppiness);
            var errors = comparePrecision(label + " ideal DFT with final spatial half store, "
                  + (towardZero ? "toward-zero model" : "nearest-even model"), reference, stored, null, null);
            once = once == null ? errors : once.max(errors);
        }
        double stores = Math.sqrt(STORES);
        return LIMITS.max(new Budget(0, stores * once.slope(), stores * once.normalRms(), stores * once.normalMax()));
    }

    /** Compares identical spatial discretization, isolating numerical precision from the stencil's approximation. */
    private static void checkPrecision(String label, GpuOceanTest.Surface expected, float[] actual, float[] shape,
          Budget budget) {
        comparePrecision(label, expected, measuredSurface(actual), shape, budget);
    }

    /** The errors, printed; held to {@code budget} where one is given (none: a diagnostic stage). */
    private static Budget comparePrecision(String label, GpuOceanTest.Surface expected, GpuOceanTest.Surface actual,
          float[] shape, Budget budget) {
        double heightError = 0, heightEnergy = 0, slopeError = 0, slopeEnergy = 0, angles = 0, maxAngle = 0;
        int worst = 0;
        for (int p = 0; p < TEXELS; p++) {
            assertTrue(Double.isFinite(actual.height()[p]) && Double.isFinite(actual.slopeX()[p])
                  && Double.isFinite(actual.slopeY()[p]), "Half-float transform must remain finite");
            double delta = actual.height()[p] - expected.height()[p];
            heightError += delta * delta;
            heightEnergy += expected.height()[p] * expected.height()[p];
            double dx = actual.slopeX()[p] - expected.slopeX()[p], dy = actual.slopeY()[p] - expected.slopeY()[p];
            slopeError += dx * dx + dy * dy;
            slopeEnergy += expected.slopeX()[p] * expected.slopeX()[p] + expected.slopeY()[p] * expected.slopeY()[p];
            double angle = GpuOceanTest.normalAngle(actual.slopeX()[p], actual.slopeY()[p],
                  expected.slopeX()[p], expected.slopeY()[p]);
            angles += angle * angle;
            if (angle > maxAngle) { maxAngle = angle; worst = p; }
        }
        double heightRms = Math.sqrt(heightError / Math.max(heightEnergy, 1e-20));
        double slopeRms = Math.sqrt(slopeError / Math.max(slopeEnergy, 1e-20));
        double angularRms = Math.sqrt(angles / TEXELS);
        System.out.printf(java.util.Locale.ROOT,
              "FFT %s relative height RMS %.6f slope RMS %.6f normal RMS %.6f max %.6f degrees%n",
              label, heightRms, slopeRms, angularRms, maxAngle);
        // Only cascade zero exports compression: 1 - compression is its Jacobian clamped to [0,1], not the raw value.
        System.out.printf(java.util.Locale.ROOT,
              "FFT %s worst texel (%d,%d) reference slope (%.9f,%.9f) compared slope (%.9f,%.9f) "
                    + "reference Jacobian %.9f compared Jacobian %.9f GPU Jacobian[0,1] %.9f (NaN means unavailable)%n",
              label, worst % SIZE, worst / SIZE, expected.slopeX()[worst], expected.slopeY()[worst],
              actual.slopeX()[worst], actual.slopeY()[worst], expected.jacobian()[worst],
              actual.jacobian() == null ? Double.NaN : actual.jacobian()[worst],
              shape == null ? Double.NaN : 1 - shape[worst * 4 + 3]);
        var errors = new Budget(heightRms, slopeRms, angularRms, maxAngle);
        if (budget == null) { return errors; }
        assertAll(label + " (limits " + budget + ")",
              () -> assertTrue(heightRms < budget.height(),
                    "Wave-height RMS error must stay below " + budget.height() + ": " + heightRms),
              () -> assertTrue(slopeRms < budget.slope(),
                    "Vector-slope RMS error must stay below " + budget.slope() + ": " + slopeRms),
              () -> assertTrue(angularRms < budget.normalRms(),
                    "Normal angular RMS must stay below " + budget.normalRms() + " degrees: " + angularRms),
              () -> assertTrue(errors.normalMax() < budget.normalMax(),
                    "Every normal must stay within " + budget.normalMax() + " degrees: " + errors.normalMax()));
        return errors;
    }

    @Test
    void calmWaterRetainsSwellWithoutDirectionalShortChop() {
        run(ocean -> {
            var calm = new Vector3(.8f, .6f, 0);
            float time = run(ocean, 0, calm, 1);
            float[] calmSurface = read(ocean.waves(0));
            double swell = variance(calmSurface, 2);
            double quiet = slopeVariance(read(ocean.waves(2)));
            time = run(ocean, time, calm, 60);
            assertFalse(Arrays.equals(calmSurface, read(ocean.waves(0))), "Residual swell keeps moving in still air");
            time = settle(ocean, time, new Vector3(.8f, .6f, .25f));
            double breeze = slopeVariance(read(ocean.waves(2)));
            assertTrue(swell > .001, "Open water keeps gentle residual swell");
            assertTrue(quiet < breeze * .02, "Calm short-wave power must be small: " + quiet + " vs " + breeze);
            time = settle(ocean, time, calm);
            double settled = slopeVariance(read(ocean.waves(2)));
            assertTrue(settled < breeze * .02, "Short chop must also subside after the wind stops: " + settled);
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        });
    }

    private static double slopeVariance(float[] pixels) {
        return variance(pixels, 0) + variance(pixels, 1);
    }

    @Test
    void cascadesDescribeOneMovingSeaWithSharpCrestsAndFoamOnThem() {
        run(ocean -> {
            float time = run(ocean, 0, new Vector3(.8f, .6f, 0), 1);
            assertNotNull(ocean.displacement(), "Real displacement must compile and attach, not silently fall back");
            double calm = variance(read(ocean.displacement()), 2);
            time = settle(ocean, time, new Vector3(.8f, .6f, .5f));
            double breeze = variance(read(ocean.displacement()), 2);
            // Whitecaps take longer than the waves to settle on the cover the wind calls for.
            time = run(ocean, time, new Vector3(.8f, .6f, .5f), FOAM_FRAMES);
            assertEquals(GpuOcean.foamCover(.5f), whitecaps(ocean), .015, "A moderate wind whitens its share of the sea");
            time = settle(ocean, time, new Vector3(.8f, .6f, 1));
            time = run(ocean, time, new Vector3(.8f, .6f, 1), FOAM_FRAMES);
            assertEquals(GpuOcean.FOAM_COVERAGE, whitecaps(ocean), .03, "A gale keeps the configured whitecap cover");
            float[] shape = read(ocean.displacement()), swell = read(ocean.waves(0));
            double gale = variance(shape, 2);
            // Heights come out in metres: four standard deviations of the longest cascade.
            assertTrue(4 * Math.sqrt(calm) > .15 && 4 * Math.sqrt(calm) < .5, "Calm swell " + 4 * Math.sqrt(calm));
            assertTrue(4 * Math.sqrt(breeze) > 1.2 && 4 * Math.sqrt(breeze) < 2.6, "Breeze " + 4 * Math.sqrt(breeze));
            // A full gale is drawn to the configured height: its tallest waves are about 1.6 significant heights.
            double target = GpuOcean.MAX_WAVE_HEIGHT / 1.6;
            assertEquals(target, 4 * Math.sqrt(gale), target * .15, "Gale significant height");
            double crests = 0, troughs = 0;
            int crestCount = 0, troughCount = 0;
            for (int i = 0; i < TEXELS; i++) {
                for (int channel = 0; channel < 4; channel++) {
                    assertTrue(Float.isFinite(shape[i * 4 + channel]) && Float.isFinite(swell[i * 4 + channel]));
                }
                assertEquals(shape[i * 4 + 2], swell[i * 4 + 2], .001, "Crest light must follow the displaced height");
                float height = shape[i * 4 + 2], compression = shape[i * 4 + 3];
                if (height > 0) { crests += compression; crestCount++; } else { troughs += compression; troughCount++; }
            }
            // Choppy displacement gathers the surface into crests and spreads it through troughs.
            assertTrue(crests / crestCount > troughs / troughCount + .02, "Crests, not troughs, are sharp");
            for (int cascade = 1; cascade < GpuOcean.PATCHES.length; cascade++) {
                assertTrue(variance(read(ocean.waves(cascade)), 0) > 0, "Every cascade carries slopes");
            }
            assertConjugates(read(ocean.spectrum()));
            float[] before = read(ocean.displacement());
            time = run(ocean, time, new Vector3(.8f, .6f, 1), 30);
            double movement = 0;
            float[] later = read(ocean.displacement());
            for (int i = 2; i < later.length; i += 4) { movement += Math.abs(later[i] - before[i]); }
            assertTrue(movement > 1, "The surface evolves; it cannot be a static normal texture");
        });
    }

    @Test
    void aChangeOfWindReshapesTheSeaWithoutAJumpAndItsWavesTravelDownwind() {
        run(ocean -> {
            var east = new Vector3(1, 0, 1);
            float time = settle(ocean, run(ocean, 0, east, 1), east);
            // Travelling waves obey dh/dt = -c dh/dx: with wind along +x, a rising surface lies where it slopes down
            // toward +x, so the product sums negative. Waves running upwind would sum positive.
            float[] before = read(ocean.displacement());
            time = run(ocean, time, east, 6);
            float[] after = read(ocean.displacement());
            double travel = 0;
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    float ahead = before[(y * SIZE + (x + 1) % SIZE) * 4 + 2], behind = before[(y * SIZE + (x + SIZE - 1) % SIZE) * 4 + 2];
                    travel += (after[(y * SIZE + x) * 4 + 2] - before[(y * SIZE + x) * 4 + 2]) * (ahead - behind);
                }
            }
            assertTrue(travel < 0, "Waves travel downwind, with the foam: " + travel);
            // One ordinary frame of motion, then the same frame with the wind turned to the north and dropped.
            double settled = change(ocean, time, east);
            time += FRAME;
            var north = new Vector3(0, 1, .3f);
            double turned = change(ocean, time, north);
            time += FRAME;
            assertTrue(turned < settled * 1.5, "A new wind must not replace the sea at once: " + turned + " vs " + settled);
            assertTrue(Math.abs(ocean.wind().x - 1) < .01 && Math.abs(ocean.wind().z - 1) < .01,
                  "The water still answers to the old wind the moment it changes");
            // Half-way, the wind changes again: the sea carries on from where it is.
            time = run(ocean, time, north, (int) (GpuOcean.TRANSITION_SECONDS / 2 / FRAME));
            assertTrue(ocean.wind().y > .2 && ocean.wind().x > .2, "Half-way, the wind has turned part of the way");
            double again = change(ocean, time, new Vector3(-1, 0, .6f));
            time += FRAME;
            assertTrue(again < settled * 1.5, "Changing course mid-transition must not jump either: " + again);
            time = settle(ocean, time, north);
            assertTrue(ocean.wind().epsilonEquals(0, 1, .3f, .001f), "The water ends up on the new wind: " + ocean.wind());
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        });
    }

    @Test
    void gravityChangesReseedMovingWavesAndZeroGravityCanRecover() {
        run(ocean -> {
            var wind = new Vector3(.8f, .6f, .7f);
            ocean.update(1, wind, 9.81f);
            assertNotNull(ocean.displacement());
            float[] normal = read(ocean.spectrum());
            for (float gravity : new float[] { .0981f, 4.905f, 19.62f, 98.1f }) {
                ocean.update(1, wind, gravity);
                assertNotNull(ocean.displacement(), "Changing gravity must not disable the simulation");
                assertFalse(Arrays.equals(normal, read(ocean.spectrum())), "Gravity must regenerate the spectrum");
                float[] before = read(ocean.displacement());
                ocean.update(1.1f, wind, gravity);
                float[] after = read(ocean.displacement());
                for (float value : after) { assertTrue(Float.isFinite(value), "Gravity must keep waves finite"); }
                assertFalse(Arrays.equals(before, after), "Waves must keep moving at each positive gravity");
            }
            ocean.update(2, wind, 0);
            assertNull(ocean.displacement(), "Zero gravity releases the water simulation");
            assertNull(ocean.spectrum());
            ocean.update(2, wind, 9.81f);
            assertNotNull(ocean.displacement(), "Water returns when gravity is restored");
            assertArrayEquals(normal, read(ocean.spectrum()), "Returning to 1 g restores the original sea");
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        });
    }

    private interface Check { void run(GpuOcean ocean); }

    private static void run(Check check) {
        var failure = new AtomicReference<Throwable>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setInitialVisible(false);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                var ocean = new GpuOcean();
                try { check.run(ocean); } catch (Throwable error) { failure.set(error); }
                finally { ocean.dispose(); Gdx.app.exit(); }
            }
        }, configuration);
        if (failure.get() != null) { throw new AssertionError("FFT water outputs", failure.get()); }
    }

    /** Frames at 60 Hz with a steady wind; returns the clock after them. */
    private static float run(GpuOcean ocean, float time, Vector3 wind, int frames) {
        for (int frame = 0; frame < frames; frame++) { ocean.update(time += FRAME, wind, 9.81f); }
        return time;
    }

    /** Long enough for any change of wind to have finished reshaping the sea. */
    private static float settle(GpuOcean ocean, float time, Vector3 wind) {
        return run(ocean, time, wind, (int) ((GpuOcean.TRANSITION_SECONDS + 1) / FRAME));
    }

    /** Share of the open sea showing whitecaps up close, as the finish pass reckons it for the ripple result. */
    private static double whitecaps(GpuOcean ocean) {
        return mean(read(ocean.waves(2)), 3);
    }

    /** Mean absolute change of height over one frame, under the given wind. */
    private static double change(GpuOcean ocean, float time, Vector3 wind) {
        float[] before = read(ocean.displacement());
        ocean.update(time + FRAME, wind, 9.81f);
        float[] after = read(ocean.displacement());
        double sum = 0;
        for (int i = 2; i < after.length; i += 4) { sum += Math.abs(after[i] - before[i]); }
        return sum / TEXELS;
    }

    private static void assertConjugates(float[] spectrum) {
        int width = SIZE * GpuOcean.PATCHES.length;
        for (int cascade = 0; cascade < GpuOcean.PATCHES.length; cascade++) {
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    int a = (y * width + cascade * SIZE + x) * 4;
                    int b = (((SIZE - y) % SIZE) * width + cascade * SIZE + (SIZE - x) % SIZE) * 4;
                    assertEquals(spectrum[b], spectrum[a + 2], 1e-9, "Conjugate partners keep the transform real");
                    assertEquals(-spectrum[b + 1], spectrum[a + 3], 1e-9);
                }
            }
        }
    }

    private static float[] read(Texture texture) {
        float[] data = new float[texture.getWidth() * texture.getHeight() * 4];
        var buffer = BufferUtils.newFloatBuffer(data.length);
        texture.bind(0);
        GL11.glGetTexImage(GL20.GL_TEXTURE_2D, 0, GL20.GL_RGBA, GL20.GL_FLOAT, buffer);
        buffer.get(data);
        return data;
    }

    private static double mean(float[] data, int channel) {
        double sum = 0;
        for (int i = channel; i < data.length; i += 4) { sum += data[i]; }
        return sum / (data.length / 4);
    }

    private static double variance(float[] data, int channel) {
        double sum = 0, squares = 0;
        for (int i = channel; i < data.length; i += 4) { sum += data[i]; squares += data[i] * data[i]; }
        int count = data.length / 4;
        double mean = sum / count;
        return squares / count - mean * mean;
    }
}
