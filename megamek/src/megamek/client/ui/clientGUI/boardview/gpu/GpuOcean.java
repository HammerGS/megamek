/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Random;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;

/**
 * Spectral inputs for the Vulkan FFT ocean. The three water cascades share a wind heading and a continuous
 * phase as storms change. Lava uses a single, slower spectrum.
 */
final class GpuOcean {
    private GpuOcean() { }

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
    /** Every frequency is a multiple of 2π over this many seconds, so the clock can wrap without a jump. */
    static final float LOOP_SECONDS = 1000;
    static final float LAVA_SPEED = .30f;
    /** Effective open-sea fetch. Enclosed water carries less of it through the exposure map, never more. */
    private static final float FETCH_METRES = 60_000;
    /** A calm swell ~110 m long, from a steady quarter to the wind. */
    private static final float SWELL_METRES = 110, SWELL_TURN = .45f;
    /** How much higher than its fetch would raise it a full gale at 1 g is drawn; see {@link #storm}. */
    private static final double GALE_GAIN = MAX_WAVE_HEIGHT / 1.6 / significantHeight(1, BoardAtmosphere.STANDARD_GRAVITY);
    /** Smaller changes of wind leave the spectrum alone. */
    static final float WIND_EPSILON = .001f;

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
}
