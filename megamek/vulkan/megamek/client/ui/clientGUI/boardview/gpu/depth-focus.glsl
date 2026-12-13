// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
// DEPTH_CUES
layout(local_size_x=8, local_size_y=8) in;
layout(binding=2) uniform sampler2D visibleDepth;
layout(std430, binding=3) buffer Focus { float distanceFromPivot; };
shared vec2 sums[64];

void main() {
    // Four samples per lane cover a 16x16 grid over the central two fifths of the view.
    vec2 size = vec2(textureSize(visibleDepth, 0));
    vec2 sum = vec2(0.0);
    for (int y = 0; y < 16; y += 8) {
        for (int x = 0; x < 16; x += 8) {
            vec2 offset = (vec2(gl_LocalInvocationID.xy) + vec2(x, y) + .5) / 16.0 - .5;
            float depth = texelFetch(visibleDepth, ivec2((.5 + offset * .4) * size), 0).r;
            if (depth > 0.0) sum += vec2(pivotDistance(depth), 1.0) * exp(-8.0 * dot(offset, offset));
        }
    }
    uint lane = gl_LocalInvocationIndex;
    sums[lane] = sum;
    for (uint stepSize = 32u; stepSize > 0u; stepSize >>= 1u) {
        barrier();
        if (lane < stepSize) sums[lane] += sums[lane + stepSize];
    }
    if (lane == 0u) {
        float previous = lens.y >= 1.0 ? 0.0 : distanceFromPivot;
        // Looking into empty sky retains the last measured focus.
        distanceFromPivot = sums[0].y > 0.0 ? mix(previous, sums[0].x / sums[0].y, lens.y) : previous;
    }
}
