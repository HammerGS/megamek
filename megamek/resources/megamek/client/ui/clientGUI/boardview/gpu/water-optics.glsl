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

// Light crosses the column down to the bed and back up to the board camera: optical path per level of depth.
const float WATER_PATH = 1.7;
// The surface never hides more than this share of what lies below it, so units stay readable in deep water. Beds
// take the rest of their column's absorption themselves, which keeps the look of the water physical.
const float WATER_MAX_OPACITY = 0.5;
// Still, coastal water hides more: a bed is tinted as under running water whatever lies over it (its hex cannot follow
// the surface's gradual change of kind), so the coast's veil is the surface's own, up to this share.
const float WATER_COAST_OPACITY = 0.75;

// Clear water comes in three kinds that grade into one another, at 6 m a level. Running water (waterCoast 0) is fresh
// and clear: about a third of its bed's light survives 6 m. Still water (waterCoast 1), a lake or a sea along its
// coast, carries particles and dissolved matter that take the blue first: sea-green, its bed faint at 6 m and gone
// from 12 m. Far from land (waterOpen 1) it is the open sea, blue. Whoever shades water sets both before these
// functions: the surface by its current and its distance from land, a bed by its hex.
float waterCoast = 1.0, waterOpen = 0.0;

// Absorption per level of optical path. Red goes first, which turns shallow water over pale gravel turquoise.
vec4 waterPalette(float palette) {
    return vec4(lessThan(abs(vec4(0.0, 1.0, 2.0, 3.0) - palette), vec4(.5)));
}
vec3 waterAbsorption(vec4 weights) {
    return weights.x * mix(vec3(3.0, .66, .5), vec3(3.5, 1.05, 1.6), waterCoast) + weights.y * vec3(.75, 1.25, 2.4)
          + weights.z * vec3(.7, 1.4, 2.2) + weights.w * vec3(1.8, .9, 2.8);
}
vec3 waterAbsorption(float palette) { return waterAbsorption(waterPalette(palette)); }

// Linear colour of light scattered back out of a deep column lit by white light. Decode the authored palette
// before mixing its constituents; optical transmission and scattered light then share the scene's linear space.
vec3 waterScatter(vec4 weights) {
    vec3 clear = mix(toLinear(vec3(.012, .13, .26)), toLinear(vec3(.12, .30, .25)), waterCoast * (1.0 - waterOpen));
    return weights.x * clear + weights.y * toLinear(vec3(.46, .26, .10))
          + weights.z * toLinear(vec3(.40, .16, .065)) + weights.w * toLinear(vec3(.16, .24, .06));
}
vec3 waterScatter(float palette) { return waterScatter(waterPalette(palette)); }

// Shallow water over a pale bed glows with the bed's light scattered back through it: clear water turquoise.
vec3 waterShallows(vec4 weights) {
    vec3 clear = mix(toLinear(vec3(.08, .66, .62)), toLinear(vec3(.18, .58, .48)), waterCoast * (1.0 - waterOpen));
    return weights.x * clear + weights.y * toLinear(vec3(.66, .44, .20))
          + weights.z * toLinear(vec3(.64, .30, .12)) + weights.w * toLinear(vec3(.30, .40, .14));
}
vec3 waterShallows(float palette) { return waterShallows(waterPalette(palette)); }

// Even depth-zero water has only about .056 levels over its bed. Build the tint within that thin column so it
// still reads as water, while fading continuously to clear at the actual waterline. The bed shares this curve.
vec3 waterTransmission(vec4 palette, float levels) {
    // Clear water's stronger absorption needs less of this stand-in column for the same tint.
    float optical = max(levels, 0.0)
          + (0.16 - palette.x * (0.04 + 0.04 * waterCoast)) * smoothstep(0.0, 0.05, levels);
    return exp(-waterAbsorption(palette) * (optical * WATER_PATH));
}
vec3 waterTransmission(float palette, float levels) { return waterTransmission(waterPalette(palette), levels); }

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
