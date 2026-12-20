/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Random;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;

/** Lighting controls, weather motion and projection math for the Vulkan board. */
final class GpuAtmosphere {
    /** Balance between the ambient light and the spotlight (sun/moon) */
    static final float AMBIENT_LIGHT_BALANCE = 0.20f;
    /** Maximum local deviation from the shared ground-layer height, in terrain levels. */
    static final float FOG_HEIGHT_VARIATION = 1.25f;
    static final float FOG_PER_LEVEL = .7f;
    static final float HAZE_PER_HEX = .035f;
    /** Thins the spaces between fog banks; 0 gives a uniform layer, 1 permits clear gaps. */
    static final float FOG_DENSITY_VARIATION = 0.85f;
    /** Gentle intrinsic fog travel in hex widths per second when the scenario wind is calm. */
    static final float FOG_CALM_DRIFT = 0.2f;
    /** Fog travel at full wind strength, in hex widths per second: the whole layer's speed ceiling. */
    static final float FOG_WIND_DRIFT = 0.6f;
    static final float MAX_SAND_OPACITY = 0.25f;
    static final float HEAT_GLOW_STRENGTH = 0.12f;
    /** Particle colors are authored bright, so they take this share of the light on level ground. */
    private static final float PARTICLE_ALBEDO = 0.4f;
    /** Below this display brightness each hex uses white neutral ink; otherwise black. Zero disables adaptation. */
    static final float OVERLAY_BRIGHTNESS_THRESHOLD = 0.04f;
    /** A learned hex changes ink only beyond this small display-brightness band around the threshold. */
    static final float OVERLAY_BRIGHTNESS_HYSTERESIS = .02f;
    /** Number of horizontal strips for interpolating the backdrop gradient. */
    static final int BACKDROP_ROWS = 32;

    private GpuAtmosphere() { }

