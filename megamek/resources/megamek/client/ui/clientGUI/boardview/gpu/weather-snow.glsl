// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef WEATHER_VERTEX
const float FALL_SPEED = 1.65;
const float SEED_OFFSET = 1.0;
const float CONTACT_TIME = .32;

float fallRate(float mass) { return mix(.46, 1.18, mass); }
float windCarry(float mass) { return mix(1.04, .84, mass); }

vec2 particleDrift(vec3 seed) {
    // A broad drifting eddy with a faster, weaker flutter. Independent phases prevent sheets of flakes.
    vec2 phase = seed.xy * 31.0 + u_clock * vec2(1.18 + seed.z, .87 + seed.x);
    return (.24 * sin(phase) + .045 * cos(phase.yx * 2.73 + seed.z * 13.0)) * u_level;
}

void land(vec3 seed, float age, inout vec3 center, inout float speed, inout float fade) {
    fade *= 1.0 - smoothstep(0.0, CONTACT_TIME, age);
    speed = 0.0;
}

vec2 iceSize(vec3 seed, float mass, float height, float projectedSpeed, float focus, inout float fade) {
    float spin = seed.x * 32.0 + u_clock * mix(-2.7, 2.7, seed.y);
    float roll = seed.y * 27.0 + u_clock * (2.1 + seed.z * 3.3);
    float face = abs(cos(roll));
    float nearBlur = max(1.0 - focus, smoothstep(.68, .95, height) * mass);
    float radius = mix(.032, .122, mass * mass) * (1.0 + .42 * nearBlur);
    // The projected area and brightness both change as a loose cluster tumbles edge-on.
    fade *= mix(.57, 1.0, face) * (1.0 - .47 * nearBlur) * mix(.72, 1.0, seed.z);
    v_form = vec4(spin, face, 0.0, nearBlur);
    return vec2(radius * u_level);
}
#else
vec4 particleAppearance(vec2 uv) {
    float spin = v_form.x, face = v_form.y;
    vec2 basis = vec2(cos(spin), sin(spin));
    vec2 p = vec2(dot(uv, basis), dot(uv, vec2(-basis.y, basis.x)));
    p.y /= mix(.42, .94, face);
    // Overlapping grains with broken, feathered edges. Integrate unresolved clusters as a soft footprint.
    float body = length(p) - .55;
    float lobes = min(length(p - vec2(.47, .12)) - .34, length(p + vec2(.44, .26)) - .36);
    lobes = min(lobes, min(length(p - vec2(-.21, .49)) - .29, length(p - vec2(.17, -.48)) - .25));
    float edge = min(body, lobes) + .065 * sin(17.0 * p.x + face * 3.0) * sin(14.0 * p.y);
    float blur = .10 + .48 / max(v_form.z, 1.0) + .34 * v_form.w;
    float density = 1.0 - smoothstep(-blur, blur, edge);
    float resolved = smoothstep(.9, 3.8, v_form.z) * (1.0 - v_form.w);
    float coverage = mix(particleDisc(uv), density, resolved);
    float glint = pow(max(0.0, dot(basis, v_sun.xy) * .5 + .5), 14.0) * face;
    float scatter = 1.34 + .22 * face + .19 * dot(uv, v_sun.xy) + .48 * glint;
    vec3 white = vec3(.94, .97, 1.0);
    return vec4(white * mix(1.0, scatter, v_sun.w), coverage * .78);
}
#endif
