/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import java.util.Random;

import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.TextureRegion;
import megamek.client.ui.widgets.Widget;
import org.megamek.render.math.Color;

/**
 * A comm portrait with a voice-driven glow, scanlines, drifting interference, static and displaced bands.
 * The picture and the white atlas tile share the widget batch. The widget owns no GPU resources.
 */
public class UiSignalFeed extends Widget {
    /**
     * How rough a feed is: the tint's opacity; scanlines every {@code scanlineGap} stage units at
     * {@code scanlineOpacity}; static over {@code noiseDensity} of the picture (0 to 1) at {@code noiseOpacity}; and
     * a glitch starting on any 1/8 s step at {@code glitchChance}, lasting {@code glitchStepsMin} to
     * {@code glitchStepsMax} steps, shifting a band {@code glitchHeightMin} to {@code glitchHeightMax} units high up to
     * {@code glitchOffset} units sideways under a line at {@code glitchLineOpacity}.
     */
    public record Signal(float tintOpacity, float scanlineGap, float scanlineOpacity, float noiseDensity,
          float noiseOpacity, float glitchChance, int glitchStepsMin, int glitchStepsMax, float glitchOffset,
          float glitchHeightMin, float glitchHeightMax, float glitchLineOpacity) {
        /** A clean feed: a light tint and faint scanlines, no static or glitches. */
        public static final Signal CLEAN = new Signal(.04f, 5, .08f, 0, 0, 0, 1, 1, 0, 1, 1, 0);
    }

    private static final float STEP = .125f;
    private static final float TUNE_SECONDS = .65f;
    /** Seconds the interference bar takes to drift down the picture. */
    private static final float BAR_SECONDS = 14;
    /** The snow's frames a second while tuning in. */
    private static final float SNOW_RATE = 30;

    private final TextureRegion picture;
    private final TextureRegion white;
    private final Color tint;
    private final Color line;
    private final Signal signal;
    private final boolean motion;
    private final float prefWidth;
    private final float prefHeight;
    private final Random random = new Random();
    private final Color before = new Color();
    private final Random noise = new Random();
    private float stepTime;
    private int step;
    private int glitchSteps;
    private float glitchTop;
    private float glitchHeight;
    private float glitchShift;
    private float boot;
    private float flicker = 1;
    private float bar;
    private float snowTime;
    private int snowFrame;
    private float voice;

    /**
     * A feed of {@code picture}, preferring {@code width} by {@code height} stage units, tinted {@code tint} with glitch
     * lines in {@code line}; {@code white} is a solid white region for the brackets. It tunes in once it is on stage,
     * unless {@code motion} is off.
     */
    public UiSignalFeed(TextureRegion picture, TextureRegion white, float width, float height, Color tint, Color line,
          Signal signal, boolean motion) {
        this.picture = picture;
        this.white = white;
        this.tint = new Color(tint);
        this.line = new Color(line);
        this.signal = signal;
        this.motion = motion;
        prefWidth = width;
        prefHeight = height;
        boot = motion ? 0 : 1;
        bar = random.nextFloat();
    }

    /** Starts tuning in over, as when the channel opens again. */
    public void reboot() {
        boot = motion ? 0 : 1;
    }

    /** Ends tuning in at once, as when the player skips the channel opening. */
    public void settle() {
        boot = 1;
        flicker = 1;
    }

    /** Whether the feed has tuned in. */
    public boolean booted() {
        return boot >= 1;
    }

    /** How loud the speaker is now, 0 (quiet) to 1; the picture brightens with it. Ignored without motion. */
    public void voice(float level) {
        voice = motion ? Math.max(0, Math.min(1, level)) : 0;
    }

    /**
     * How rough the signal is overall, 0 (clean) to 1 (barely holding): the static and the glitches together. It sets
     * how strongly the interference bar shows and how far the colors split.
     */
    public float roughness() {
        return Math.max(0, Math.min(1, signal.noiseDensity() * 8 + signal.glitchChance() * 1.5f));
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (!motion) {
            return;
        }
        boot = Math.min(1, boot + delta / TUNE_SECONDS);
        bar = (bar + delta / BAR_SECONDS) % 1;
        snowTime += delta;
        if (snowTime >= 1 / SNOW_RATE) {
            snowTime %= 1 / SNOW_RATE;
            snowFrame = (snowFrame + 1) % 977;
        }
        stepTime += delta;
        while (stepTime >= STEP) {
            stepTime -= STEP;
            step();
        }
    }

    /** One 1/8 s step of the feed: static moves, glitches start and run out. */
    private void step() {
        step++;
        flicker = boot < 1 && random.nextFloat() < .35f ? .55f + .3f * random.nextFloat() : 1;
        if (glitchSteps > 0) {
            glitchSteps--;
        } else if (signal.glitchChance() > 0 && random.nextFloat() < signal.glitchChance()) {
            glitchSteps = signal.glitchStepsMin() + random.nextInt(Math.max(1, signal.glitchStepsMax()
                  - signal.glitchStepsMin() + 1));
            glitchShift = (random.nextFloat() * 2 - 1) * signal.glitchOffset();
            glitchHeight = Math.max(1, signal.glitchHeightMin() + random.nextFloat() * (signal.glitchHeightMax()
                  - signal.glitchHeightMin()));
            glitchTop = random.nextFloat() * Math.max(0, getHeight() - glitchHeight);
        }
    }

