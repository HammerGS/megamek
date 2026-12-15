// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#if !defined(cloudVolumeFlag) && !defined(VK_BOARD)
in vec3 v_cloudPosition;
#endif
#ifdef VK_BOARD
#ifdef cloudVolumeFlag
layout(binding=4) uniform sampler2D u_cloudShadow;
#else
layout(binding=10) uniform sampler2D u_cloudShadow;
#endif
#define u_cloudEnabled u_cloudProjection[3][3]
#elif defined(cloudShadowFlag)
uniform sampler2D u_cloudShadow;
uniform mat4 u_cloudProjection;
uniform float u_cloudEnabled;
uniform float u_cloudReflection;
#endif

#if defined(VK_BOARD) || defined(cloudShadowFlag)
float cloudTransmission(vec3 position) {
    if (u_cloudEnabled < 0.5) return 1.0;
    vec3 uv = (u_cloudProjection * vec4(position, 1.0)).xyz;
    if (uv.x < 0.0 || uv.y < 0.0 || uv.x > 1.0 || uv.y > 1.0 || uv.z >= 1.0) return 1.0;
    // The atlas integrates the layer from its base. Surfaces within/above it receive only the remaining column.
    float transmission = max(textureLod(u_cloudShadow, uv.xy, 0.0).r, 0.003);
    return uv.z <= 0.0 ? transmission : pow(transmission, 1.0 - uv.z);
}

// Apply the same projected footprint to the reflected layer on pools and vertical sheets.
float reflectedClouds(vec3 position, vec3 reflected, float roughness, vec3 dx, vec3 dy) {
    float base = -u_cloudProjection[3][2] / u_cloudProjection[2][2];
    float height = base - position.z;
    vec3 overhead = position + reflected * (max(height, 0.0) / reflected.z);
    vec2 uv = (u_cloudProjection * vec4(overhead, 1.0)).xy;
    if (height > 0.0 && min(uv.x, uv.y) > 0.0 && max(uv.x, uv.y) < 1.0) {
        // A GGX-alpha cone projected to a horizontal layer. Near the horizon its footprint widens quadratically.
        // This mip approximation blurs opacity, not a second reflected image or a per-pixel volume march.
        vec2 scale = vec2(u_cloudProjection[0][0], u_cloudProjection[1][1]);
        float cone = height * roughness * roughness / (reflected.z * reflected.z);
        // Differentiate P.xy + (base - P.z) * R.xy/R.z at the local reflected direction.
        // Keeping dP.z matters on vertical sheets, even when their horizontal pixel footprint is nearly zero.
        vec2 raySlope = reflected.xy / reflected.z;
        vec2 projectedDx = dx.xy - raySlope * dx.z;
        vec2 projectedDy = dy.xy - raySlope * dy.z;
        vec2 footprint = (abs(projectedDx) + abs(projectedDy) + vec2(cone)) * abs(scale);
        vec2 texels = footprint * vec2(textureSize(u_cloudShadow, 0));
        float lod = max(0.0, log2(max(max(texels.x, texels.y), 1.0)));
        float coverage = textureLod(u_cloudShadow, uv, lod).g;
        vec2 border = smoothstep(vec2(0.0), max(footprint, 1.0 / vec2(textureSize(u_cloudShadow, 0))),
              min(uv, 1.0 - uv));
        return coverage * border.x * border.y * smoothstep(.02, .12, reflected.z);
    }
    return 0.0;
}
#endif
