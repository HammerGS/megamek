// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Rain motion and appearance. The shared particle stages supply wind, camera, fade and lighting.
#ifdef WEATHER_VERTEX
#define RAIN_DROPS
const float FALL_SPEED = 16.0;
const float SEED_OFFSET = 0.0;

vec2 particleDrift(vec3 seed) { return vec2(0.0); }

vec2 particleSize(float projectedSpeed) {
    // The shutter sees only motion across the image. Looking straight along the fall gives a disc.
    float radius = .026 * u_level;
    return vec2(radius, length(vec2(radius, projectedSpeed * .024)));
}

// A head-on drop briefly catches the sky. Give each fall a different focus depth, so a still camera
// sees changing glints instead of an unmoving layer of dots. Inclined streaks carry their own motion.
void rainGlint(float drop, float height, float projectedSpeed, inout vec2 size, inout float fade) {
    float headOn = 1.0 - smoothstep(0.0, 2.0 * u_level, projectedSpeed);
    float glint = 1.0 - smoothstep(.03, .25, abs(height - mix(.42, .74, drop)));
    size *= mix(.78, 1.15, drop) * mix(1.0, .72 + .28 * glint, headOn);
    fade *= mix(.60, 1.0, drop) * mix(1.0, .12 + .88 * glint, headOn);
}
#else
vec4 particleAppearance(vec2 uv) {
    return vec4(0.76, 0.83, 0.92, particleDisc(uv) * 0.64);
}
#endif