    /** Local visual controls; weather and pressure still come from the scenario snapshot. */
    record Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
          float fogHeightVariation, float fogDensityVariation, float moonShadowContrast, float taintStrength, float fogCalmDrift,
          float whiteBalance, float tint, float saturation, float contrast,
          float shadowStrength, float ambientShare, float skyContribution, GpuLightingEnvironment environmentImage,
          boolean lightingSky) {
        static final Options DEFAULTS = new Options(0.5f, false);

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
              float fogHeightVariation, float fogDensityVariation, float moonShadowContrast, float taintStrength,
              float fogCalmDrift, float whiteBalance, float tint, float saturation, float contrast) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, fogHeightVariation, fogDensityVariation,
                  moonShadowContrast, taintStrength, fogCalmDrift, whiteBalance, tint, saturation, contrast,
                  1, AMBIENT_LIGHT_BALANCE, 1, null, false);
        }

        Options(float rays, boolean fixedSun) {
            this(rays, fixedSun, 0.45f, 0.75f);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, 0.35f);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, FOG_HEIGHT_VARIATION, FOG_DENSITY_VARIATION);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
              float fogHeightVariation, float fogDensityVariation) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, fogHeightVariation, fogDensityVariation,
                  BoardAtmosphere.MOONLIGHT_SHADOW_CONTRAST);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
              float fogHeightVariation, float fogDensityVariation, float moonShadowContrast) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, fogHeightVariation, fogDensityVariation,
                  moonShadowContrast, BoardAtmosphere.DEFAULT_TAINT_STRENGTH);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
              float fogHeightVariation, float fogDensityVariation, float moonShadowContrast, float taintStrength) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, fogHeightVariation, fogDensityVariation,
                  moonShadowContrast, taintStrength, FOG_CALM_DRIFT);
        }

        Options(float rays, boolean fixedSun, float minCloudShadow, float maxCloudShadow, float sunGlare,
              float fogHeightVariation, float fogDensityVariation, float moonShadowContrast, float taintStrength, float fogCalmDrift) {
            this(rays, fixedSun, minCloudShadow, maxCloudShadow, sunGlare, fogHeightVariation, fogDensityVariation,
                  moonShadowContrast, taintStrength, fogCalmDrift, 0, 0, 1, 1);
        }

        Options {
            if (!Float.isFinite(rays) || !Float.isFinite(minCloudShadow) || !Float.isFinite(maxCloudShadow)
                  || !Float.isFinite(sunGlare) || !Float.isFinite(fogHeightVariation) || !Float.isFinite(fogDensityVariation)
                  || !Float.isFinite(moonShadowContrast) || !Float.isFinite(taintStrength) || !Float.isFinite(fogCalmDrift)
                  || !Float.isFinite(whiteBalance) || !Float.isFinite(tint) || !Float.isFinite(saturation) || !Float.isFinite(contrast)
                  || !Float.isFinite(shadowStrength) || !Float.isFinite(ambientShare) || !Float.isFinite(skyContribution)) {
                throw new IllegalArgumentException("Atmosphere controls must be finite");
            }
            rays = MathUtils.clamp(rays, 0, 2);
            minCloudShadow = MathUtils.clamp(minCloudShadow, 0, 1);
            maxCloudShadow = MathUtils.clamp(maxCloudShadow, minCloudShadow, 1);
            sunGlare = MathUtils.clamp(sunGlare, 0, 1);
            fogHeightVariation = MathUtils.clamp(fogHeightVariation, 0, 4);
            fogDensityVariation = MathUtils.clamp(fogDensityVariation, 0, 1);
            moonShadowContrast = MathUtils.clamp(moonShadowContrast, 0, 1);
            taintStrength = MathUtils.clamp(taintStrength, 0, 10);
            fogCalmDrift = MathUtils.clamp(fogCalmDrift, 0, 2);
            whiteBalance = MathUtils.clamp(whiteBalance, -1, 1);
            tint = MathUtils.clamp(tint, -1, 1);
            saturation = MathUtils.clamp(saturation, 0, 2);
            contrast = MathUtils.clamp(contrast, .5f, 1.5f);
            shadowStrength = MathUtils.clamp(shadowStrength, 0, 1);
            ambientShare = MathUtils.clamp(ambientShare, 0, 1);
            skyContribution = MathUtils.clamp(skyContribution, 0, 2);
        }

        float cloudShadowStrength(float cover) {
            return BoardClouds.shadowStrength(cover, minCloudShadow, maxCloudShadow);
        }

        BoardAtmosphere.Lighting tune(BoardAtmosphere.Lighting base) {
            return base.tuned(shadowStrength, ambientShare, skyContribution, environmentImage);
        }

        /** Relative cool/warm and green/magenta gains, normalized to preserve neutral-gray luminance. */
        void updateWhiteBalance(Options previous, Vector3 shift) {
            if (whiteBalance == previous.whiteBalance && tint == previous.tint) { return; }
            float red = (float) Math.pow(2, .5f * whiteBalance + .25f * tint);
            float green = (float) Math.pow(2, -.25f * tint);
            float blue = (float) Math.pow(2, -.5f * whiteBalance + .25f * tint);
            float luminance = .2126f * red + .7152f * green + .0722f * blue;
            shift.set(red / luminance - 1, green / luminance - 1, blue / luminance - 1);
        }
    }

    /** Render-owned integrated travel in periodic noise cells, shared by both board cameras. */
    static final class GroundMotion {
        final Vector2 fog = new Vector2();
        final Vector2 sand = new Vector2();
        final Vector3 prevailing = new Vector3(0, 1, 0);
        private final Vector3 wind = new Vector3();
        // Preserve small frame increments even just below the noise period.
        double grains, crossGrains;
        private double fogSeconds;

        void advance(BoardAtmosphere.Effects effects, float delta) {
            advance(effects, delta, FOG_CALM_DRIFT);
        }

        void advance(BoardAtmosphere.Effects effects, float delta, float calmDrift) {
            advance(effects, delta, calmDrift, 0);
        }

        void advance(BoardAtmosphere.Effects effects, float delta, float calmDrift, float seconds) {
            float elapsed = Float.isFinite(delta) ? MathUtils.clamp(delta, 0, 0.1f) : 0;
            effects.windVector(prevailing);
            if (elapsed == 0) { return; }
            BoardWind.sample(prevailing, seconds, wind);
            // Slowly bending calm flow, blended into the chosen wind vector by light-gale strength.
            // Integrate at the frame midpoint, in the existing noise coordinates: no new shader work.
            float angle = 35 + 30 * (float) Math.sin((fogSeconds + elapsed * 0.5) * Math.PI * 2 / 48);
            fogSeconds = (fogSeconds + elapsed) % 48;
            float windBlend = MathUtils.clamp(wind.z / 0.2f, 0, 1);
            float fogX = MathUtils.lerp(MathUtils.sinDeg(angle) * calmDrift, wind.x * wind.z * FOG_WIND_DRIFT, windBlend);
            float fogY = MathUtils.lerp(MathUtils.cosDeg(angle) * calmDrift, wind.y * wind.z * FOG_WIND_DRIFT, windBlend);
            move(fog, fogX, fogY, elapsed * 0.5f);
            float travel = elapsed * (0.65f + 1.5f * wind.z);
            move(sand, wind.x, wind.y, travel * 0.5f);
            // Move grains with the same gust as the dust bank. Project displacement onto the fixed noise axes
            // (24 and 72 cells per hex in weather-sand.glsl) so a gust cannot rotate the whole field.
            float along = wind.x * prevailing.x + wind.y * prevailing.y;
            float across = wind.y * prevailing.x - wind.x * prevailing.y;
            grains = wrap(grains + travel * along * 24);
            crossGrains = wrap(crossGrains + travel * across * 72);
        }

        private static void move(Vector2 offset, float x, float y, float distance) {
            offset.set((float) wrap(offset.x + x * distance), (float) wrap(offset.y + y * distance));
        }

        private static double wrap(double value) {
            return value - Math.floor(value / 256) * 256;
        }
    }

    /** Periodic 256 by 256 RG8 noise. Green samples the adjacent slice of the same field. */
    static byte[] noiseRg() {
        Random random = new Random(0x4d4d434c);
        byte[] values = new byte[256 * 256 * 2];
        for (int i = 0; i < values.length; i += 2) { values[i] = (byte) random.nextInt(256); }
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                int adjacent = ((y + 17) % 256) * 256 + (x + 37) % 256;
                values[2 * (y * 256 + x) + 1] = values[2 * adjacent];
            }
        }
        return values;
    }

    /** Linear light for smoke, spray and precipitation blended into the HDR scene. */
    static Color sceneParticleLight(BoardAtmosphere.Lighting lighting) {
        Color ground = lighting.groundLight();
        ground.r *= PARTICLE_ALBEDO;
        ground.g *= PARTICLE_ALBEDO;
        ground.b *= PARTICLE_ALBEDO;
        return ground;
    }

    /** The scene's pixels along one axis at a render resolution {@code scale}, never fewer than one. */
    static int scaled(int pixels, float scale) {
        return Math.max(1, Math.round(pixels * scale));
    }

    /** Display-linear RGB with glare falloff, then the fireball in bottom-up UVs and the viewport aspect. */
    static void projectFlash(Camera camera, GpuArtilleryBlast.Flash flash, Vector3 screen, float[] out, int offset) {
        out[offset] = flash.intensity();
        if (flash.intensity() == 0) { return; }
        out[offset + 1] = flash.intensity() * (.97f - .37f * flash.warmth());
        out[offset + 2] = flash.intensity() * (.9f - .62f * flash.warmth());
        out[offset + 3] = 7;
        boolean ahead = camera.direction.dot(screen.set(flash.centre()).sub(camera.position)) > 0;
        if (ahead) { camera.project(screen.set(flash.centre()), 0, 0, 1, 1); }
        out[offset + 4] = ahead ? screen.x : -10;
        out[offset + 5] = ahead ? screen.y : -10;
        out[offset + 6] = camera.viewportWidth / camera.viewportHeight;
    }

    /** Glare follows the viewing angle and perspective field of view independently of camera position. */
    static float sunGlare(Camera camera, boolean enabled, BoardAtmosphere.Settings settings, Options options,
          BoardAtmosphere.Lighting worldLighting, BoardAtmosphere.Lighting lighting, Vector3 glareRight, float[] glare) {
        float aspect = camera.viewportWidth / Math.max(1, camera.viewportHeight);
        glare[3] = aspect;
        float forward = -camera.direction.dot(lighting.direction());
        // The glare takes the sun's normalized color, and its brightness up to that of a full-strength sun.
        float peak = Math.max(worldLighting.direct().r, Math.max(worldLighting.direct().g, worldLighting.direct().b));
        if (!enabled || options.sunGlare() == 0 || !lighting.sunlight() || peak <= 0 || forward <= 0.15f) {
            glare[2] = 0;
            return 0;
        }
        glareRight.set(camera.direction).crs(camera.up).nor();
        // Orthographic views retain the approximately 80-degree angular field used for their distant sky.
        float projection = (camera.projection.val[Matrix4.M33] == 0
              ? 2 / camera.projection.val[Matrix4.M11] : 1.7f) * forward;
        float x = 0.5f - glareRight.dot(lighting.direction()) / (projection * aspect);
        float y = 0.5f - camera.up.dot(lighting.direction()) / projection;
        float facing = MathUtils.clamp((forward - 0.15f) / 0.6f, 0, 1);
        facing *= facing * (3 - 2 * facing);
        float outside = Math.max(Math.max(-x, x - 1) * aspect, Math.max(-y, y - 1));
        float edge = 1 - MathUtils.clamp(outside / 0.25f, 0, 1);
        edge *= edge * (3 - 2 * edge);
        // Use world-source energy/elevation even in fixed-sun mode, whose surface-light compensation varies with tilt.
        float horizon = 0.35f + 0.65f * (1 - Math.abs(worldLighting.direction().z));
        float clear = 1 - settings.clouds() * (settings.pressure().isThin() ? 0.35f : 0.95f);
        float visibility = clear * clear * (1 - settings.fog() * 0.8f) * (1 - settings.haze() * 0.4f);
        glare[0] = x;
        glare[1] = y;
        glare[2] = options.sunGlare() * Math.min(1, peak) * horizon * facing * edge * visibility;
        return glare[2];
    }

    /** Cache elevation bounds by terrain revision. A renderer can outlive a closed board. */
    static final class GroundBounds {
        private WeakReference<List<BoardScene.Tile>> tiles = new WeakReference<>(null);
        private float level;
        float base;
        float sand;
        float hollow;

        void update(BoardScene board) {
            if (tiles.get() == board.tiles() && level == BoardGeometry.level()) { return; }
            tiles = new WeakReference<>(board.tiles());
            level = BoardGeometry.level();
            base = BoardGeometry.weatherBase(board);
            sand = BoardGeometry.sandBase(board);
            hollow = (float) board.tiles().stream().mapToDouble(BoardRelief::headroom).max().orElse(0);
        }
    }
}
