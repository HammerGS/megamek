#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef GL_ES
#extension GL_OES_standard_derivatives : enable
#extension GL_EXT_frag_depth : require
precision highp float;
#define DEPTH gl_FragDepthEXT
#else
#define DEPTH gl_FragDepth
#endif
in vec2 v_uv;
#ifdef VERTEX_BACKDROP
in vec3 v_backdrop; // the UI's backdrop at this height on screen (atmosphere-grade.glsl backdropAt)
#endif
uniform sampler2D u_scene;
uniform sampler2D u_depth;
uniform sampler2D u_waterDepth;
uniform sampler2D u_fog;
uniform sampler2D u_heatGlow;
uniform sampler2D u_weather;
uniform float u_weatherEnabled;
uniform float u_heatEnabled;
uniform float u_heatGlowStrength;
uniform float u_fogEnabled;
uniform vec4 u_scatteringBounds;
uniform vec2 u_fogSize;
uniform float u_edgeScale;
uniform vec3 u_sky;
uniform vec3 u_horizon;
uniform float u_transparentBackground;
uniform vec3 u_spaceBackdrop; // Enabled, viewing aspect ratio, camera-relative sun/sky.
uniform vec4 u_frame; // This target's part of the whole picture as uv offset and scale: a print tile's, else (0, 0, 1, 1).
uniform float u_vignette; // The lens vignette's strength: 1 on screen when the Display tab turns it on, else 0.
uniform float u_spaceTime;
uniform mat4 u_spaceView;
uniform vec4 u_spaceLight; // Actual source direction and strength; never rotates with the decorative background.
uniform vec3 u_spaceLightColor;
uniform float u_windowPixels; // the window's pixels per composite pixel: above 1 only at a render resolution below 100%
uniform vec4 u_flash; // a nuclear flash (GpuAtmosphere.setFlash): display-linear RGB; a, its glare's falloff
uniform vec3 u_flashCentre; // the fireball on screen (uv, far off-screen when behind the camera), the view's aspect
uniform sampler2D u_depthFocus; // GpuDepthCues: R the eased distance the view centres on, less the origin
uniform vec3 u_depthCues; // haze strength (0 off), 1 / the depth behind the focus it approaches over, the origin
uniform vec3 u_depthHaze; // the haze's linear radiance
// SCENE_RADIANCE
// GROUND_LAYER
// WEATHER_SAND

// ATMOSPHERE_FOV

// ATMOSPHERE_GRADE

// HEAT_RADIANCE

// The lighting image's panorama for "Show lighting sky" (environment-lighting.glsl), which needs the light model's two
// constants; the whole light model would bring the colour-space functions a second time.
#define environmentLightingFlag
const float PI = 3.141592653589793;
const float MIN_ROUGHNESS = .045;
// ENVIRONMENT_LIGHTING

float depthAt(vec2 uv) {
    return texture(u_depth, uv).r;
}

// Fog ends at the first visible surface, including water. The opaque bed depth remains available for tactical depth.
float atmosphereDepthAt(vec2 uv) {
    return min(depthAt(uv), texture(u_waterDepth, uv).r);
}

// ATMOSPHERE_GLARE
// SPACE_SKY

// The UI's backdrop behind this pixel, as scene radiance.
vec3 backdrop() {
    #ifdef VERTEX_BACKDROP
        return v_backdrop;
    #else
        return backdropAt(v_uv.y);
    #endif
}

