/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.ref.Reference;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Random;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.GLFrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * Wind waves simulated on the GPU after Tessendorf's FFT ocean. Water sums three cascades whose patches are about
 * 4.5 times apart, each owning one band of a fetch-limited JONSWAP sea, so no single tile repeats visibly and long
 * swells, chop and ripples all travel at their own deep-water speed. The cascades sit side by side in one texture:
 * every transform stage is one draw for all of them, 16 draws a frame in total. One finish pass writes, per cascade,
 * slope/height/persistent foam for shading, and for the longest cascade the choppy displacement that moves the
 * mesh. Lava runs a single cascade with its own viscous spectrum and output. The passes need OpenGL 3.3, no compute.
 * <p>
 * A new wind never replaces the sea. Its spectrum is generated on the GPU in one draw and the sea blends towards it
 * over {@link #TRANSITION_SECONDS}: every wave keeps its phase and keeps travelling, those along the new wind grow and
 * the others die away. A further change during a transition starts from wherever the sea has got to. The water shaders
 * read the same eased wind ({@link #wind()}), so ripples, gusts and foam turn with the waves instead of snapping.
 */
final class GpuOcean implements Disposable {
    /** Texels along each side of one cascade. */
    static final int SIZE = 128;
    /** Metres over which each water cascade repeats, longest first. Their ratios are deliberately not integers. */
    static final float SWELL_PATCH = 250, CHOP_PATCH = 55, RIPPLE_PATCH = 12.5f;
    static final float[] PATCHES = { SWELL_PATCH, CHOP_PATCH, RIPPLE_PATCH };
    /** Lava's single patch. */
    static final float LAVA_PATCH = 64;
    /**
     * Crest-to-trough height, in metres, of the tallest waves at full wind and 1 g: the control for how rough the sea
     * gets. A board-sized patch of sea has a few hundred waves, whose tallest are about 1.6 times its significant
     * height; lighter winds scale down from here, and calm water keeps its physical ripples and swell.
     */
    static final float MAX_WAVE_HEIGHT = 12;
    /**
     * Share of the open sea that shows whitecaps at full wind, seen up close. Lighter winds follow {@link #FOAM_ONSET}
     * and {@link #FOAM_CURVE}; the share holds whatever the configured height or gravity.
     */
    static final float FOAM_COVERAGE = .26f;
    /** Wind strength at which the first whitecaps appear. */
    static final float FOAM_ONSET = .3f;
    /** How the cover grows from the onset to full wind: 1 in proportion, above 1 slowly at first, below 1 quickly. */
    static final float FOAM_CURVE = 1.8f;
    /**
     * The least wind the sea answers to. The game's Calm is any wind too light to matter to play, not dead air: calm
     * water carries a light breeze's ripples (a Light Gale is .2).
     */
    static final float CALM_BREEZE = .1f;
    /** Seconds a change of wind takes to reshape the sea: the old waves run on while the new ones build. */
    static final float TRANSITION_SECONDS = 8;
    private static final int BITS = Integer.numberOfTrailingZeros(SIZE);
    /** Every frequency is a multiple of 2π over this many seconds, so the clock can wrap without a jump. */
    static final float LOOP_SECONDS = 1000;
    static final float LAVA_SPEED = .30f;
    /** The finish pass's previous result of the swell and chop, for foam that outlives its crest. */
    private static final String[] PREVIOUS = { "u_previous0", "u_previous1" };
    /** Effective open-sea fetch. Enclosed water carries less of it through the exposure map, never more. */
    private static final float FETCH_METRES = 60_000;
    /** A calm swell ~110 m long, from a steady quarter to the wind. */
    private static final float SWELL_METRES = 110, SWELL_TURN = .45f;
    /** How much higher than its fetch would raise it a full gale at 1 g is drawn; see {@link #storm}. */
    private static final double GALE_GAIN = MAX_WAVE_HEIGHT / 1.6 / significantHeight(1, BoardAtmosphere.STANDARD_GRAVITY);
    /** Smaller changes of wind leave the spectrum alone. */
    static final float WIND_EPSILON = .001f;
    /** The same FFT with a slowly evolving, short-wave-damped spectrum and displacement output for lava. */
    private final boolean lava;
    private final int cascades;

    /** The spectrum and transform programs: the water's and the lava's, one each for the view. */
    private GpuShaderManager.Shared spectrum, butterfly;
    private ShaderProgram finish;
    /** Water only: moves the foam seeding towards the whitecap share the wind calls for. */
    private ShaderProgram cover;
    /** Water only: generates a spectrum for a wind, or freezes a transition by mixing two. */
    private ShaderProgram seed;
    private final float[] parameters = new float[8];
    private Mesh quad;
    /** Water only: two independent standard normal deviates per texel, fixed for the life of the simulation. */
    private int gauss;
    /** Initial spectra: the sea blends from one towards another, the third is free. Lava keeps one. */
    private final FrameBuffer[] spectra = new FrameBuffer[3];
    private int from, to;
    private float blend = 1;
    private boolean seeded;
    /** The next wind, when it differs from the one the sea is heading for. */
    private boolean retarget;
    /** Ping-pong targets of the transform, and of the result, whose foam carries over from the previous frame. */
    private final FrameBuffer[] work = new FrameBuffer[2];
    private final FrameBuffer[] result = new FrameBuffer[2];
    /** Water only: ping-pong 1x1 targets of the swell's and the chop's foam seeding compression, in R and G. */
    private final FrameBuffer[] seeding = new FrameBuffer[2];
    private int latest;
    private boolean failed;
    /** Winds as direction XY and strength Z: where the sea comes from, where it is heading, and between them now. */
    private final Vector3 fromWind = new Vector3(), toWind = new Vector3(), target = new Vector3(), eased = new Vector3();
    /** Downwind travel of the eased wind, seconds times its direction, wrapped every {@link #LOOP_SECONDS}. */
    private final Vector2 drift = new Vector2();
    private final Gust gust = new Gust();
    private float previousTime = Float.NaN;
    /** Acceleration used to seed and evolve this simulation, in metres per second squared. */
    private float gravity = BoardAtmosphere.STANDARD_GRAVITY;

    GpuOcean() { this(false); }

    GpuOcean(boolean lava) {
        this.lava = lava;
        cascades = lava ? 1 : PATCHES.length;
    }

    /** Whether this context can run the simulation: it needs OpenGL 3 for float targets and integer shaders. */
    static boolean supported() {
        return Gdx.gl30 != null;
    }

    /**
     * The latest waves of one cascade, or null where the context cannot simulate them. Water: RG slope, B height in
     * metres, A persistent breaking foam. Lava: RG slope, BA horizontal displacement.
     */
    Texture waves(int cascade) {
        return result[latest] == null ? null : result[latest].getTextureAttachments().get(cascade);
    }

    /** The first cascade's waves: lava's only output, and water's longest swell. */
    Texture texture() { return waves(0); }

    /** The longest water cascade's choppy XY displacement, height in metres and crest compression (1 - Jacobian). */
    Texture displacement() {
        return lava || result[latest] == null ? null : result[latest].getTextureAttachments().get(cascades);
    }

    /** The spectrum the sea is heading for: h0(k) and conj(h0(-k)) per texel, every cascade side by side. */
    Texture spectrum() {
        return spectra[to] == null ? null : spectra[to].getColorBufferTexture();
    }

    /**
     * The wind the waves currently answer to: unit direction in XY, strength in Z. It eases with the sea, so shaders
     * turn with the waves. Null until the first update.
     */
    Vector3 wind() { return seeded ? eased : null; }

    /** How far the eased wind has carried the surface: seconds along its direction, continuous as the wind turns. */
    Vector2 drift() { return drift; }

    Vector2 gust() { return gust.slope; }

    /** Short waves answer gusts immediately. Sample about the sea's eased bearing so retargeting cannot snap them. */
    static final class Gust {
        private final Vector3 air = new Vector3();
        final Vector2 slope = new Vector2(1, 0);

        void update(Vector3 sea, float seconds) {
            if (sea.z <= CALM_BREEZE + MathUtils.FLOAT_ROUNDING_ERROR) {
                slope.set(1, 0);
                return;
            }
            BoardWind.sample(sea, seconds, air);
            // Fade in above the residual calm ripples. The dot and cross with the direction change give
            // cos(turn) - 1 and sin(turn), both exactly zero in steady air even with a rounded bearing.
            float amount = Math.min(1, (sea.z - CALM_BREEZE) / CALM_BREEZE);
            float dx = (air.x - sea.x) * amount, dy = (air.y - sea.y) * amount;
            float gain = 1 + (air.z - sea.z) * amount;
            slope.set(1 + sea.x * dx + sea.y * dy, sea.x * dy - sea.y * dx).scl(gain);
        }
    }

    /** The art-directed gain ({@link #storm}) the sea is drawn with at the eased wind; 1 until the first update. */
    float gain() { return seeded ? storm(eased.z) : 1; }

    /** World-space scale of a water cascade: multiply a world position by it to get texture coordinates. */
    static float scale(int cascade) {
        return 1 / BoardRelief.metres(PATCHES[cascade]);
    }

    /** World-space scale of lava's waves. */
    static float lavaScale() {
        return 1 / BoardRelief.metres(LAVA_PATCH);
    }

    /**
     * Advances the waves to the given time for a wind (direction in x and y, strength from 0 to 1 in z) and nonnegative
     * gravity in metres per second squared. Zero gravity removes liquid waves. Runs outside any model batch; it restores
     * the framebuffer and viewport it found.
     */
    void update(float time, Vector3 wind, float gravity) {
        if (!supported()) { return; }
        if (gravity == 0) { reset(); return; }
        if (this.gravity != gravity) {
            this.gravity = gravity;
            // Both the spectrum's amplitudes and its wave frequencies change with gravity.
            seeded = false;
        }
        float delta = Float.isNaN(previousTime) ? 0 : Math.clamp(time - previousTime, 0, .25f);
        previousTime = time;
        float x = lava ? .8f : wind.x, y = lava ? .6f : wind.y;
        float length = (float) Math.hypot(x, y);
        if (length < .01f) { x = .8f; y = .6f; } else { x /= length; y /= length; }
        target.set(x, y, lava ? .35f : MathUtils.clamp(wind.z, CALM_BREEZE, 1));
        if (failed) {
            // The static ripple fallback still rolls its gusts downwind.
            drift.set((drift.x + x * delta) % LOOP_SECONDS, (drift.y + y * delta) % LOOP_SECONDS);
            return;
        }
        retarget = seeded && !target.epsilonEquals(toWind, WIND_EPSILON);
        try {
            if (quad == null) { create(); }
            simulate(lava ? time * LAVA_SPEED : time, delta);
        } catch (GdxRuntimeException error) {
            // A driver that cannot compile or attach these leaves the water on its static ripples.
            failed = true;
            Gdx.app.error("GpuOcean", "Wave simulation disabled", error);
            dispose();
        }
    }

    /**
     * Links the simulation's programs now, as the editor's warm-up does for liquids its board may not have yet (inside
     * GpuGlsl.offscreen: they draw into framebuffer objects); the first update keeps them.
     */
    void prepare() {
        if (!supported() || failed) { return; }
        try { programs(); } catch (GdxRuntimeException error) {
            failed = true;
            Gdx.app.error("GpuOcean", "Wave simulation disabled", error);
            dispose();
        }
    }

    private void programs() {
        if (spectrum == null) {
            spectrum = GpuShaderManager.shared("ocean.vert+ocean-spectrum.frag", () -> program("ocean-spectrum.frag"));
        }
        if (butterfly == null) {
            butterfly = GpuShaderManager.shared("ocean.vert+ocean-fft.frag", () -> program("ocean-fft.frag"));
        }
        if (finish == null) {
            finish = GpuShaderManager.program(() -> program(lava ? "ocean-lava-finish.frag" : "ocean-water-finish.frag"),
                  next -> finish = next);
        }
        // A live edit of the generator regenerates the spectrum, so the change shows at once.
        if (!lava && seed == null) {
            seed = GpuShaderManager.program(() -> program("ocean-initial.frag"), next -> { seed = next; seeded = false; });
        }
        if (!lava && cover == null) { cover = GpuShaderManager.program(() -> program("ocean-foam.frag"), next -> cover = next); }
    }

    private void create() {
        programs();
        quad = new Mesh(true, 4, 0, new VertexAttribute(VertexAttributes.Usage.Position, 2, "a_position"));
        quad.setVertices(new float[] { -1, -1, 1, -1, -1, 1, 1, 1 });
        for (int i = 0; i < (lava ? 1 : spectra.length); i++) { spectra[i] = floatTarget(SIZE * cascades, SIZE); }
        for (int i = 0; i < 2; i++) {
            work[i] = floatTarget(SIZE * cascades, SIZE);
            if (!lava) {
                // This two-value feedback integrator needs small per-frame increments below half-float's ULP.
                // Wave fields use half precision; retaining the controller's precision avoids a stalled cover error.
                seeding[i] = new GLFrameBuffer.FrameBufferBuilder(1, 1)
                      .addFloatAttachment(GL30.GL_RG32F, GL30.GL_RG, GL30.GL_FLOAT, true).build();
            }
            var output = new GLFrameBuffer.FrameBufferBuilder(SIZE, SIZE);
            // Water: one shading target per cascade, then the longest cascade's displacement.
            for (int target = 0; target < (lava ? 1 : cascades + 1); target++) {
                output.addFloatAttachment(GL30.GL_RGBA16F, GL30.GL_RGBA, GL30.GL_FLOAT, true);
            }
            result[i] = output.build();
            for (Texture waves : result[i].getTextureAttachments()) {
                waves.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
                waves.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
                waves.setAnisotropicFilter(8);
            }
        }
        IntBuffer state = saveState();
        if (lava) {
            spectra[0].getColorBufferTexture().bind(0);
            FloatBuffer buffer = BufferUtils.newFloatBuffer(SIZE * SIZE * 4);
            buffer.put(lavaSpectrum()).flip();
            try {
                Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, 0, SIZE, SIZE, GL20.GL_RGBA, GL20.GL_FLOAT, buffer);
            } finally { Reference.reachabilityFence(buffer); }
        } else {
            gauss = Gdx.gl.glGenTexture();
            Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, gauss);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MIN_FILTER, GL20.GL_NEAREST);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MAG_FILTER, GL20.GL_NEAREST);
            FloatBuffer buffer = BufferUtils.newFloatBuffer(SIZE * cascades * SIZE * 2);
            buffer.put(deviates()).flip();
            try {
                Gdx.gl.glTexImage2D(GL20.GL_TEXTURE_2D, 0, GL30.GL_RG32F, SIZE * cascades, SIZE, 0, GL30.GL_RG,
                      GL20.GL_FLOAT, buffer);
            } finally { Reference.reachabilityFence(buffer); }
        }
        // Foam starts seeding where it always used to; the cover moves it from there.
        for (FrameBuffer target : seeding) {
            if (target == null) { continue; }
            target.bind();
            Gdx.gl.glClearColor(.22f, .22f, 0, 0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        }
        // The first frame reads a previous result; start both without foam.
        for (FrameBuffer target : result) {
            target.bind();
            Gdx.gl.glClearColor(0, 0, 0, 0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            for (Texture waves : target.getTextureAttachments()) {
                waves.bind(0);
                Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
            }
        }
        Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        restoreState(state);
    }

    private static FrameBuffer floatTarget(int width, int height) {
        return new GLFrameBuffer.FrameBufferBuilder(width, height)
              .addFloatAttachment(GL30.GL_RGBA16F, GL30.GL_RGBA, GL30.GL_FLOAT, true).build();
    }

    static ShaderProgram program(String file) {
        return GpuGlsl.compile(file, GpuShaderSource.read("ocean.vert"), fragment(file));
    }

    static String fragment(String file) {
        return GpuShaderSource.read(file);
    }

    /**
     * Two standard normal deviates per texel of every cascade. The same draw serves every wind, so a change of wind
     * reshapes the same sea instead of reshuffling it.
     */
    static float[] deviates() {
        int width = SIZE * PATCHES.length;
        float[] data = new float[width * SIZE * 2];
        for (int cascade = 0; cascade < PATCHES.length; cascade++) {
            Random random = new Random(0x6f6365616eL + cascade);
            for (int m = 0; m < SIZE; m++) {
                for (int n = 0; n < SIZE; n++) {
                    int texel = (m * width + cascade * SIZE + n) * 2;
                    data[texel] = (float) random.nextGaussian();
                    data[texel + 1] = (float) random.nextGaussian();
                }
            }
        }
        return data;
    }

    /**
     * The wind sea's JONSWAP peak angular frequency, its alpha, and the swell's alpha, for a strength from 0 to 1
     * and positive gravity in metres per second squared:
     * fetch-limited (Hasselmann et al. 1973), never beyond a fully developed sea. Calm air retains only swell; a full gale
     * (Beaufort 8) raises a steep, breaking sea with ~70 m peak waves at 1 g.
     */
    static float[] sea(float strength, float gravity) {
        float[] values = new float[3];
        sea(strength, gravity, values);
        return values;
    }

    private static void sea(float strength, float gravity, float[] values) {
        float speed = 1.5f + 18.5f * strength;
        double peak = Math.max(22 * Math.cbrt(gravity * gravity / (speed * FETCH_METRES)), .855 * gravity / speed);
        double alpha = Math.max(.076 * Math.pow(speed * speed / (FETCH_METRES * gravity), .22), .0081);
        // The minimum speed keeps the peak finite, but must not generate a wind sea in still air. Fade its power
        // through light air; the shared spectrum transition lets existing chop die away when the wind stops.
        float breeze = Math.clamp(strength / .15f, 0, 1);
        alpha *= breeze * breeze * (3 - 2 * breeze);
        // The swell is 0.3 m high in calm and 0.45 m in a gale.
        values[0] = (float) peak;
        values[1] = (float) alpha;
        values[2] = 5.6e-5f + 7e-5f * strength;
    }

    /** Uniforms shared with the Vulkan seed pass: two peak/alpha pairs, directions, gravity and storm gain. */
    static void seedParameters(Vector3 wind, float gravity, float[] values) {
        sea(wind.z, gravity, values);
        values[3] = values[2];
        values[2] = (float) Math.sqrt(gravity * MathUtils.PI2 / SWELL_METRES);
        values[4] = MathUtils.atan2(wind.y, wind.x);
        values[5] = values[4] + SWELL_TURN;
        values[6] = gravity;
        values[7] = storm(wind.z);
    }

    /** Lava's single viscous cascade, independent of wind: broad folds, short waves suppressed. */
    static float[] lavaSpectrum() {
        float largest = 3.5f, smallest = 1.3f;
        float[] real = new float[SIZE * SIZE], imaginary = new float[SIZE * SIZE];
        Random random = new Random(0x6f6365616eL);
        double variance = 0;
        for (int m = 0; m < SIZE; m++) {
            for (int n = 0; n < SIZE; n++) {
                float kx = MathUtils.PI2 * (n - SIZE / 2) / LAVA_PATCH;
                float ky = MathUtils.PI2 * (m - SIZE / 2) / LAVA_PATCH;
                float k = (float) Math.hypot(kx, ky);
                double gaussReal = random.nextGaussian(), gaussImaginary = random.nextGaussian();
                if (k < 1e-6f || n == 0 || m == 0) { continue; }
                double phillips = Math.exp(-1 / (k * largest * k * largest)) / (k * k * k * k)
                      * Math.exp(-k * k * smallest * smallest);
                double amplitude = Math.sqrt(phillips / 2);
                real[m * SIZE + n] = (float) (gaussReal * amplitude);
                imaginary[m * SIZE + n] = (float) (gaussImaginary * amplitude);
                variance += k * k * phillips * (gaussReal * gaussReal + gaussImaginary * gaussImaginary);
            }
        }
        // Root-mean-square slope of the cooling skin's folds.
        float scale = (float) (.12 / Math.sqrt(Math.max(variance, 1e-20)));
        float[] data = new float[SIZE * SIZE * 4];
        for (int m = 0; m < SIZE; m++) {
            for (int n = 0; n < SIZE; n++) {
                int index = m * SIZE + n, mirror = ((SIZE - m) % SIZE) * SIZE + (SIZE - n) % SIZE;
                data[index * 4] = real[index] * scale;
                data[index * 4 + 1] = imaginary[index] * scale;
                data[index * 4 + 2] = real[mirror] * scale;
                data[index * 4 + 3] = -imaginary[mirror] * scale;
            }
        }
        return data;
    }

    /**
     * Significant height in metres of the sea the spectrum describes before any storm scaling: 4√m0, with JONSWAP's
     * m0 ≈ 1.52 αg²/(5ωp⁴) at a peak enhancement of 3.3, for the wind sea and the swell alike.
     */
    static double significantHeight(float strength, float gravity) {
        float[] sea = sea(strength, gravity);
        double swell = Math.sqrt(gravity * MathUtils.PI2 / SWELL_METRES);
        double m0 = 1.52 * gravity * gravity / 5 * (sea[1] / Math.pow(sea[0], 4) + sea[2] / Math.pow(swell, 4));
        return 4 * Math.sqrt(m0);
    }

    /**
     * Art direction, not physics: how much higher than its fetch would raise it the sea is drawn, so that at full wind and 1 g
     * its tallest waves reach {@link #MAX_WAVE_HEIGHT} and storm crests fold and foam visibly from a tactical camera.
     * Calm water stays physical.
     */
    static float storm(float strength) {
        return (float) (1 + (GALE_GAIN - 1) * strength * strength);
    }

    /** Share of open sea whitecaps cover at a wind strength: none up to {@link #FOAM_ONSET}, then up the curve. */
    static float foamCover(float strength) {
        float rise = Math.clamp((strength - FOAM_ONSET) / (1 - FOAM_ONSET), 0, 1);
        return FOAM_COVERAGE * (float) Math.pow(rise, FOAM_CURVE);
    }

    /** Heads the sea for {@link #target}: first seeding, or from wherever a transition has got to. */
    private void steer() {
        if (!seeded) {
            generate(to);
            from = to;
            blend = 1;
            fromWind.set(target);
            toWind.set(target);
            eased.set(target);
            seeded = true;
            return;
        }
        if (blend < 1) {
            // Freeze the transition where it is, so the new wind takes over from the sea as it now looks.
            int frozen = spare(from, to);
            seed.bind();
            spectra[from].getColorBufferTexture().bind(1);
            spectra[to].getColorBufferTexture().bind(2);
            seed.setUniformi("u_from", 1);
            seed.setUniformi("u_to", 2);
            seed.setUniformf("u_blend", ease(blend));
            pass(seed, spectra[frozen]);
            // The old target is about to be overwritten: leave no unit sampling it.
            for (int unit = 2; unit > 0; unit--) {
                Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + unit);
                Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
            }
            from = frozen;
        } else {
            from = to;
        }
        fromWind.set(eased);
        toWind.set(target);
        generate(to = spare(from, from));
        blend = 0;
    }

    /** Renders the spectrum of {@link #target}'s wind into one of the spectra. */
    private void generate(int into) {
        seedParameters(target, gravity, parameters);
        seed.bind();
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, gauss);
        seed.setUniformi("u_gauss", 0);
        seed.setUniformf("u_blend", -1);
        seed.setUniformi("u_size", SIZE);
        seed.setUniformf("u_patches", PATCHES[0], PATCHES[1], PATCHES[2]);
        seed.setUniformf("u_sea", parameters[0], parameters[1], parameters[2], parameters[3]);
        seed.setUniformf("u_directions", parameters[4], parameters[5]);
        seed.setUniformf("u_gravity", parameters[6]);
        seed.setUniformf("u_storm", parameters[7]);
        pass(seed, spectra[into]);
    }

    /** An index of the three spectra that is neither a nor b. */
    private static int spare(int a, int b) {
        for (int i = 0; ; i++) { if (i != a && i != b) { return i; } }
    }

    /**
     * Eases out, never in: a transition leaves at full pace and settles gently, so a wind that keeps changing (a dragged
     * slider) keeps the sea moving instead of restarting each step from rest. Every stage uses this one curve, so a
     * frozen transition matches what was on screen.
     */
    static float ease(float t) { return t * (2 - t); }

    /** The wind between where the sea came from and where it is heading, turning the short way round. */
    static void easeWind(Vector3 fromWind, Vector3 toWind, float t, Vector3 eased) {
        float start = MathUtils.atan2(fromWind.y, fromWind.x), turn = MathUtils.atan2(toWind.y, toWind.x) - start;
        turn = (float) Math.IEEEremainder(turn, MathUtils.PI2);
        float angle = start + turn * t;
        eased.set(MathUtils.cos(angle), MathUtils.sin(angle), MathUtils.lerp(fromWind.z, toWind.z, t));
    }

    private void simulate(float time, float delta) {
        IntBuffer state = saveState();
        boolean depthTest = Gdx.gl.glIsEnabled(GL20.GL_DEPTH_TEST), blending = Gdx.gl.glIsEnabled(GL20.GL_BLEND);
        boolean cull = Gdx.gl.glIsEnabled(GL20.GL_CULL_FACE), scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        if (lava) {
            seeded = true;
        } else {
            if (!seeded || retarget) { steer(); }
            blend = Math.min(1, blend + delta / TRANSITION_SECONDS);
            easeWind(fromWind, toWind, ease(blend), eased);
            gust.update(eased, time);
            drift.set((drift.x + eased.x * delta) % LOOP_SECONDS, (drift.y + eased.y * delta) % LOOP_SECONDS);
        }
        // The wave spectrum of every cascade at this instant, part-way between two winds while the sea changes.
        ShaderProgram spectrum = this.spectrum.program(), butterfly = this.butterfly.program();
        spectrum.bind();
        spectra[from].getColorBufferTexture().bind(1);
        spectra[to].getColorBufferTexture().bind(0);
        spectrum.setUniformi("u_to", 0);
        spectrum.setUniformi("u_from", 1);
        spectrum.setUniformf("u_blend", ease(blend));
        spectrum.setUniformf("u_time", time % LOOP_SECONDS);
        spectrum.setUniformf("u_loop", MathUtils.PI2 / LOOP_SECONDS);
        spectrum.setUniformf("u_gravity", gravity);
        spectrum.setUniformf("u_patches", lava ? LAVA_PATCH : PATCHES[0], lava ? 1 : PATCHES[1], lava ? 1 : PATCHES[2]);
        spectrum.setUniformi("u_size", SIZE);
        spectrum.setUniformi("u_water", lava ? 0 : 1);
        pass(spectrum, work[0]);
        // Inverse transform: first along x, then along y, one radix-2 stage per pass, every cascade at once.
        int source = 0;
        butterfly.bind();
        butterfly.setUniformi("u_source", 0);
        butterfly.setUniformi("u_bits", BITS);
        for (int vertical = 0; vertical < 2; vertical++) {
            for (int stage = 0; stage < BITS; stage++) {
                work[source].getColorBufferTexture().bind(0);
                butterfly.setUniformi("u_stage", stage);
                butterfly.setUniformi("u_vertical", vertical);
                pass(butterfly, work[1 - source]);
                source = 1 - source;
            }
        }
        int next = 1 - latest;
        if (!lava) {
            var previous = result[latest].getTextureAttachments();
            for (int cascade = 0; cascade < PREVIOUS.length; cascade++) { previous.get(cascade).bind(1 + cascade); }
            // The ripple result carries how white the open sea shows (ocean-water-finish.frag).
            previous.get(2).bind(4);
            cover.bind();
            cover.setUniformi("u_whitecaps", 4);
            seeding[latest].getColorBufferTexture().bind(3);
            cover.setUniformi("u_state", 3);
            cover.setUniformf("u_cover", foamCover(eased.z));
            cover.setUniformf("u_delta", delta);
            pass(cover, seeding[next]);
            seeding[next].getColorBufferTexture().bind(3);
        }
        // One MRT pass derives each cascade's shading, persistent foam and the swell's displacement.
        work[source].getColorBufferTexture().bind(0);
        finish.bind();
        finish.setUniformi("u_source", 0);
        finish.setUniformi("u_size", SIZE);
        if (!lava) {
            for (int cascade = 0; cascade < PREVIOUS.length; cascade++) {
                finish.setUniformi(PREVIOUS[cascade], 1 + cascade);
            }
            finish.setUniformi("u_foam", 3);
            finish.setUniformf("u_texels", PATCHES[0] / SIZE, PATCHES[1] / SIZE, PATCHES[2] / SIZE);
            // Horizontal displacement sharpens crests and broadens troughs, the more so the stronger the wind; a gale
            // brings the steepest to the point of folding over.
            finish.setUniformf("u_choppiness", 1 + .8f * eased.z, 1.1f, .6f);
            finish.setUniformf("u_delta", delta);
            // Foam drifts downwind at about 3 % of the wind's speed and spreads along it into streaks.
            float travel = (.05f + .55f * eased.z) * delta;
            finish.setUniformf("u_drift", eased.x * travel, eased.y * travel);
            finish.setUniformf("u_downwind", eased.x, eased.y);
            finish.setUniformf("u_patches", PATCHES[0], PATCHES[1], PATCHES[2]);
        }
        pass(finish, result[next]);
        for (int unit = 1; unit <= PREVIOUS.length + 2; unit++) {
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + unit);
            Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        }
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        for (Texture waves : result[next].getTextureAttachments()) {
            waves.bind(0);
            Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
        }
        Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
        latest = next;
        enable(GL20.GL_DEPTH_TEST, depthTest);
        enable(GL20.GL_BLEND, blending);
        enable(GL20.GL_CULL_FACE, cull);
        enable(GL20.GL_SCISSOR_TEST, scissor);
        restoreState(state);
    }

    private static void enable(int capability, boolean enabled) {
        if (enabled) { Gdx.gl.glEnable(capability); } else { Gdx.gl.glDisable(capability); }
    }

    private void pass(ShaderProgram program, FrameBuffer target) {
        target.bind();
        Gdx.gl.glViewport(0, 0, target.getWidth(), target.getHeight());
        quad.render(program, GL20.GL_TRIANGLE_STRIP);
    }

    /** The bound framebuffer and viewport, as found. */
    private static IntBuffer saveState() {
        IntBuffer state = BufferUtils.newIntBuffer(16);
        Gdx.gl.glGetIntegerv(GL20.GL_FRAMEBUFFER_BINDING, state);
        state.position(4);
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, state);
        state.position(0);
        return state;
    }

    private static void restoreState(IntBuffer state) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, state.get(0));
        Gdx.gl.glViewport(state.get(4), state.get(5), state.get(6), state.get(7));
    }

    @Override
    public void dispose() {
        for (ShaderProgram program : new ShaderProgram[] { finish, seed, cover }) {
            if (program != null) { GpuShaderManager.dispose(program); }
        }
        if (spectrum != null) { spectrum.dispose(); }
        if (butterfly != null) { butterfly.dispose(); }
        spectrum = butterfly = null;
        finish = seed = cover = null;
        reset();
    }

    /** Release an absent liquid's simulation storage; its warmed programs remain for the next wet editor sample. */
    void reset() {
        if (quad != null) { quad.dispose(); }
        quad = null;
        for (int i = 0; i < spectra.length; i++) {
            if (spectra[i] != null) { spectra[i].dispose(); }
            spectra[i] = null;
        }
        for (int i = 0; i < 2; i++) {
            if (work[i] != null) { work[i].dispose(); }
            if (result[i] != null) { result[i].dispose(); }
            if (seeding[i] != null) { seeding[i].dispose(); }
            work[i] = result[i] = seeding[i] = null;
        }
        if (gauss != 0) { Gdx.gl.glDeleteTexture(gauss); }
        gauss = 0;
        // A recreated simulation seeds its spectrum again on its first update.
        seeded = false;
        from = to = 0;
        blend = 1;
        drift.setZero();
        gust.slope.set(1, 0);
        previousTime = Float.NaN;
    }
}
