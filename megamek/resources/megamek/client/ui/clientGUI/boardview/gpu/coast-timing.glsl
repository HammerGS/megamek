// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A wave set travels obliquely along the beach. Evaluate at its landfall so the same
// pulse reshapes the crest, carries the broken foam and advances the wet edge.
const float COAST_RATE = 1.39;
const float COAST_PEAK = 1.85;
const float COAST_PERIOD = 6.2831853;
vec2 coastTimingAt(vec2 landfall, float time) {
    float set = sin(dot(landfall, vec2(3.7, 5.3)) - .48 * time);
    float crossSea = sin(dot(landfall, vec2(-9.3, 6.1)) + .34 * time);
    float phase = COAST_RATE * time + 1.14 * set + .49 * crossSea;
    float packet = .5 + .5 * sin(dot(landfall, vec2(5.8, -3.6)) - .71 * time + set);
    return vec2(phase, smoothstep(.0, 1.0, packet + .19 * crossSea));
}

vec2 coastTiming(vec2 landfall) {
#ifdef SOIL_PASS
    return coastTimingAt(landfall, u_shoreTime);
#elif defined(VK_BOARD)
    return coastTimingAt(landfall, u_fallTime);
#else
    return coastTimingAt(landfall, u_rainTime);
#endif
}

// Positive after the crest passes. Reset between waves, while the foam is invisible.
float coastAge(float phase) {
    return fract(phase * .15915494 + .25) * 6.2831853 - 1.5707963;
}

// Run-up loses speed climbing the beach, then drains more slowly. Returns to rest before the next wave.
float coastSurge(float phase) {
    float t = mod(phase, COAST_PERIOD);
    float speed = max(0.0, 1.0 - t / COAST_PEAK);
    return (1.0 - speed * speed) * (1.0 - smoothstep(COAST_PEAK, 5.65, t));
}

#ifdef VK_BOARD
// Sample each packet at one fixed time. Its high-water mark stays on the ground as
// the front retreats, and the new packet inherits the exact mark of the last one.
float coastPacket(vec2 p, float cycle) {
    return coastTimingAt(p, (cycle * COAST_PERIOD + COAST_PEAK) / COAST_RATE).y;
}

float coastImpact(vec2 seaward, float packet) {
    float incidence = max(0.0, -dot(u_seaWind.xy, seaward));
    return smoothstep(.21, .82, u_seaWind.z) * (.23 + .77 * incidence)
          * smoothstep(.48, .96, packet);
}

// Vertical excursion in metres where the incident and reflected waves meet.
float coastReach(vec2 timing) {
    return (.09 + .67 * u_seaWind.z) * (.52 + .77 * timing.y);
}
#endif
