// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Shared by geometry and shading: how much of each wave cascade this water carries. Long waves need depth, width
// and open water upwind to grow; bays, narrows and shallows keep only the shorter chop and ripples, and every
// cascade dies out right at a bank. Open water that runs off the board continues beyond it (GpuWaterExposure).
#ifdef VK_BOARD
layout(binding=9) uniform sampler2D u_waterExposure;
#define u_waterWind u_seaWind.xyz
#define u_levelHeight u_boardScale.y
#define u_metre u_boardScale.z
const float WINDROW_START = .36;
const float WINDROW_SECTORS = 32.0;
const float WINDROW_STEP = 6.2831853 / WINDROW_SECTORS;
#else
uniform sampler2D u_waterExposure; // GpuWaterExposure: open water from the west, east, south and north
uniform vec4 u_waterExposureMap;
#endif
const float WATER_FETCH = 600.0;   // metres of open water the exposure map encodes (GpuWaterExposure.FETCH_METRES)
const float WATER_OFFSHORE = 480.0; // metres from land its lower half encodes (GpuWaterExposure.OFFSHORE_METRES)
const float SHORE_RANGE = 0.4;     // hex widths of bank distance the field encodes (GpuWaterShader.SHORE_RANGE)
const float OCEAN_SIZE = 128.0;    // texels along a side of each ocean cascade (GpuOcean.SIZE)

// WATER_CURRENT

#ifdef VK_BOARD
// Wind ripples disappear close behind a high bank. Longer waves already
// travelling through the pool carry considerably farther into the lee.
vec3 exposedBands(float lee) {
    return 1.0 - lee * vec3(.18, .61, .81);
}

// Shallower water retards the shoreward part of a crest first. Backtrace
// along its bearing, leaving the ends in deeper water free to wrap around a point.
// A spatial delay shortens wavelengths without changing the clock at a depth seam.
vec2 shelfOffset(vec4 field) {
    float bank = (field.r * 2.0 - 1.0) * SHORE_RANGE * HEX_METRES;
    float depth = field.g * WATER_COLUMN_METRES;
    float shelf = (1.0 - smoothstep(.35, 6.0, depth)) * (1.0 - smoothstep(.0, 12.0, bank));
    float current = 1.0 - smoothstep(.005, .10, length(waterSigned(field.ba)));
    return u_waterWind.xy * (1.65 / HEX_METRES * shelf * current * smoothstep(.05, .40, u_waterWind.z));
}
#endif

// Metres of open water from the west, east, south and north; zero on descents, falls, ice and land.
vec4 waterFetch(vec2 world) {
    return textureLod(u_waterExposure, world * u_waterExposureMap.xy + u_waterExposureMap.zw, 0.0) * WATER_FETCH;
}

// How far offshore: 0 along a coast, 1 where the sea is the open sea, by the distance from the nearest land.
float waterOffshore(vec2 world) {
    vec2 uv = world * u_waterExposureMap.xy + u_waterExposureMap.zw + vec2(0.0, .5);
    return smoothstep(60.0, 180.0, textureLod(u_waterExposure, uv, 0.0).r * WATER_OFFSHORE);
}

// A river carries its own small ripples, even in a shallow film. Use the routed
// velocity before bottom drag to distinguish this from a still lake. Waves travelling
// against the current steepen and break into short chop instead of driving a long swell.
vec3 waterWindShare(vec4 field) {
    vec2 current = waterSigned(field.ba);
    float speed = length(current);
    float flowing = smoothstep(.004, .075, speed);
    float along = dot(current, u_waterWind.xy) / max(speed, .004);
    float following = smoothstep(-.65, .95, along);
    vec3 bands = mix(vec3(.025, .17, 1.0), vec3(.78, .78, .80), following);
    return mix(vec3(1.0), bands * smoothstep(.13, .85, u_waterWind.z), flowing);
}

// Swell, chop and ripple shares, each 0..1.
// The water's own part: its bank, its depth and its current, which change within metres.
vec3 waterFieldEnergy(vec4 field) {
    float bank = (field.r * 2.0 - 1.0) * SHORE_RANGE * HEX_METRES;
    float depth = field.g * 4.0 * u_levelHeight / u_metre;
    return smoothstep(vec3(1.0, .3, 0.0), vec3(10.0, 4.0, 1.0), vec3(bank))
          * smoothstep(vec3(.5, .1, 0.0), vec3(6.0, 1.5, .25), vec3(depth)) * waterWindShare(field);
}

// The fetch's part: open water across and upwind, which changes over tens of metres.
vec3 waterFetchEnergy(vec4 fetch) {
    vec2 wind = dot(u_waterWind.xy, u_waterWind.xy) > .0001 ? normalize(u_waterWind.xy) : vec2(.8, .6);
    vec4 toward = max(vec4(wind.x, -wind.x, wind.y, -wind.y), vec4(0.0));
    float upwind = dot(fetch, toward) / max(dot(toward, vec4(1.0)), .001);
    // Residual swell comes from distant weather, so a zero local wind must not shelter the coast according to
    // an arbitrary wind bearing. As the local wind grows, its fetch takes over the long band too.
    float openReach = max(max(fetch.x, fetch.y), max(fetch.z, fetch.w));
    float swellFetch = mix(openReach, upwind, smoothstep(0.0, .25, u_waterWind.z));
    float across = min(fetch.x + fetch.y, fetch.z + fetch.w);
    return smoothstep(vec3(25.0, 4.0, 0.0), vec3(110.0, 30.0, 4.0), vec3(across))
          * smoothstep(vec3(40.0, 5.0, 0.0), vec3(450.0, 90.0, 10.0), vec3(swellFetch, upwind, upwind));
}

vec3 waterWaveEnergy(vec2 world, vec4 field, vec4 fetch) {
    return waterFieldEnergy(field) * waterFetchEnergy(fetch);
}
