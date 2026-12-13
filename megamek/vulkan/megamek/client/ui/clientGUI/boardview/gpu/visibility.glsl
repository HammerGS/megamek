// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(binding=17) uniform sampler2D u_nearShadow;
layout(binding=3)
#endif
uniform sampler2D u_shadow;

bool orthographicView() {
    return all(equal(vec3(u_view[0][3], u_view[1][3], u_view[2][3]), vec3(0.0)));
}

vec3 towardEye(vec3 point) {
    // Orthographic depth increases toward the eye in Vulkan and away from it in the OpenGL reference.
    vec3 axis = vec3(u_view[0][2], u_view[1][2], u_view[2][2]);
#ifndef VK_BOARD
    axis = -axis;
#endif
    return normalize(orthographicView() ? axis : u_eye - point);
}

vec2 shadowOffset = vec2(0.0);

#ifdef VK_BOARD
// At grazing incidence the depth difference across a single shadow texel can exceed
// the depth bias. Move the lookup along the projected face normal by at most the
// filter's diagonal, in texels of each shadow map. Both light axes have equal scale.
vec2 terrainShadowOffset(vec3 face) {
    float grazing = 1.0 - smoothstep(0.0, .45, abs(dot(face, normalize(u_light[2].xyz))));
    vec2 projected = vec2(dot(face, u_light[0].xyz), -dot(face, u_light[1].xyz));
    return projected * (1.35 * grazing / length(u_light[0].xyz));
}
#endif

// Four depth comparisons combined using the subtexel position, including on portability devices.
float shadowVisibility(sampler2D depthsMap, vec3 q, float bias) {
    float size = float(textureSize(depthsMap, 0).x);
    float ref = q.z - bias / size;
    vec2 p = q.xy * size - 0.5 + shadowOffset;
    vec2 f = fract(p);
    // Gather the footprint at its centre. Using q.xy directly can round across a texel before fract(p) does.
    vec4 depths = textureGather(depthsMap, (floor(p) + 1.0) / size).wzxy;
    vec4 lit = step(vec4(ref), depths);
    return mix(mix(lit.x, lit.y, f.x), mix(lit.z, lit.w, f.x), f.y);
}

float visibility(float NoL) {
    vec3 q = lightPosition * 0.5 + 0.5;
#ifdef VK_BOARD
    q.y = 1.0 - q.y;
#endif
    if (any(lessThan(q, vec3(0.0))) || any(greaterThan(q, vec3(1.0)))) { return 1.0; }
    float bias = 0.35 + (1.0 - NoL) * 1.3;
#ifdef VK_BOARD
    if (u_shadowCrop.w > 0.0) {
        vec2 scaled = lightPosition.xy * u_shadowCrop.z;
        vec2 delta = abs(scaled - u_shadowBlend.xy);
        float weight = u_shadowCrop.w * (1.0 - smoothstep(u_shadowBlend.z, u_shadowBlend.w, max(delta.x, delta.y)));
        if (weight > 0.0) {
            // The depth range stays board-wide. Scale the receiver bias by the smaller world-space texel.
            vec3 local = vec3((scaled + u_shadowCrop.xy) * vec2(0.5, -0.5) + 0.5, q.z);
            float lit = shadowVisibility(u_nearShadow, local, bias / u_shadowCrop.z);
            if (weight >= 1.0) { return lit; }
            return mix(shadowVisibility(u_shadow, q, bias), lit, weight);
        }
    }
#endif
    return shadowVisibility(u_shadow, q, bias);
}
