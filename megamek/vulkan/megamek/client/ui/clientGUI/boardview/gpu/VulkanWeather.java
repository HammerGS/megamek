/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCloudField;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanVolumes;

/** Ground weather and foreground precipitation share the session clock across terrain edits. */
final class VulkanWeather {
    final VulkanVolumes volumes;
    final BoardClouds clouds = new BoardClouds();
    // A new terrain mesh must inherit the wind turns already seen by the rain and water.
    final BoardWind.Motion surfaceWind = new BoardWind.Motion();
    private final VulkanCloudField field;
    private boolean cloudy, direct;
    private final VulkanPrecipitation precipitation;
    private final GpuAtmosphere.GroundMotion drift = new GpuAtmosphere.GroundMotion();
    private final Matrix4 inverse = new Matrix4();
    private final float[] layer = new float[32];
    private final GpuAtmosphere.GroundBounds bounds = new GpuAtmosphere.GroundBounds();
    private float calmDrift = GpuAtmosphere.FOG_CALM_DRIFT;
    private boolean scattering;
    boolean depthCues, vignette;
    private final Color haze = new Color();
    private final float[] lens = new float[12];
    private boolean focused;
    private float elapsedFocus;

    VulkanWeather(VulkanVolumes volumes, VulkanCloudField field, VulkanPrecipitation precipitation) {
        this.volumes = volumes;
        this.field = field;
        this.precipitation = precipitation;
    }

    void configure(BoardScene scene, BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting,
          boolean space) {
        cloudy = !space && settings.clouds() > 0;
        if (cloudy) { clouds.strength(GpuAtmosphere.Options.DEFAULTS.cloudShadowStrength(settings.clouds())); }
        var effects = settings.effects();
        scattering = settings.fog() > 0 || settings.haze() > 0 || effects.sand() > 0;
        float exposure = lighting.exposure(settings.exposure());
        BoardAtmosphere.depthHaze(lighting, settings.pressure().isVacuum(), haze);
        lens[4] = haze.r * exposure;
        lens[5] = haze.g * exposure;
        lens[6] = haze.b * exposure;
        relight(scene, settings, lighting, exposure);
        if (!scattering) { return; }
        bounds.update(scene);
        float level = BoardGeometry.level();
        float width = BoardGeometry.width();
        layer[0] = scene.width();
        layer[1] = scene.height();
        layer[2] = width;
        layer[3] = BoardGeometry.height();
        layer[4] = settings.fog() * GpuAtmosphere.FOG_PER_LEVEL / level;
        layer[5] = settings.groundLayerHeight() * level;
        layer[6] = bounds.base;
        layer[7] = settings.haze() * GpuAtmosphere.HAZE_PER_HEX / width;
        layer[8] = GpuAtmosphere.FOG_HEIGHT_VARIATION * level;
        layer[9] = GpuAtmosphere.FOG_DENSITY_VARIATION;
        layer[10] = level * .25f;
        layer[11] = bounds.hollow;
        layer[12] = lighting.fog().r * exposure;
        layer[13] = lighting.fog().g * exposure;
        layer[14] = lighting.fog().b * exposure;
        layer[15] = BoardAtmosphere.MAX_FOG_OPACITY;
        // The integrated offsets at 16..19 and 26..27 change each frame, independent of the view.
        layer[20] = effects.sand();
        layer[21] = space ? 1 : 0;
        layer[22] = bounds.sand;
        layer[23] = 1 / level;
        effects.windVector(drift.prevailing);
        var ground = lighting.groundLight();
        var dust = BoardAtmosphere.SAND_DUST;
        layer[28] = ground.r * dust.r * exposure;
        layer[29] = ground.g * dust.g * exposure;
        layer[30] = ground.b * dust.b * exposure;
        layer[31] = GpuAtmosphere.MAX_SAND_OPACITY;
    }

    void relight(BoardScene scene, BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting, float exposure) {
        direct = lighting.hasDirectLight();
        if (cloudy) { clouds.configure(settings, lighting, scene, clouds.strength()); }
        if (settings.effects().hasParticles()) { precipitation.configure(settings.effects(), lighting, exposure); }
    }

    VulkanCloudField prepareClouds(VkCommandBuffer cmd, boolean water) {
        if (!cloudy || (!water && (!direct || clouds.strength() == 0))) { return null; }
        field.update(cmd, clouds.parameters, water);
        return field;
    }

    void tune(GpuBoardTuning tuning) {
        if (cloudy) { clouds.strength(tuning.cloudShadowStrength(clouds.cover())); }
        if (!scattering) { return; }
        layer[8] = tuning.fogHeightVariation() * BoardGeometry.level();
        layer[9] = tuning.fogDensityVariation();
        calmDrift = tuning.fogCalmDrift();
    }

    void advance(BoardAtmosphere.Effects effects, float elapsed, float seconds) {
        if (focused) { elapsedFocus += elapsed; }
        if (cloudy) { clouds.advance(effects, elapsed, seconds); }
        if (scattering) { drift.advance(effects, elapsed, calmDrift, seconds); }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection, BoardScene scene,
          BoardAtmosphere.Settings settings, float seconds, boolean showWeather) {
        int calls = 0;
        boolean measure = showWeather && depthCues;
        boolean scatter = showWeather && scattering;
        if (measure) {
            var view = camera.camera;
            lens[0] = view.far;
            lens[1] = view.near - view.far;
            lens[2] = view.pivotDepth;
            lens[3] = view.perspective ? view.near / (view.far - view.near) : 0;
            lens[8] = GpuDepthCues.inverseSpan(view);
            lens[9] = GpuDepthCues.focusBlend(focused, elapsedFocus);
        }
        focused = measure;
        elapsedFocus = 0;
        if (scatter) {
            layer[16] = drift.fog.x;
            layer[17] = drift.fog.y;
            layer[18] = drift.sand.x;
            layer[19] = drift.sand.y;
            layer[24] = drift.prevailing.x;
            layer[25] = drift.prevailing.y;
            layer[26] = (float) drift.grains;
            layer[27] = (float) drift.crossGrains;
            VulkanCamera.pixelToWorld(inverse, projection, target.width(), target.height());
        }
        if (measure || scatter || vignette) {
            lens[7] = measure ? GpuDepthCues.STRENGTH : 0;
            lens[10] = scatter ? 1 : 0;
            lens[11] = vignette ? 1 : 0;
            volumes.draw(cmd, target, layer, inverse.val, lens, measure);
            calls++;
        }
        if (showWeather && settings.effects().hasParticles()) {
            calls += precipitation.draw(cmd, target, camera, projection, scene, settings.effects(), seconds);
        }
        return calls;
    }
}