    @Override
    public float getPrefWidth() {
        return prefWidth;
    }

    @Override
    public float getPrefHeight() {
        return prefHeight;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        float alpha = getColor().a * parentAlpha;
        float x = getX();
        float y = getY();
        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0 || alpha <= 0) { return; }
        before.set(batch.getColor());
        float snow = 1 - boot;
        float top = glitchSteps > 0 ? Math.min(glitchTop, height) : 0;
        float bottom = glitchSteps > 0 ? Math.min(top + glitchHeight, height) : 0;
        batch.setColor(1, 1, 1, alpha * boot * flicker);
        if (glitchSteps > 0) {
            strip(batch, x, y, width, height, 0, top, 0);
            strip(batch, x, y, width, height, top, bottom, glitchShift);
            strip(batch, x, y, width, height, bottom, height, 0);
        } else {
            batch.draw(picture, x, y, width, height);
        }

        // Keep the remaining quads together on the same atlas page as the frame.
        batch.setColor(tint.r, tint.g, tint.b, alpha * (signal.tintOpacity() + .3f * snow));
        batch.draw(white, x, y, width, height);
        if (voice > 0) {
            batch.setColor(1, 1, 1, .18f * voice * alpha);
            batch.draw(white, x, y, width, height);
        }
        batch.setColor(0, 0, 0, signal.scanlineOpacity() * alpha);
        float gap = Math.max(2, signal.scanlineGap());
        for (float row = gap; row <= height; row += gap) {
            batch.draw(white, x, y + height - row, width, 1);
        }
        if (motion) {
            batch.setColor(tint.r, tint.g, tint.b, (.05f + .1f * roughness()) * alpha);
            batch.draw(white, x, y + height * .94f * (1 - bar), width, height * .06f);
            if (glitchSteps > 0) {
                batch.setColor(line.r, line.g, line.b, signal.glitchLineOpacity() * alpha);
                batch.draw(white, x, y + height - top - 1, width, 1);
            }
            // Fixed work limit even on large portraits. Redrawing a frame does not advance the static.
            int flecks = Math.min(256, Math.round((signal.noiseDensity() + snow) * width * height / 12));
            if (flecks > 0) {
                noise.setSeed(snow > 0 ? snowFrame : step);
                float w = Math.min(6, width), h = Math.min(2, height);
                batch.setColor(1, 1, 1, alpha * Math.max(snow, signal.noiseOpacity()));
                for (int i = 0; i < flecks; i++) {
                    batch.draw(white, x + noise.nextFloat() * (width - w), y + noise.nextFloat() * (height - h), w, h);
                }
            }
        }
        brackets(batch, x, y, width, height, alpha * Math.min(1, boot * 1.5f));
        batch.setColor(before);
    }

    /** Clip the shifted strip in the portrait's own coordinates so adjacent atlas cells never bleed in. */
    private void strip(Batch batch, float x, float y, float width, float height, float top, float bottom, float shift) {
        float w = width - Math.abs(shift);
        if (w <= 0 || bottom <= top) { return; }
        float du = (picture.getU2() - picture.getU()) / width;
        float dv = (picture.getV2() - picture.getV()) / height;
        float u = picture.getU() + Math.max(0, -shift) * du;
        batch.draw(picture.getTexture(), x + Math.max(0, shift), y + height - bottom, w, bottom - top,
              u, picture.getV() + bottom * dv, u + w * du, picture.getV() + top * dv);
    }

    /** The feed's frame: a faint outline and bright corner brackets. */
    private void brackets(Batch batch, float x, float y, float width, float height, float alpha) {
        float thin = 1;
        batch.setColor(tint.r, tint.g, tint.b, .28f * alpha);
        batch.draw(white, x, y, width, thin);
        batch.draw(white, x, y + height - thin, width, thin);
        batch.draw(white, x, y, thin, height);
        batch.draw(white, x + width - thin, y, thin, height);
        float arm = Math.min(width, height) * .14f;
        float thick = 2;
        float out = 3;
        batch.setColor(tint.r, tint.g, tint.b, .95f * alpha);
        for (int corner = 0; corner < 4; corner++) {
            boolean right = (corner & 1) == 1;
            boolean top = corner >= 2;
            float cx = right ? x + width + out : x - out;
            float cy = top ? y + height + out : y - out;
            float sx = right ? -1 : 1;
            float sy = top ? -1 : 1;
            batch.draw(white, sx > 0 ? cx : cx - arm, sy > 0 ? cy : cy - thick, arm, thick);
            batch.draw(white, sx > 0 ? cx : cx - thick, sy > 0 ? cy : cy - arm, thick, arm);
        }
    }
}
