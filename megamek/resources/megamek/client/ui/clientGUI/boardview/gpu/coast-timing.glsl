// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A wave set travels obliquely along the beach. Evaluate at its landfall so the same
// pulse reshapes the crest, carries the broken foam and advances the wet edge.
vec2 coastTiming(vec2 landfall) {
#ifdef SOIL_PASS
    float time = u_shoreTime;
#elif defined(VK_BOARD)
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

#ifdef VK_BOARD
// Vertical excursion in metres where the incident and reflected waves meet.
float coastReach(vec2 timing) {
    return (.09 + .67 * u_seaWind.z) * (.52 + .77 * timing.y);
}
#endif
