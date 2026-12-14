/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.BATCH_VERTEX;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.NOISE;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.boxBlur;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.byteOf;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.compile;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.fill;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.luminance;
import static megamek.client.ui.clientGUI.boardview.gpu.StartCommandEffects.smoothstep;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;

/**
 * A battle's start screen effects ({@link StartScreenContent.Ambience#BATTLE}), subtle touches over the art once it is
 * in: now and then a beam weapon fires again, flaring along its length with a bolt running out from the muzzle; fires,
 * explosions and tracers flicker and flare at their own times; and the air shimmers above them. The beams and fires
 * are found in the art itself, so any art works, and art with none of them shows plainly.
 *
 * <p>GPU thread only. When a shader does not compile, {@link #ready} is false and the screen shows the art plainly.</p>
 */
final class StartBattleEffects implements Disposable {
    /** The art is searched at this many times smaller than the window: beams are thin and vanish when smaller. */
    private static final int DETECT_DIVISOR = 2;
    /** The widest the art is searched at, which keeps the search quick on very large windows. */
    private static final int DETECT_MAX_WIDTH = 1280;
    /** The most beams that fire; the longest are kept. */
    static final int MAX_BEAMS = 6;

    /**
     * Light added over the art. Fires (red: their glow) flicker, and now and then burst: an explosion that starts
     * white-hot at the fire's core ({@code u_blasts} red: how near the core, 1 at its hottest), billows out with a
     * churning edge, cools through orange to a dull red and falls back inward. Each fire ({@code u_blasts} green: its
     * phase, none for 0) bursts every several seconds at uneven times, some bursts bigger than others. Each beam fires
     * every few seconds, flashing along its length and around its muzzle as a bolt runs out to its far end, and
     * shimmers faintly between shots. Blue holds how much the screen shades the art.
     */
    private static final String GLOW_FRAGMENT = """
          #define BEAMS %1$d
          uniform sampler2D u_texture;
          uniform sampler2D u_blasts;
          uniform float u_time;
          uniform float u_strength;
          uniform vec2 u_size;
          uniform float u_width;
          uniform vec4 u_beams[BEAMS];
          uniform vec4 u_colours[BEAMS];
          uniform int u_count;
          varying vec2 v_texCoords;
          """.formatted(MAX_BEAMS) + NOISE + """
          float since(float phase, float period) {
              return fract(u_time / period + phase) * period;
          }
          vec3 burst(float s, float size, float core, float churn) {
              if (s < 0.0 || s > 1.8) {
                  return vec3(0.0);
              }
              float grow = 1.0 - exp(-s * 14.0);
              float edge = 1.0 - size * grow * (1.0 - smoothstep(0.2, 1.5, s));
              float front = smoothstep(edge - 0.12, edge + 0.04, core + churn * (0.12 + 0.3 * grow));
              float heat = exp(-s * 3.2) * (0.55 + 0.45 * core);
              vec3 colour = mix(vec3(0.55, 0.1, 0.02), vec3(1.0, 0.5, 0.12), smoothstep(0.06, 0.4, heat));
              colour = mix(colour, vec3(1.0, 0.93, 0.75), smoothstep(0.45, 0.85, heat));
              return colour * front * exp(-s * 2.0) * size;
          }
          vec3 explosion(float phase, float core, float churn) {
              float period = 3.8 + 3.5 * fract(phase * 7.31);
              float cycles = u_time / period + phase * 13.0;
              vec3 light = vec3(0.0);
              for (int j = 0; j < 2; j++) {
                  float cycle = floor(cycles) - float(j);
                  float h = hash(vec2(cycle, phase * 17.0));
                  if (h < 0.25) {
                      continue;
                  }
                  float s = (cycles - cycle - fract(h * 7.13) * 0.65) * period;
                  light += burst(s, 0.55 + 0.45 * fract(h * 3.91), core, churn);
              }
              return light;
          }
          void main() {
              vec4 mask = texture2D(u_texture, v_texCoords);
              vec3 light = vec3(0.0);
              if (mask.r > 0.004) {
                  float flicker = 0.55 + 0.45 * noise(v_texCoords * vec2(14.0, 9.0)
                        + vec2(u_time * 0.6, -u_time * 1.4));
                  light += vec3(1.0, 0.62, 0.28) * mask.r * flicker * 0.12;
                  vec4 blast = texture2D(u_blasts, v_texCoords);
                  if (blast.g > 0.02) {
                      float churn = noise(v_texCoords * vec2(64.0, 36.0) + vec2(u_time * 1.1, -u_time * 2.3))
                            - 0.5;
                      light += explosion(blast.g, blast.r, churn) * mask.r * 0.75;
                  }
              }
              vec2 p = v_texCoords * u_size;
              for (int i = 0; i < BEAMS; i++) {
                  if (i >= u_count) {
                      break;
                  }
                  vec2 a = u_beams[i].xy * u_size;
                  vec2 ab = u_beams[i].zw * u_size - a;
                  float len = max(length(ab), 1.0);
                  float along = clamp(dot(p - a, ab) / (len * len), 0.0, 1.0);
                  float d = length(p - a - ab * along);
                  if (d > u_width * 8.0 && length(p - a) > u_width * 10.0) {
                      continue;
                  }
                  float phase = u_colours[i].a;
                  float s = since(phase, 4.5 + 4.0 * fract(phase * 5.3));
                  float flash = exp(-s * 4.5);
                  float bolt = exp(-pow((along - s * 2.4) * len / (u_width * 7.0), 2.0)) * (1.0 - step(0.6, s));
                  float shimmer = 0.05 + 0.05 * noise(vec2(along * len / (u_width * 3.0) - u_time * 5.0,
                        float(i) * 3.7));
                  float halo = exp(-d / u_width);
                  float core = exp(-d * d / (u_width * u_width * 0.12));
                  float muzzle = exp(-length(p - a) / (u_width * 2.5)) * flash;
                  float amount = halo * (shimmer + flash * 0.3 + bolt * 0.55) + core * (flash * 0.45 + bolt * 0.9)
                        + muzzle * 0.7;
                  light += u_colours[i].rgb * amount;
              }
              light *= mask.b * u_strength;
              gl_FragColor = vec4(min(light, vec3(1.0)), 1.0);
          }
          """;