void main() {
    float depth = depthAt(v_uv);
    vec4 scene = texture(u_scene, v_uv);
    scene.rgb = loadScene(scene.rgb);
#ifdef plainFrameFlag
    // The plain frame (GpuAtmosphere#plainFrame): the scene over the UI's backdrop. What the rest of this pass adds is
    // off there: fog, sand, weather, heat, depth cues, glare, a flash, the field of view, space and the print's cutout.
    float coverage = depth < 1.0 ? 1.0 : clamp(scene.a, 0.0, 1.0);
    vec3 color = scene.rgb + (backdrop() - u_sky) * (1.0 - coverage);
    vec3 linear = gradeScene(max(color, vec3(0.0)), coverage);
#else
    float surfaceDepth = u_fogEnabled > 0.5 || u_sand.x > 0.0 ? atmosphereDepthAt(v_uv) : depth;
    if (u_depthCues.x > 0.0 && depth < 1.0) {
        // Depth cues: what lies behind the view's focus hazes with its depth there; the focus and all in front of it
        // keep their colour.
        float behind = cameraDepth(atmosphereDepthAt(v_uv)) - u_depthCues.z - texelFetch(u_depthFocus, ivec2(0), 0).r;
        scene.rgb = mix(scene.rgb, u_depthHaze, u_depthCues.x * (1.0 - exp(-max(behind, 0.0) * u_depthCues.y)));
    }
    vec4 atmosphere = vec4(0, 0, 0, 1);
    bool solidBase = false;
    if (u_fogEnabled > 0.5) solidBase = groundBaseSide(world(surfaceDepth), surfaceDepth, u_sand.z);
    if (u_fogEnabled > 0.5 && !solidBase && v_uv.x >= u_scatteringBounds.x && v_uv.y >= u_scatteringBounds.y
          && v_uv.x <= u_scatteringBounds.z && v_uv.y <= u_scatteringBounds.w) {
        // Bilateral upsampling keeps low-resolution fog from bleeding across roofs and unit silhouettes.
        vec2 pixel = v_uv * u_fogSize - 0.5;
        vec2 base = floor(pixel);
        vec2 f = fract(pixel);
        atmosphere = vec4(0.0);
        float weights = 0.0;
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                vec2 offset = vec2(float(x), float(y));
                vec2 uv = (base + offset + 0.5) / u_fogSize;
                vec2 bilinear = mix(1.0 - f, f, offset);
                float difference = abs(cameraDepth(surfaceDepth) - cameraDepth(atmosphereDepthAt(uv)));
                float weight = bilinear.x * bilinear.y / (1.0 + difference * difference / (u_edgeScale * u_edgeScale));
                atmosphere += texture(u_fog, uv) * weight;
                weights += weight;
            }
        }
        atmosphere = weights > 0.00001 ? atmosphere / weights : texture(u_fog, v_uv);
    }
    atmosphere.rgb = loadScene(atmosphere.rgb);
    // Restore storage units once; scene clear and sky/horizon uniforms now share canonical linear radiance.
    // Replace the uncovered clear with the gradient;
    // treating any nonzero alpha as opaque leaves a hard sky-colored border around dissipating volumes.
    float coverage = depth < 1.0 ? 1.0 : clamp(scene.a, 0.0, 1.0);
    // Parallel board cameras look down: all their rays select the same below-horizon direction. Keep the
    // finite board's horizon-to-zenith backdrop in screen space there. Free flight uses the actual sky direction.
    // Both blend the shared linear sky radiance; the display conversion remains at the end of this pass.
    float skyBlend = smoothstep(0.0, 1.0, v_uv.y);
    vec3 skyDirection = normalize(world(1.0) - world(0.0));
    if (u_projectionDepth.w < .5) {
        skyBlend = sqrt(max(0.0, skyDirection.z));
    } else {
        // A parallel view's backdrop direction for a lighting image: the height its blend stands for, the azimuth
        // the camera faces.
        float height = skyBlend * skyBlend;
        vec2 facing = dot(skyDirection.xy, skyDirection.xy) > 1e-8 ? normalize(skyDirection.xy) : vec2(0.0, 1.0);
        skyDirection = vec3(facing * sqrt(1.0 - height * height), height);
    }
    vec3 sky = u_environmentImage.x > .5 ? imageEnvironment(skyDirection, 0.0) : mix(u_horizon, u_sky, skyBlend);
    if (u_backdropExposure > 0.0 && u_transparentBackground < .5 && coverage < 1.0) {
        // The illustration uses the reference UI's screen-space gradient in every camera mode.
        sky = backdrop();
    }
    if (u_spaceBackdrop.x > .5 && u_transparentBackground < .5 && coverage < 1.0) {
        vec3 direction = normalize(world(1.0) - world(0.0));
        if (u_projectionDepth.w > .5) {
            // Parallel cameras need a distant angular field rather than one repeated ray. This is camera-oriented,
            // independent of its position and zoom: stars never stick to the board or move when it pans. A print's
            // tiles share one field across the whole picture.
            vec2 uv = u_frame.xy + v_uv * u_frame.zw;
            direction = normalize(direction + normalize(u_inverseView[0].xyz) * (uv.x * 2.0 - 1.0) * u_spaceBackdrop.y * .85
                  + normalize(u_inverseView[1].xyz) * (uv.y * 2.0 - 1.0) * .85);
        }
        vec3 source = spaceLight(direction);
        if (u_spaceBackdrop.z > .5) direction = mat3(u_spaceView) * direction;
        float rotation = u_spaceTime * SPACE_DRIFT_SPEED;
        float c = cos(rotation), s = sin(rotation);
        direction.xy = mat2(c, s, -s, c) * direction.xy;
        sky = backdropRadiance(spaceSky(direction) + source, 1.0) / max(u_exposure * (1.0 + u_lightning), 1e-8);
    }
    vec3 color = scene.rgb + (sky - u_sky) * (1.0 - coverage);
    // Cutouts start at transparent black and keep foreground RGB associated until the print lays them on paper.
    if (u_transparentBackground > 0.5) color = scene.rgb;
    vec3 linear = max(color, vec3(0.0));
    vec3 heat = vec3(0.0);
    if (u_heatEnabled > 0.5) {
        vec3 source = linear;
        if (u_transparentBackground > 0.5 && coverage > 0.0) source /= coverage;
        float hot = heatWeight(source);
        heat = linear * hot;
        // Only selected heat bypasses the scenario tint. Ordinary reflected highlights retain their range too.
        linear *= 1.0 - hot;
    }
    vec4 sand = sandLayer(surfaceDepth);
    if (u_spaceBackdrop.x > .5 && surfaceDepth >= 1.0) {
        // There is no ground atmosphere behind transparent SPACE. Retain weather on actual platforms and objects.
        atmosphere = vec4(0, 0, 0, 1);
        sand = vec4(0, 0, 0, 1);
    }
    if (u_transparentBackground > 0.5) {
        // Fog and sand belong to the covered foreground, not to an invented opaque background.
        linear = (linear * sand.a + sand.rgb * coverage) * atmosphere.a + atmosphere.rgb * coverage;
    } else {
        linear = (linear * sand.a + sand.rgb) * atmosphere.a + atmosphere.rgb;
    }
    // Weather keeps its opaque-depth test, but foreground flakes/drops do not inherit the background's fog column.
    // Its separate target stores premultiplied linear RGB; all color still reaches the same grade/display boundary.
    if (u_weatherEnabled > 0.5) {
        vec4 weather = texture(u_weather, v_uv);
        weather.rgb = loadScene(weather.rgb);
        float behind = 1.0 - weather.a;
        linear = linear * behind + weather.rgb;
        coverage = coverage * behind + weather.a;
        heat *= behind;
    }
    // A printable cutout's foreground is premultiplied: grade its own colour, then cover it again.
    linear = u_transparentBackground > 0.5 && coverage > 0.0 ? gradeScene(linear / coverage, 1.0) * coverage
          : gradeScene(linear, coverage);
    linear += heat * sand.a * atmosphere.a * u_exposure;
    // A printable cutout keeps physical coverage. Lens effects cannot create opacity over the paper.
    float lensCoverage = u_transparentBackground > 0.5 ? coverage : 1.0;
    if (u_heatGlowStrength > 0.0) {
        // Fog already attenuated the visible source before blur. Sand also dims the camera halo.
        linear += loadScene(texture(u_heatGlow, v_uv).rgb) * (u_heatGlowStrength * sand.a * u_exposure) * lensCoverage;
    }
    // Lens glare borrows the active sun's color, after terrain grading and before display conversion/FoV.
    linear += sunGlare() * u_exposure * lensCoverage;
    if (u_flash.r > 0.0) {
        // A nuclear flash whitens the whole view and glares around its fireball, beyond what any exposure holds.
        vec2 offset = (v_uv - u_flashCentre.xy) * vec2(u_flashCentre.z, 1.0);
        linear += u_flash.rgb * (.4 + 3.0 * exp(-dot(offset, offset) * u_flash.a)) * lensCoverage;
    }
    if (u_transparentBackground > 0.5) linear = coverage > 0.0 ? linear / coverage : vec3(0.0);
#endif
    color = displayScene(linear);
    // Board camera presentation; isolated material previews share only the color conversion.
    vec2 edge = (v_uv - 0.5) * 2.0;
    color *= 1.0 - 0.09 * dot(edge, edge) * 0.5 * u_vignette;
#ifndef plainFrameFlag
    if (u_fovEnabled > 0.5) color = fieldOfView(color, depth);
    // Display contrast may lift black, but an empty print pixel must remain empty.
    if (u_transparentBackground > 0.5 && coverage == 0.0) color = vec3(0.0);
#endif
    fragColor = vec4(color, mix(1.0, coverage, u_transparentBackground));
    // Reuse the scene's hardware depth for tactical occlusion in this same draw.
    DEPTH = depth;
}
