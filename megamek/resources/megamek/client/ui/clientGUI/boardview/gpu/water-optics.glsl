// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One optical model for the water surface and everything seen through it. The bed keeps the hue a column of water
// passes; the surface removes the rest of what the column absorbs and adds its in-scattered light.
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
// A fixed turn for detail maps, so their wave trains cross the simulated ones. Fixed in the world: a map turning with
// the wind would sweep across the whole board whenever the wind changed.
const mat2 CROSSING = mat2(0.52, 0.85, -0.85, 0.52);
// Depth in levels is encoded over this range, in the bed's vertex color and in the surface field alike.
const float WATER_DEPTH_RANGE = 4.0;

// A wave set travels obliquely along the beach. Evaluate at its landfall so the same
// pulse reshapes the crest, carries the broken foam and advances the wet edge.
vec2 coastTiming(vec2 landfall) {
    float set = sin(dot(landfall, vec2(3.7, 5.3)) - .48 * u_rainTime);
    float crossSea = sin(dot(landfall, vec2(-9.3, 6.1)) + .34 * u_rainTime);
    float phase = 1.39 * u_rainTime + 1.14 * set + .49 * crossSea;
    float packet = .5 + .5 * sin(dot(landfall, vec2(5.8, -3.6)) - .71 * u_rainTime + set);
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

// Sample in the moving water's frame. Carry coarse patches, fine bubbles and the network
// between them at the same speed. Mip selection uses the pixel size before advection.
vec3 coastFoam(vec2 hexes, float metresPerPixel) {
    vec2 uv = CROSSING * hexes;
    float lod = log2(max(metresPerPixel * (256.0 * 3.6 / 30.0), .1));
    vec4 patchNoise = textureLod(u_surfaceNoise, vec3(uv * 3.6, WATER_DETAIL), lod);
    vec2 lace = textureLod(u_surfaceNoise, vec3(uv * 18.0 + patchNoise.rg * .16, WATER_DETAIL), lod + 2.32).ba;
    return vec3(patchNoise.b, lace);
}

// WATER_COLUMN

// Two drifting copies of one network; their minimum is a sharp web of focused light that keeps re-forming.
float waterCaustics(vec2 position) {
    vec2 drift = vec2(0.021, 0.013) * u_rainTime;
    float first = texture(u_surfaceNoise, vec3(position * 1.35 + drift, WATER_DETAIL)).a;
    float second = texture(u_surfaceNoise, vec3(position * 1.1 - drift.yx * 1.3 + 0.41, WATER_DETAIL)).a;
    return min(first, second);
}

// What a submerged surface keeps of its own color: the hue its column passes, less the brightness the surface above
// removes, which is all of it up to WATER_MAX_OPACITY.
vec3 waterBedTint(vec4 palette, float levels) {
    vec3 kept = waterTransmission(palette, levels);
    return kept / max(max(max(kept.r, kept.g), kept.b), 1.0 - WATER_MAX_OPACITY);
}
vec3 waterBedTint(float palette, float levels) { return waterBedTint(waterPalette(palette), levels); }

// Light on a submerged surface: the water scatters daylight in every direction, so below the surface orientation and
// shadows soften with depth toward the surface's own colour under that scattered light.
vec3 submergedLight(vec3 lit, vec3 pigment, vec3 scattered, float levels) {
    return mix(lit, pigment * scattered, smoothstep(0.0, 0.8, levels) * 0.75);
}

// Extra direct light focused onto submerged ground: none at the water line, strongest in the shallows.
float waterBedCaustics(vec2 position, float levels) {
    return waterCaustics(position) * 2.6 * exp(-levels * 1.4) * smoothstep(0.0, 0.05, levels);
}
