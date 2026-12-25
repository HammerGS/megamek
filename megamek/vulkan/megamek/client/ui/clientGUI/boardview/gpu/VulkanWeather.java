/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.util.Arrays;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanCloudField;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanVolumes;

/** Ground weather and foreground precipitation share the session clock across terrain edits. */
final class VulkanWeather implements AutoCloseable {
    final VulkanVolumes volumes;
    final BoardClouds clouds = new BoardClouds();
    // A new terrain mesh must inherit the wind turns already seen by the rain and water.
    final BoardWind.Motion surfaceWind = new BoardWind.Motion();
    private final VulkanCloudField field;
    private boolean cloudy, direct;
    private final VulkanPrecipitation precipitation;
    final VulkanStorm storm;
    private final GpuAtmosphere.GroundMotion drift = new GpuAtmosphere.GroundMotion();
    private final Matrix4 inverse = new Matrix4();
    private final float[] layer = new float[60];
    private final float[] glare = new float[4];
    private final Vector3 glareRight = new Vector3();
    private BoardAtmosphere.Lighting source, oriented;
    private float scatteringDensity;
    private final GpuAtmosphere.GroundBounds bounds = new GpuAtmosphere.GroundBounds();
    GpuAtmosphere.Options options = GpuAtmosphere.Options.DEFAULTS;
    private final VulkanComposite grade;
    private VulkanComposite hotGrade;
    private float[] heatField;
    private final Vector3 whiteBalanceShift = new Vector3();
    private final float[] gradeParameters = new float[32];
    private boolean scattering;
    boolean depthCues, vignette;
    private final Color haze = new Color();
    private final float[] lens = new float[16];
    private boolean focused;
    private float elapsedFocus;

    VulkanWeather(VulkanVolumes volumes, VulkanCloudField field, VulkanPrecipitation precipitation, VulkanStorm storm,
          VulkanComposite grade) {
        this.volumes = volumes;
        this.field = field;
        this.precipitation = precipitation;
        this.storm = storm;
        this.grade = grade;
    }

