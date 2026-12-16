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
// Compare four adjacent 2x2 gathers on the receiver plane. Distance is measured in units
// of two shadow texels along the light axis. Only XY is cropped in the near map.
vec2 receiverGradient = vec2(0.0);
vec2 receiverPlane(vec3 face, vec3 light) {
    float facing = dot(face, light);
    vec2 axis = vec2(dot(face, u_light[0].xyz), -dot(face, u_light[1].xyz));
    return axis * (.5 / (length(u_light[0].xyz) * max(facing, .12)));
}

vec4 tent(vec4 distance, float width) {
    return max(width - distance, vec4(0.0));
}

// Estimate the average distance to the blocking surface using the same depths as the filter.
// The fixed probe tent goes to zero at the boundary so the supports change continuously.
float filteredShadow(sampler2D map, vec2 p, float ref, float texels) {
    float size = float(textureSize(map, 0).x);
    vec2 centre = floor(p) / size;
    float stepSize = 2.0 / size;
    vec4 tl = textureGather(map, centre).wzxy;
    vec4 tr = textureGather(map, centre + vec2(stepSize, 0.0)).wzxy;
    vec4 bl = textureGather(map, centre + vec2(0.0, stepSize)).wzxy;
    vec4 br = textureGather(map, centre + stepSize).wzxy;
    vec4 dx = vec4(-1.0, 0.0, 1.0, 2.0) - fract(p.x);
    vec4 dy = vec4(-1.0, 0.0, 1.0, 2.0) - fract(p.y);
    mat4 gap = mat4(vec4(tl.xy, tr.xy), vec4(tl.zw, tr.zw), vec4(bl.xy, br.xy), vec4(bl.zw, br.zw));
    vec4 xSlope = dx * receiverGradient.x;
    vec4 ySlope = dy * receiverGradient.y;
    // Limit the extrapolation across a crease to one metre in light space.
    float limit = .5 * u_boardScale.z * length(u_light[2].xyz) * texels;
    vec4 search = tent(abs(dx), 2.0);
    vec4 probe = tent(abs(dy), 2.0);
    vec4 blocked, distances;
    mat4 lit;
    for (int i = 0; i < 4; i++) {
        vec4 d = (ref - gap[i]) * texels + clamp(xSlope + ySlope[i], -limit, limit);
        lit[i] = step(d, vec4(0.0));
        blocked[i] = dot(search, 1.0 - lit[i]);
        distances[i] = dot(search, max(d, vec4(0.0)));
    }
    float count = dot(probe, blocked);
    if (count <= .0001) { return 1.0; }
    if (count >= 15.9999) { return 0.0; }
    // Solar angular diameter in radians, matching surface-lighting.glsl. Bound a sparse
    // blocker near the outside of the probe to keep a single leaf from widening the filter.
    float separation = dot(probe, distances) / max(count, .25);
    // The close map can resolve subpixel twigs. Integrate their coverage over a scene
    // pixel as the camera turns, using the depths already gathered for the blocker search.
    float support = texels > size ? 1.72 : 1.15;
    float width = clamp(.5 + .0093 * separation, support, 2.0);
    vec4 x = tent(abs(dx), width);
    vec4 y = tent(abs(dy), width);
    return dot(x, lit * y) / (dot(x, vec4(1.0)) * dot(y, vec4(1.0)));
}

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
float shadowVisibility(sampler2D depthsMap, vec3 q, float bias, float scale) {
    float size = float(textureSize(depthsMap, 0).x);
    float ref = q.z - bias / size;
    vec2 p = q.xy * size - 0.5 + shadowOffset;
#ifdef VK_BOARD
    if (u_filters >= 2.0) { return filteredShadow(depthsMap, p, ref, size * scale); }
#endif
    vec2 f = fract(p);
    // Gather the footprint at its centre. Using q.xy directly can round across a texel before fract(p) does.
    vec4 depths = textureGather(depthsMap, (floor(p) + 1.0) / size).wzxy;
    vec4 lit = step(vec4(ref), depths);
    return mix(mix(lit.x, lit.y, f.x), mix(lit.z, lit.w, f.x), f.y);
}

float visibilityAt(vec3 lightClip, float NoL) {
    vec3 q = lightClip * 0.5 + 0.5;
#ifdef VK_BOARD
    q.y = 1.0 - q.y;
#endif
    if (any(lessThan(q, vec3(0.0))) || any(greaterThan(q, vec3(1.0)))) { return 1.0; }
    float bias = 0.35 + (1.0 - NoL) * 1.3;
#ifdef VK_BOARD
    if (u_shadowCrop.w > 0.0) {
        vec2 scaled = lightClip.xy * u_shadowCrop.z;
        vec2 delta = abs(scaled - u_shadowBlend.xy);
        float weight = u_shadowCrop.w * (1.0 - smoothstep(u_shadowBlend.z, u_shadowBlend.w, max(delta.x, delta.y)));
        if (weight > 0.0) {
            // The depth range stays board-wide. Scale the receiver bias by the smaller world-space texel.
            vec3 local = vec3((scaled + u_shadowCrop.xy) * vec2(0.5, -0.5) + 0.5, q.z);
            float lit = shadowVisibility(u_nearShadow, local, bias / u_shadowCrop.z, u_shadowCrop.z);
            if (weight >= 1.0) { return lit; }
            return mix(shadowVisibility(u_shadow, q, bias, 1.0), lit, weight);
        }
    }
#endif
    return shadowVisibility(u_shadow, q, bias, 1.0);
}

float visibility(float NoL) { return visibilityAt(lightPosition, NoL); }
