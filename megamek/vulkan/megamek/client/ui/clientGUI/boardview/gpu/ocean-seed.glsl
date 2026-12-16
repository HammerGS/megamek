// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Regenerate only when the wind or gravity changes. Each invocation owns both endpoints of one frequency.
layout(local_size_x=8, local_size_y=8) in;
struct Pair { vec4 start; vec4 target; };
layout(std430, binding=1) buffer Spectra { Pair seed[]; };
layout(std430, binding=4) readonly buffer Deviates { vec2 gauss[]; };
layout(push_constant) uniform Wind {
    vec4 u_sea;
    vec2 u_directions;
    float u_gravity;
    float u_storm;
    float previousBlend;
};
const int u_size = WAVE_SIZE;
const vec3 u_patches = WAVE_PATCHES;

// GpuOcean.deviates() packs three cascades side by side in each row.
vec2 gaussian(ivec2 texel) {
    return gauss[texel.y * (3 * WAVE_SIZE) + texel.x];
}

// OCEAN_INITIAL

void main() {
    ivec2 index = ivec2(gl_GlobalInvocationID.xy);
    int cascade = int(gl_GlobalInvocationID.z);
    int i = (cascade * WAVE_SIZE + index.y) * WAVE_SIZE + index.x;
    vec4 next = oceanInitial(cascade, index);
    vec4 start = next;
    // Keep the same exact endpoints as sampleWave when the wind is retargeted.
    if (previousBlend >= 1.0) { start = seed[i].target; }
    else if (previousBlend > 0.0) { start = mix(seed[i].start, seed[i].target, previousBlend); }
    else if (previousBlend == 0.0) { start = seed[i].start; }
    seed[i] = Pair(start, next);
}
