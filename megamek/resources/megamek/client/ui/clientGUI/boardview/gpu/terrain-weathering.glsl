// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
// The same seeded 64x64 texture as surface-noise.glsl, here in its own layer without tiling.
layout(binding=11) uniform sampler2DArray u_surfaceNoise;
#define rainNoiseAt(uv) vec3(uv, 0.0)
#endif
#define GROUND_NOISE(uv) textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0)

// Broad patches (~9 m), fine details (~2.5 m) and regions (~40 m). Sample the broad channels together at
// lower quality. The sculpt programs specialize this choice, Vulkan keeps it uniform across the board.
vec3 compactFields(vec3 world, bool twoScales) {
    float broad;
    if (twoScales) {
        broad = GROUND_NOISE(world.xy / 700.0).g * .6 + GROUND_NOISE(world.xy / 430.0 + .19).b * .4;
    } else {
        vec4 texel = GROUND_NOISE(world.xy / 600.0 + .19);
        broad = texel.g * .6 + texel.b * .4;
    }
    return vec3(broad, GROUND_NOISE(world.xy / 160.0 + .41).b, GROUND_NOISE(world.xy / 2600.0 + .73).r);
}

// Natural wear follows the existing relief, modulated by continuous world fields instead of repeated stamps.
// Channels are recesses, low grains, chipped edges and high grains. Loose/organic covers favour the height
// channels; stone favours cavities and normal-map edges.
vec4 terrainWear(vec3 fields, float height, float cavity, vec3 face, vec3 normal) {
    float exposure = smoothstep(.30, .67, fields.x * .65 + fields.z * .35);
    float abrasion = smoothstep(.32, .73, fields.y * .7 + fields.z * .3);
    float low = (1.0 - smoothstep(.24, .53, height)) * .75;
    float recess = max(low, clamp((1.0 - cavity) * 2.2, 0.0, 1.0));
    float high = smoothstep(.40, .65, height);
    float edge = clamp((1.0 - dot(face, normal)) * 5.0, 0.0, 1.0) * high;
    return vec4(recess * exposure, low * exposure, edge * abrasion, high * abrasion);
}

// Fraction of level turf worn down to bare soil before the two materials compete by height.
float wornTurf(float broad, float fine, float region, float up) {
    return .48 * smoothstep(.45, .68, broad * .5 + region * .35 + fine * .15) * smoothstep(.88, .98, up);
}

vec3 grassWeathering(vec4 wear) {
    // Soil in worn turf, straw-coloured tips.
    return vec3(.24, .11, .025) * mix(wear.z, wear.w, .70) - vec3(.12, .24, .18) * mix(wear.x, wear.y, .25);
}
