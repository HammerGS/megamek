#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 origin;
layout(location=1) in vec3 direction;
layout(location=2) in vec3 airPoint;
layout(location=5) flat in vec3 metres;
layout(location=3) flat in vec4 depth;
layout(location=4) flat in float pixels;
layout(set=0, binding=0) uniform sampler2D scene;
layout(input_attachment_index=0, set=1, binding=0) uniform subpassInput surface;
layout(set=1, binding=1) uniform sampler2D noiseField;
layout(set=1, binding=2) uniform sampler2D sceneDepth;
layout(push_constant) uniform Heat {
    layout(offset=96) vec4 air;
    vec4 limits;
};
layout(location=0) out vec4 result;
// LIGHT_MODEL

float distanceToPlane(float z) {
    return (depth.x - z * depth.y) / max(z * depth.w - depth.z, 1e-9);
}

void main() {
    // A single chord, clipped to the visible scene. Rock in front of the hot air stays sharp.
    float invSpeed = inversesqrt(dot(direction, direction));
    vec3 axis = direction * invSpeed;
    float center = -dot(axis, origin);
    vec3 nearest = origin + axis * center;
    float chord2 = 1.0 - dot(nearest, nearest);
    if (chord2 <= 0.0) discard;
    float halfLength = sqrt(chord2);
    float entry = center - halfLength;
    if (depth.w > .0) entry = max(entry, -depth.y / invSpeed);
    // The empty backdrop has no scene surface to refract at an exposed board edge.
    float sceneZ = subpassLoad(surface).r;
    if (sceneZ == 0.0) discard;
    float hit = distanceToPlane(sceneZ);
    float path = min(center + halfLength, hit / invSpeed) - entry;
    float heat = smoothstep(.0, 1.7, path) * smoothstep(.0, .78, chord2) * smoothstep(1.2, 5.0, pixels);
    // A distant object refracts more than the incandescent source at the foot of the plume.
    float above = smoothstep(-.38, .30, origin.z + direction.z * hit);
    float behind = smoothstep(.0, 1.2, hit / invSpeed - center - halfLength);
    heat *= mix(.067, 1.0, max(above, behind));
    if (heat < .003) discard;

    // Two oblique slices through the visible air. Keep the finer ripples curling in the
    // coarser eddies without tracing multiple samples along a ray.
    vec3 p = airPoint + axis * (entry + .5 * path) * metres;
    vec2 large = vec2(dot(vec3(1.91, .87, .25), p), dot(vec3(-.58, 1.21, 1.19), p));
    vec2 small = vec2(dot(vec3(3.41, -3.95, 1.68), p), dot(vec3(2.73, 2.20, -3.05), p));
    vec2 billow = textureLod(noiseField, large / 256.0, 0.0).rg - .5;
    vec2 ripple = textureLod(noiseField, (small + billow * 1.7) / 256.0, 0.0).rg - .5;
    vec2 shift = (billow + .70 * ripple) * vec2(1.0, .66) * min(4.0, pixels * .20 * air.z);
    vec2 sampleAt = clamp(gl_FragCoord.xy + shift, limits.xy, limits.zw);
    // Reject a tap crossing onto an occluder, including at the edge of a cliff.
    float other = texelFetch(sceneDepth, ivec2(sampleAt), 0).r;
    if (other == 0.0) discard;
    heat *= smoothstep(.0, .34, distanceToPlane(other) / invSpeed - entry);
    vec3 rgb = textureLod(scene, sampleAt / vec2(textureSize(scene, 0)), 0.0).rgb;
    result = vec4(toLinear(rgb) * heat, heat);
}
