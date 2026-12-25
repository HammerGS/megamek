// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One optical model for the water surface and everything seen through it. The bed keeps the hue a column of water
// passes; the surface removes the rest of what the column absorbs and adds its in-scattered light.

// COAST_TIMING

vec4 coastDetail(vec2 uv, float lod) {
    return textureLod(u_detail, vec3(uv, 0.0), lod);
}

// Sample in the moving water's frame. Carry coarse patches, fine bubbles and the network
// between them at the same speed. Mip selection uses the pixel size before advection.
vec3 coastFoam(vec2 hexes, float metresPerPixel) {
    vec2 uv = CROSSING * hexes;
    float lod = log2(max(metresPerPixel * (256.0 * 3.6 / 30.0), .1));
    vec4 patchNoise = coastDetail(uv * 3.6, lod);
    vec2 lace = coastDetail(uv * 18.0 + patchNoise.rg * .16, lod + 2.32).ba;
    return vec3(patchNoise.b, lace);
}

// WATER_BED
