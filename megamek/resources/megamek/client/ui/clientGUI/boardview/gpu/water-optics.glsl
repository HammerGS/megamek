// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One optical model for the water surface and everything seen through it. The bed keeps the hue a column of water
// passes; the surface removes the rest of what the column absorbs and adds its in-scattered light.
#ifndef VK_BOARD
// SURFACE_NOISE
// GpuOcean's swell, chop and ripple cascades: RG slope, B height in metres, A persistent breaking foam (none on the
// ripples).
uniform sampler2D u_waterOcean0;
uniform sampler2D u_waterOcean1;
uniform sampler2D u_waterOcean2;
uniform vec3 u_waterOceanScale;  // world XY to each cascade's UV; zero without the simulation
uniform vec3 u_waterWind;        // GpuOcean's eased wind: unit direction XY, strength Z; turns with the waves
uniform vec2 u_waterDrift;       // how far that wind has carried the surface: seconds along its direction
uniform float u_waterStorm;      // GpuOcean.gain: the art-directed gain the sea is drawn with, 1 in calm
// WATER_COLUMN
// Depth in levels is encoded over this range, in the bed's vertex color and in the surface field alike.
const float WATER_DEPTH_RANGE = 4.0;
#endif

// COAST_TIMING

vec4 coastDetail(vec2 uv, float lod) {
#ifdef VK_BOARD
    return textureLod(u_detail, vec3(uv, 0.0), lod);
#else
    return textureLod(u_surfaceNoise, vec3(uv, WATER_DETAIL), lod);
#endif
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