    /**
     * The art again, shimmering in the hot air over fires: the art's pixels shift a little with rising noise where a
     * fire (the mask's green) lies just below, faded in over the plain art.
     */
    private static final String HAZE_FRAGMENT = """
          uniform sampler2D u_texture;
          uniform sampler2D u_mask;
          uniform float u_time;
          uniform float u_strength;
          uniform vec2 u_rise;
          uniform vec2 u_shift;
          varying vec2 v_texCoords;
          """ + NOISE + """
          void main() {
              float heat = 0.0;
              for (int k = 0; k < 7; k++) {
                  float below = texture2D(u_mask, v_texCoords + u_rise * float(k)).g;
                  heat = max(heat, below * (1.0 - float(k) / 7.0));
              }
              heat *= texture2D(u_mask, v_texCoords).b * u_strength;
              if (heat < 0.01) {
                  discard;
              }
              vec2 wobble = vec2(noise(v_texCoords * vec2(46.0, 24.0) + vec2(0.0, u_time * 1.9)),
                    noise(v_texCoords * vec2(40.0, 20.0) + vec2(5.2, u_time * 1.6))) - 0.5;
              vec4 art = texture2D(u_texture, v_texCoords + wobble * u_shift * heat);
              gl_FragColor = vec4(art.rgb, smoothstep(0.0, 0.3, heat));
          }
          """;

    /**
     * A beam found in the art: its muzzle and far end (fractions of the art, from the top left), its colour (0 to 1
     * each) and its length in pixels of the searched art.
     */
    record Beam(float muzzleU, float muzzleV, float endU, float endV, float[] colour, float length) { }

    private ShaderProgram glow;
    private ShaderProgram haze;
    private final boolean sprites = GpuHost.desktop != null;
    private Texture mask;
    private Texture blasts;
    private Texture streak;
    private List<Beam> beams = List.of();
    private final float[] beamEnds = new float[MAX_BEAMS * 4];
    private final float[] beamColours = new float[MAX_BEAMS * 4];
    private int bw;
    private int bh;

    StartBattleEffects() {
        if (sprites) { return; }
        glow = compile(BATCH_VERTEX, GLOW_FRAGMENT);
        haze = compile(BATCH_VERTEX, HAZE_FRAGMENT);
    }