    /** Install the extra grade only for a molten field. Solid crust uses the ordinary colour path. */
    VulkanComposite molten(VulkanDevice gpu, long cache, VulkanTarget target, boolean enabled) throws IOException {
        if (!enabled) {
            close();
        } else if (hotGrade == null) {
            heatField = new float[32];
            hotGrade = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("heat-grade.frag"),
                  new VulkanComposite.Heat(shader("heat-sources.frag"), shader("heat-horizontal.frag"),
                        shader("heat-vertical.frag")));
        }
        return hotGrade;
    }

    @Override
    public void close() {
        if (hotGrade != null) {
            hotGrade.close();
            hotGrade = null;
            heatField = null;
        }
    }

    void configure(BoardScene scene, BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting,
          float exposure, boolean space) {
        cloudy = !space && settings.clouds() > 0;
        source = lighting;
        scatteringDensity = cloudy ? BoardAtmosphere.clouds(settings).scattering() / BoardGeometry.width() : 0;
        if (cloudy) { clouds.strength(options.cloudShadowStrength(settings.clouds())); }
        var effects = settings.effects();
        scattering = settings.fog() > 0 || settings.haze() > 0 || effects.sand() > 0;
        BoardAtmosphere.depthHaze(lighting, settings.pressure().isVacuum(), haze);
        lens[4] = haze.r * exposure;
        lens[5] = haze.g * exposure;
        lens[6] = haze.b * exposure;
        relight(scene, settings, lighting, exposure);
        if (!scattering && !cloudy) { return; }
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
        oriented = lighting;
        var sun = lighting.direct();
        layer[48] = sun.r * exposure;
        layer[49] = sun.g * exposure;
        layer[50] = sun.b * exposure;
        layer[52] = lighting.shadowStrength();
        direct = lighting.hasDirectLight();
        if (cloudy) {
            clouds.configure(settings, lighting, scene, clouds.strength());
            // BoardClouds projects X and Y along height. Pack the eight variable coefficients
            // to leave two light rows without exceeding the minimum vertex attribute count.
            float[] cloud = clouds.projection.val;
            layer[32] = cloud[Matrix4.M00];
            layer[33] = cloud[Matrix4.M11];
            layer[34] = cloud[Matrix4.M02];
            layer[35] = cloud[Matrix4.M12];
            layer[36] = cloud[Matrix4.M22];
            layer[37] = cloud[Matrix4.M03];
            layer[38] = cloud[Matrix4.M13];
            layer[39] = cloud[Matrix4.M23];
            layer[55] = clouds.parameters[8];
        }
        if (settings.effects().hasParticles()) { precipitation.configure(settings.effects(), lighting, exposure); }
    }

    VulkanCloudField prepareClouds(VkCommandBuffer cmd, boolean water) {
        if (!cloudy || (!water && (!direct || clouds.strength() == 0 && options.rays() == 0))) { return null; }
        field.update(cmd, clouds.parameters, water);
        return field;
    }

    void tune(GpuAtmosphere.Options tuning) {
        tuning.updateWhiteBalance(options, whiteBalanceShift);
        options = tuning;
        if (cloudy) { clouds.strength(tuning.cloudShadowStrength(clouds.cover())); }
    }

    void advance(BoardAtmosphere.Effects effects, float elapsed, float seconds) {
        if (effects.lightning() > 0) { storm.advance(elapsed); }
        if (focused) { elapsedFocus += elapsed; }
        if (cloudy) { clouds.advance(effects, elapsed, seconds); }
        if (scattering) { drift.advance(effects, elapsed, options.fogCalmDrift(), seconds); }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection, BoardScene scene,
          BoardAtmosphere.Settings settings, float seconds, boolean eid, float exposure,
          VulkanFieldOfView visibility, GpuArtilleryBlast.Flash flash) {
        boolean showWeather = !eid && !camera.tactical();
        boolean glow = !eid && hotGrade != null;
        int calls = 0;
        boolean measure = showWeather && depthCues;
        layer[51] = showWeather && direct && oriented.sunlight() ? scatteringDensity * options.rays() : 0;
        if (layer[51] > 0) {
            System.arraycopy(projection, 20, layer, 40, 8);
            System.arraycopy(projection, 28, lens, 12, 4);
        }
        boolean scatter = showWeather && (scattering || layer[51] > 0);
        float flare = GpuAtmosphere.sunGlare(camera.camera, showWeather, settings, options, source, oriented, glareRight, glare);
        System.arraycopy(glare, 0, layer, 56, 4);
        layer[57] = 1 - glare[1];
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
            layer[8] = options.fogHeightVariation() * BoardGeometry.level();
            layer[9] = options.fogDensityVariation();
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
        // Fog and blowing sand can push even a clipped ember below the heat threshold in RGBA8.
        // Bloom first so the actual weather blend attenuates the halo with the rock that receives it.
        // In clear air extract and grade with a single colour copy.
        if (glow && (scatter || measure)) {
            Arrays.fill(gradeParameters, 0);
            calls += glow(cmd, target, visibility, exposure);
            glow = false;
        }
        // The vignette follows display contrast. Without a grade it can stay in the cheaper weather blend.
        float night = showWeather ? source.nightVision(settings.moonlight()) : 0;
        boolean grading = glow || night > 0 || !whiteBalanceShift.isZero() || options.saturation() != 1
              || options.contrast() != 1 || flash.intensity() > 0;
        boolean blendVignette = vignette && !grading;
        if (measure || scatter || blendVignette || flare > 0) {
            lens[7] = measure ? GpuDepthCues.STRENGTH : 0;
            lens[10] = scatter ? 1 : 0;
            lens[11] = blendVignette ? 1 : 0;
            volumes.draw(cmd, target, layer, inverse.val, lens, measure, field);
            calls++;
        }
        if (showWeather && settings.effects().hasParticles()) {
            calls += precipitation.draw(cmd, target, camera, projection, scene, settings.effects(), seconds);
        }
        calls += storm.draw(cmd, target, projection);
        if (grading) {
            gradeParameters[0] = whiteBalanceShift.x;
            gradeParameters[1] = whiteBalanceShift.y;
            gradeParameters[2] = whiteBalanceShift.z;
            gradeParameters[3] = vignette ? 1 : 0;
            gradeParameters[4] = options.saturation() - 1;
            gradeParameters[5] = options.contrast() - 1;
            gradeParameters[6] = night;
            GpuAtmosphere.projectFlash(camera.camera, flash, glareRight, gradeParameters, 8);
            if (glow) {
                calls += glow(cmd, target, visibility, exposure);
            } else {
                grade.draw(cmd, target, gradeParameters);
                calls++;
            }
        }
        return calls;
    }

    private int glow(VkCommandBuffer cmd, VulkanTarget target, VulkanFieldOfView visibility, float exposure) {
        gradeParameters[15] = GpuAtmosphere.HEAT_GLOW_STRENGTH;
        heatField[16] = 0;
        int[] cells = visibility == null ? null : visibility.heat(heatField);
        heatField[20] = exposure;
        hotGrade.drawHeat(cmd, target, gradeParameters, heatField, cells,
              visibility == null ? 0 : visibility.revision());
        return 4;
    }
}
