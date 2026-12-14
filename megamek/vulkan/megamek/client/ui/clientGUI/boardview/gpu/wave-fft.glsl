// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Each lane owns one butterfly. Transform a whole row in shared memory, transpose once, then do columns.
layout(local_size_x=WAVE_SIZE / 2) in;
layout(std430, binding=2) buffer Rows { vec4 rows[]; };
#ifdef WAVE_PATCHES
struct Pair { vec4 start; vec4 target; };
layout(std430, binding=1) readonly buffer Seed { Pair seed[]; };
layout(std430, binding=5) writeonly buffer Spatial { vec4 spatial[]; };
layout(push_constant) uniform Step { float seconds; float gravity; int axis; float blend; };
int cascade = int(gl_WorkGroupID.z);
int base = cascade * WAVE_SIZE * WAVE_SIZE;
#else
layout(std430, binding=1) readonly buffer Seed { vec4 seed[]; };
layout(binding=3, rgba16f) uniform writeonly image2D waves;
layout(push_constant) uniform Step { float seconds; float gravity; int axis; };
const int base = 0;
#endif

shared vec4 line[WAVE_SIZE];
shared vec2 roots[WAVE_SIZE / 2];

vec4 sampleWave(int row, int i) {
    int index = base + row * WAVE_SIZE + i;
    if (axis == 1) { return rows[index]; }
    if (gravity <= 0.0) { return vec4(0.0); }
#ifdef WAVE_PATCHES
    // The whole dispatch shares this branch. Use the exact settled spectrum, with no
    // rounding from the outgoing wind or extra source read after the turn finishes.
    vec4 initial;
    if (blend >= 1.0) { initial = seed[index].target; }
    else if (blend <= 0.0) { initial = seed[index].start; }
    else { initial = mix(seed[index].start, seed[index].target, blend); }
    float metres = WAVE_PATCHES[cascade];
    const bool water = true;
#else
    vec4 initial = seed[index];
    float metres = WAVE_METRES;
    const bool water = false;
#endif
    vec2 k = (vec2(i, row) - WAVE_SIZE * .5) * (6.2831853 / metres);
    return oceanSpectrum(initial, k, gravity, 6.2831853 / WAVE_LOOP, seconds, water);
}

void storeWave(int row, int i, vec4 value) {
    if (axis == 0) {
        rows[base + i * WAVE_SIZE + row] = value;
    } else {
        // Zero frequency was stored in the center of the initial spectrum.
        vec4 centered = ((row + i) & 1) != 0 ? -value : value;
#ifdef WAVE_PATCHES
        spatial[base + i * WAVE_SIZE + row] = centered;
#else
        imageStore(waves, ivec2(row, i), centered);
#endif
    }
}

void main() {
    int row = int(gl_WorkGroupID.x);
    int lane = int(gl_LocalInvocationID.x);
    int other = lane + WAVE_SIZE / 2;
    float angle = 6.2831853 * float(lane) / WAVE_SIZE;
    roots[lane] = vec2(cos(angle), sin(angle));
    line[bitfieldReverse(uint(lane)) >> (32 - WAVE_BITS)] = sampleWave(row, lane);
    line[bitfieldReverse(uint(other)) >> (32 - WAVE_BITS)] = sampleWave(row, other);
    for (int span = 1; span < WAVE_SIZE; span *= 2) {
        barrier();
        int offset = lane & (span - 1);
        int low = 2 * lane - offset;
        vec4 even = line[low], odd = line[low + span];
        vec2 root = roots[offset * (WAVE_SIZE / (2 * span))];
        vec4 turned = vec4(multiply(root, odd.xy), multiply(root, odd.zw));
        line[low] = even + turned;
        line[low + span] = even - turned;
    }
    // The final butterfly wrote exactly this lane's pair.
    storeWave(row, lane, line[lane]);
    storeWave(row, other, line[other]);
}
