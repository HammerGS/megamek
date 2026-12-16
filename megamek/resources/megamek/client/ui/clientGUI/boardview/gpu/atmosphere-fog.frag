#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef GL_ES
#extension GL_OES_standard_derivatives : enable
precision highp float;
#endif
in vec2 v_uv;
uniform sampler2D u_depth;
uniform sampler2D u_waterDepth; // GpuWaterDepth: the nearest wave, where fog stops over water; else the scene depth
uniform vec3 u_fog;
uniform float u_haze;
uniform float u_noiseScale;
uniform vec3 u_fogVariation; // Height delta, density thinning, minimum local height.
uniform vec2 u_fogOffset;
uniform vec3 u_fogColor;
uniform float u_maxOpacity;
uniform float u_rays;
uniform vec3 u_sunColor;
uniform vec3 u_sunDirection;
uniform sampler2DShadow u_geometryShadow;
uniform mat4 u_geometryProjection;
uniform float u_hasGeometryShadow;
uniform float u_shadowStrength;
#define cloudShadowFlag
#define cloudVolumeFlag
// CLOUD_SHADOW
// SCATTERING_PHASE
// GROUND_LAYER
// WEATHER_FOG

// Air this many world units nearer the sun than the surface under it reads lit (sunlight).
const float GEOMETRY_SHADOW_BIAS = 1.0;

float sunlight(vec3 position) {
    float light = cloudTransmission(position);
    if (u_hasGeometryShadow > 0.5 && u_shadowStrength > 0.0) {
        vec4 projected = u_geometryProjection * vec4(position, 1.0);
        vec3 uv = projected.xyz / projected.w * 0.5 + 0.5;
        if (uv.x > 0.0 && uv.y > 0.0 && uv.x < 1.0 && uv.y < 1.0 && uv.z > 0.0 && uv.z < 1.0) {
            // Map depth per world unit toward the sun: the depth row along the light, whatever the map's depth
            // measures (GpuShadowLight.SlabCamera: height across the casters' slab).
            float depthPerUnit = .5 * abs(dot(vec3(u_geometryProjection[0][2], u_geometryProjection[1][2],
                  u_geometryProjection[2][2]), u_sunDirection));
            // The finest level: the map's coarser ones serve only wide penumbrae (GpuShadowLight#levels).
            light *= mix(1.0, textureLod(u_geometryShadow, vec3(uv.xy, uv.z - GEOMETRY_SHADOW_BIAS * depthPerUnit), 0.0),
                  u_shadowStrength);
        }
    }
    return light;
}

void main() {
    vec3 origin = world(0.0);
    vec3 direction = normalize(world(1.0) - origin);
    // Fog fills the air down to the water surface, not the column beneath it to the bed.
    float surface = min(texture(u_depth, v_uv).r, texture(u_waterDepth, v_uv).r);
    // Fog occupies air above the board, including against sky, while leaving the solid plinth untouched.
    vec3 endpoint = world(surface);
    if (groundBaseSide(endpoint, surface, u_fog.z) || outsideGroundLayer()) {
        fragColor = vec4(0, 0, 0, 1);
        return;
    }
    vec2 segment = groundSegment(origin, endpoint, direction);
    float start = segment.x, end = segment.y;
    if (end <= start || u_fog.x + u_haze + u_rays <= 0.0) {
        fragColor = vec4(0, 0, 0, 1);
        return;
    }
    float opacity = fogOpacity(origin, direction, segment);
    // Fog and haze share one opacity ceiling, even when both controls are at their maximum.
    vec3 scattered = u_fogColor * opacity;
    if (u_rays > 0.0 && surface < 1.0) sunShafts(origin, direction, segment, scattered, opacity);
    fragColor = vec4(scattered, 1.0 - opacity);
}