    /** Whether the effects can draw; when not, the screen shows the art plainly. */
    boolean ready() {
        return sprites || glow != null && haze != null;
    }

    /** After the window's size changes. */
    void resize(int width, int height) {
        bw = width;
        bh = height;
    }

    /** The size the art is searched at for a window {@code pixels} wide or high, {@code width} the window's width. */
    static int detectSize(int pixels, int width) {
        double divisor = Math.max(DETECT_DIVISOR, (double) width / DETECT_MAX_WIDTH);
        return Math.max(1, (int) Math.round(pixels / divisor));
    }

    /** The beams found by the last {@link #findFire}, longest first. */
    List<Beam> beams() {
        return beams;
    }

    /**
     * Finds the beams and fires in {@code art}, the art as drawn on the screen at a smaller size, and how much the
     * screen shades it from {@code shading}, white shaded the same way at the same size.
     */
    void findFire(BufferedImage art, BufferedImage shading) {
        int width = art.getWidth();
        int height = art.getHeight();
        int[] rgb = art.getRGB(0, 0, width, height, null, 0, width);
        float[] lum = new float[rgb.length];
        float[] fire = new float[rgb.length];
        for (int i = 0; i < rgb.length; i++) {
            lum[i] = luminance(rgb[i]);
            fire[i] = fireLight(rgb[i]);
        }
        int radius = Math.max(1, Math.round(width * 0.004f));
        float[] around = boxBlur(boxBlur(lum, width, height, radius, true), width, height, radius, false);
        float[] beam = new float[rgb.length];
        for (int i = 0; i < rgb.length; i++) {
            beam[i] = beamLight(rgb[i], lum[i] - around[i]);
        }
        beams = beams(beam, rgb, width, height);
        packBeams();

        int glowRadius = Math.max(1, Math.round(width * 0.008f));
        float[] halo = fire;
        for (int pass = 0; pass < 2; pass++) {
            halo = boxBlur(boxBlur(halo, width, height, glowRadius, true), width, height, glowRadius, false);
        }
        float[] heat = boxBlur(boxBlur(fire, width, height, radius, true), width, height, radius, false);
        int[] fires = fires(halo, width, height);
        float[] cores = cores(halo, fires);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        BufferedImage blastImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] packed = new int[rgb.length];
        int[] blastPacked = new int[rgb.length];
        for (int i = 0; i < rgb.length; i++) {
            float phase = fires[i] == 0 ? 0 : 0.05f + 0.95f * StartCommandEffects.screenPhase(fires[i]);
            float shade = luminance(shading.getRGB(i % width, i / width));
            if (sprites) {
                packed[i] = (byteOf(halo[i] * shade) << 24) | 0xFFA13B;
                blastPacked[i] = (byteOf(heat[i] * cores[i] * shade * .65f) << 24) | 0xFFF8CF;
                continue;
            }
            packed[i] = 0xFF000000 | (byteOf(halo[i] * 1.8f) << 16) | (byteOf(heat[i] * 1.5f) << 8) | byteOf(shade);
            blastPacked[i] = 0xFF000000 | (byteOf(cores[i]) << 16) | (byteOf(phase) << 8);
        }
        image.setRGB(0, 0, width, height, packed, 0, width);
        blastImage.setRGB(0, 0, width, height, blastPacked, 0, width);
        for (Texture old : new Texture[] { mask, blasts }) {
            if (old != null) {
                old.dispose();
            }
        }
        mask = GpuStartScreen.texture(image, false);
        blasts = GpuStartScreen.texture(blastImage, false);
        if (sprites && streak == null) {
            var highlight = new BufferedImage(64, 16, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 64; x++) {
                    double dx = (x - 31.5) / 14, dy = (y - 7.5) / 3;
                    int alpha = byteOf((float) Math.exp(-dx * dx - dy * dy));
                    highlight.setRGB(x, y, (alpha << 24) | 0xFFFFFF);
                }
            }
            streak = GpuStartScreen.texture(highlight, false);
        }
    }

    /**
     * How near each pixel is to its fire's core: its {@code glow} over the fire's brightest, 1 at the hottest point and
     * falling off to the fire's edge; 0 where {@code fires} (as {@link #fires} numbers them) has none.
     */
    static float[] cores(float[] glow, int[] fires) {
        int count = 0;
        for (int fire : fires) {
            count = Math.max(count, fire);
        }
        float[] peak = new float[count + 1];
        for (int i = 0; i < glow.length; i++) {
            peak[fires[i]] = Math.max(peak[fires[i]], glow[i]);
        }
        float[] cores = new float[glow.length];
        for (int i = 0; i < glow.length; i++) {
            if (fires[i] != 0 && peak[fires[i]] > 0) {
                cores[i] = glow[i] / peak[fires[i]];
            }
        }
        return cores;
    }

    private void packBeams() {
        Arrays.fill(beamEnds, 0);
        Arrays.fill(beamColours, 0);
        for (int i = 0; i < beams.size(); i++) {
            Beam beam = beams.get(i);
            beamEnds[i * 4] = beam.muzzleU();
            beamEnds[i * 4 + 1] = beam.muzzleV();
            beamEnds[i * 4 + 2] = beam.endU();
            beamEnds[i * 4 + 3] = beam.endV();
            System.arraycopy(beam.colour(), 0, beamColours, i * 4, 3);
            beamColours[i * 4 + 3] = StartCommandEffects.screenPhase(i + 1);
        }
    }

    /**
     * How much a pixel is fire, an explosion, a muzzle flash or a tracer: bright, orange to yellow, its red well
     * above its blue.
     */
    static float fireLight(int rgb) {
        float r = ((rgb >> 16) & 0xFF) / 255f;
        float g = ((rgb >> 8) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        return smoothstep(0.55f, 0.8f, luminance(rgb)) * smoothstep(0.25f, 0.45f, r - b)
              * smoothstep(0.3f, 0.5f, g - b * 0.5f);
    }

    /**
     * How much a pixel is part of a beam: bright, not plainly warm (a beam's core burns white, its tint only in its
     * halo), and brighter than the art around it by {@code lift}, which picks out thin bright lines and leaves the
     * open sky.
     */
    static float beamLight(int rgb, float lift) {
        float r = ((rgb >> 16) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        return smoothstep(0.06f, 0.16f, lift) * smoothstep(0.5f, 0.75f, luminance(rgb))
              * smoothstep(-0.12f, -0.04f, b - r);
    }

    /**
     * The beams in {@code light} (0 to 1 a pixel, rows from the top) of art whose pixels are {@code rgb}: the long,
     * straight lines among its bright patches, which leaves out sparks, rotor blades and the edges of clouds. A beam
     * running out of the picture fires from its end inside it; one wholly inside fires from the end its muzzle flash
     * lights, the brighter.
     */
    static List<Beam> beams(float[] light, int[] rgb, int width, int height) {
        int[] labels = new int[light.length];
        int[] queue = new int[light.length];
        List<Beam> found = new ArrayList<>();
        int count = 0;
        for (int seed = 0; seed < light.length; seed++) {
            if (labels[seed] != 0 || light[seed] < 0.2f) {
                continue;
            }
            int size = label8(light, width, height, seed, ++count, labels, queue);
            Beam beam = size < 8 ? null : line(queue, size, light, rgb, width, height);
            if (beam != null) {
                found.add(beam);
            }
        }
        found.sort(Comparator.comparingDouble(Beam::length).reversed());
        return List.copyOf(found.subList(0, Math.min(MAX_BEAMS, found.size())));
    }

    /**
     * Labels the pixels joined to {@code seed}, side by side or corner to corner as a thin slanting line is, where
     * {@code light} reaches 0.2; leaves them at the start of {@code queue} and returns how many there are.
     */
    private static int label8(float[] light, int width, int height, int seed, int label, int[] labels, int[] queue) {
        int head = 0;
        int tail = 0;
        labels[seed] = label;
        queue[tail++] = seed;
        while (head < tail) {
            int i = queue[head++];
            int x = i % width;
            int y = i / width;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) {
                        continue;
                    }
                    int next = ny * width + nx;
                    if (labels[next] == 0 && light[next] >= 0.2f) {
                        labels[next] = label;
                        queue[tail++] = next;
                    }
                }
            }
        }
        return tail;
    }

    /** The patch of the first {@code size} pixels of {@code pixels} as a beam, or null when it is not a long line. */
    private static Beam line(int[] pixels, int size, float[] light, int[] rgb, int width, int height) {
        double meanX = 0;
        double meanY = 0;
        for (int k = 0; k < size; k++) {
            meanX += pixels[k] % width;
            meanY += pixels[k] / width;
        }
        meanX /= size;
        meanY /= size;
        double xx = 0;
        double xy = 0;
        double yy = 0;
        for (int k = 0; k < size; k++) {
            double dx = pixels[k] % width - meanX;
            double dy = pixels[k] / width - meanY;
            xx += dx * dx;
            xy += dx * dy;
            yy += dy * dy;
        }
        xx /= size;
        xy /= size;
        yy /= size;
        double half = (xx + yy) / 2;
        double spread = Math.sqrt((xx - yy) * (xx - yy) / 4 + xy * xy);
        double minor = Math.sqrt(Math.max(0, half - spread));
        double angle = 0.5 * Math.atan2(2 * xy, xx - yy);
        double dirX = Math.cos(angle);
        double dirY = Math.sin(angle);
        double low = Double.MAX_VALUE;
        double high = -Double.MAX_VALUE;
        double red = 0;
        double green = 0;
        double blue = 0;
        double weight = 0;
        for (int k = 0; k < size; k++) {
            int i = pixels[k];
            double along = (i % width - meanX) * dirX + (i / width - meanY) * dirY;
            low = Math.min(low, along);
            high = Math.max(high, along);
            red += light[i] * ((rgb[i] >> 16) & 0xFF);
            green += light[i] * ((rgb[i] >> 8) & 0xFF);
            blue += light[i] * (rgb[i] & 0xFF);
            weight += light[i];
        }
        double length = high - low;
        // A lit metal edge is as long and straight as a beam but a little warmer than white on the whole
        if (length < width * 0.08 || minor > Math.max(width * 0.0016, length * 0.03) || blue < red) {
            return null;
        }
        double x0 = meanX + dirX * low + 0.5;
        double y0 = meanY + dirY * low + 0.5;
        double x1 = meanX + dirX * high + 0.5;
        double y1 = meanY + dirY * high + 0.5;
        double inside0 = Math.min(Math.min(x0, width - x0), Math.min(y0, height - y0));
        double inside1 = Math.min(Math.min(x1, width - x1), Math.min(y1, height - y1));
        double edge = width * 0.02;
        boolean fromFirst;
        if ((inside0 < edge) != (inside1 < edge)) {
            fromFirst = inside1 < edge;
        } else {
            int radius = Math.max(2, Math.round(width * 0.008f));
            double glow0 = brightnessAround(rgb, width, height, x0, y0, radius);
            double glow1 = brightnessAround(rgb, width, height, x1, y1, radius);
            fromFirst = Math.abs(glow0 - glow1) > 0.02 ? glow0 > glow1 : x0 <= x1;
        }
        float[] colour = beamColour(red / weight, green / weight, blue / weight);
        return fromFirst
              ? new Beam((float) (x0 / width), (float) (y0 / height), (float) (x1 / width), (float) (y1 / height),
              colour, (float) length)
              : new Beam((float) (x1 / width), (float) (y1 / height), (float) (x0 / width), (float) (y0 / height),
              colour, (float) length);
    }

    /** The art's average brightness (0 to 1) within {@code radius} pixels of ({@code x}, {@code y}). */
    private static double brightnessAround(int[] rgb, int width, int height, double x, double y, int radius) {
        double sum = 0;
        int count = 0;
        int cx = (int) x;
        int cy = (int) y;
        for (int py = Math.max(0, cy - radius); py <= Math.min(height - 1, cy + radius); py++) {
            for (int px = Math.max(0, cx - radius); px <= Math.min(width - 1, cx + radius); px++) {
                if ((px - cx) * (px - cx) + (py - cy) * (py - cy) <= radius * radius) {
                    sum += luminance(rgb[py * width + px]);
                    count++;
                }
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /** A beam's glow from its pixels' average colour (0 to 255 each): as bright as it goes and a little richer. */
    static float[] beamColour(double red, double green, double blue) {
        double top = Math.max(1, Math.max(red, Math.max(green, blue)));
        float[] colour = new float[3];
        double[] channels = { red / top, green / top, blue / top };
        for (int c = 0; c < 3; c++) {
            colour[c] = (float) Math.max(0, Math.min(1, 1 - (1 - channels[c]) * 1.8));
        }
        return colour;
    }

    /** Each fire in {@code glow} (0 to 1 a pixel, rows from the top) numbered from 1; 0 where there is none. */
    static int[] fires(float[] glow, int width, int height) {
        int[] fires = new int[glow.length];
        int[] queue = new int[glow.length];
        int count = 0;
        for (int i = 0; i < glow.length; i++) {
            if (fires[i] == 0 && glow[i] >= 0.03f) {
                fill(glow, width, height, i, 0.03f, fires, ++count, queue);
            }
        }
        return fires;
    }

    /**
     * Draws the heat haze over fires and then the light of the fires and beams over the art, at {@code strength} (0
     * to 1), {@code time} seconds into their motion; {@code backdrop} is the art as the screen shows it.
     */
    void drawAmbience(Batch batch, Texture backdrop, float time, float strength) {
        if (mask == null || strength <= 0) {
            return;
        }
        if (sprites) {
            drawSprites(batch, time, strength);
            return;
        }
        mask.bind(1);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        batch.setShader(haze);
        batch.begin();
        haze.setUniformi("u_mask", 1);
        haze.setUniformf("u_time", time);
        haze.setUniformf("u_strength", strength);
        haze.setUniformf("u_rise", 0, 0.018f);
        haze.setUniformf("u_shift", 3.5f / Math.max(1, bw), 2.5f / Math.max(1, bh));
        batch.draw(backdrop, 0, 0, bw, bh);
        batch.end();

        batch.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE);
        blasts.bind(2);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        batch.setShader(glow);
        batch.begin();
        glow.setUniformi("u_blasts", 2);
        glow.setUniformf("u_time", time);
        glow.setUniformf("u_strength", strength);
        glow.setUniformf("u_size", bw, bh);
        glow.setUniformf("u_width", Math.max(1.5f, bw * 0.0022f));
        glow.setUniform4fv("u_beams", beamEnds, 0, beamEnds.length);
        glow.setUniform4fv("u_colours", beamColours, 0, beamColours.length);
        glow.setUniformi("u_count", beams.size());
        batch.draw(mask, 0, 0, bw, bh);
        batch.end();
        batch.setShader(null);
        batch.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
    }

    /** Keep the launcher on its UI pipeline. The two fire layers and the moving glints share the artwork analysis. */
    private void drawSprites(Batch batch, float time, float strength) {
        batch.begin();
        float pulse = (float) (.55 + .14 * Math.sin(time * 3.1) + .1 * Math.sin(time * 7.4));
        batch.setColor(1, 1, 1, strength * pulse);
        batch.draw(mask, 0, 0, bw, bh);
        batch.setColor(1, 1, 1, strength * (float) (.3 + .2 * Math.sin(time * 4.9)));
        batch.draw(blasts, 0, 0, bw, bh);
        float width = Math.max(1.5f, bw * .0022f);
        for (int i = 0; i < beams.size(); i++) {
            float phase = beamColours[i * 4 + 3];
            float period = 4.5f + 4 * (phase * 5.3f % 1);
            float age = (time + phase * period) % period;
            if (age >= .5f) { continue; }
            Beam beam = beams.get(i);
            float u = Math.min(1, age * 2.4f);
            float dx = (beam.endU() - beam.muzzleU()) * bw;
            float dy = (beam.muzzleV() - beam.endV()) * bh;
            float x = beam.muzzleU() * bw + dx * u, y = (1 - beam.muzzleV()) * bh + dy * u;
            var color = beam.colour();
            batch.setColor(color[0], color[1], color[2], strength * (1 - age * 2));
            batch.draw(streak, x - width * 12, y - width * 3, width * 12, width * 3,
                  width * 24, width * 6, 1, 1, (float) Math.toDegrees(Math.atan2(dy, dx)), 0, 0, 64, 16, false, false);
        }
        batch.setColor(1, 1, 1, 1);
        batch.end();
    }

    @Override
    public void dispose() {
        for (Disposable disposable : new Disposable[] { glow, haze, mask, blasts, streak }) {
            if (disposable != null) {
                disposable.dispose();
            }
        }
        glow = null;
        haze = null;
        mask = null;
        blasts = null;
        streak = null;
    }
}
