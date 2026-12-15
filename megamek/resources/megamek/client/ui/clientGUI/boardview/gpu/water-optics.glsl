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

// A wave set travels obliquely along the beach. Evaluate at its landfall so the same
// pulse reshapes the crest, carries the broken foam and advances the wet edge.
vec2 coastTiming(vec2 landfall) {
#ifdef VK_BOARD
    float time = u_fallTime;
#else
    float time = u_rainTime;
#endif
    float set = sin(dot(landfall, vec2(3.7, 5.3)) - .48 * time);
    float crossSea = sin(dot(landfall, vec2(-9.3, 6.1)) + .34 * time);
    float phase = 1.39 * time + 1.14 * set + .49 * crossSea;
    float packet = .5 + .5 * sin(dot(landfall, vec2(5.8, -3.6)) - .71 * time + set);
    return vec2(phase, smoothstep(.0, 1.0, packet + .19 * crossSea));
}

// Positive after the crest passes. Reset between waves, while the foam is invisible.
float coastAge(float phase) {
    return fract(phase * .15915494 + .25) * 6.2831853 - 1.5707963;
}

// Run-up loses speed climbing the beach, then drains more slowly. Returns to rest before the next wave.
float coastSurge(float phase) {
    float t = fract(phase * .15915494) * 6.2831853;
    float speed = max(0.0, 1.0 - t / 1.85);
    return (1.0 - speed * speed) * (1.0 - smoothstep(1.85, 5.65, t));
}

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
