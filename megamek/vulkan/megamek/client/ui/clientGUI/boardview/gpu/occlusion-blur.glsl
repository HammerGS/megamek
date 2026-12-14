#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One separable bilateral pass. The two outer half-weights balance all four phases of the horizon pattern.
layout(local_size_x = 8, local_size_y = 8) in;
layout(binding = 0) uniform sampler2D occlusion;
layout(binding = 1, rgba16f) uniform writeonly image2D result;
layout(push_constant) uniform Blur {
    vec4 blur; // world size per scene pixel (base, slope), half-resolution tap direction
};

vec3 tap(ivec2 at, ivec2 last, float depth, float inverseTolerance) {
    vec3 value = texelFetch(occlusion, clamp(at, ivec2(0), last), 0).rgb;
    float weight = max(0.0, 1.0 - abs(value.g - depth) * inverseTolerance);
    return vec3(value.rb * weight, weight);
}

void main() {
    ivec2 centre = ivec2(gl_GlobalInvocationID.xy);
    ivec2 extent = imageSize(result);
    if (any(greaterThanEqual(centre, extent))) { return; }
    vec3 middle = texelFetch(occlusion, centre, 0).rgb;
    // Each texel spans two scene pixels. Allow more depth change on the outer taps for sloped surfaces.
    float texelSize = 2.0 * max(blur.x + blur.y * middle.g, 1e-7);
    float inner = 1.0 / (10.0 * texelSize);
    float outer = 1.0 / (18.0 * texelSize);
    ivec2 stepUV = ivec2(blur.zw);
    ivec2 last = extent - 1;
    vec3 sum = vec3(middle.rb, 1.0);
    sum += tap(centre - stepUV, last, middle.g, inner) + tap(centre + stepUV, last, middle.g, inner);
    sum += .5 * (tap(centre - 2 * stepUV, last, middle.g, outer) + tap(centre + 2 * stepUV, last, middle.g, outer));
    vec2 visible = sum.xy / sum.z;
    imageStore(result, centre, vec4(visible.x, middle.g, visible.y, 0.0));
}
