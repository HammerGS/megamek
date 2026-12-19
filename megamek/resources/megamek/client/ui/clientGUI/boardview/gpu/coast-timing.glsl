// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A wave set travels obliquely along the beach. Evaluate at its landfall so the same
// pulse reshapes the crest, carries the broken foam and advances the wet edge.
const float COAST_RATE = 1.39;
const float COAST_PERIOD = 6.2831853;
#ifdef VK_BOARD
const float COAST_PEAK = 1.40;
const float COAST_END = 4.52;
#else
const float COAST_PEAK = 1.85;
const float COAST_END = 5.65;
#endif
vec2 coastTimingAt(vec2 landfall, float time) {
    float set = sin(dot(landfall, vec2(3.7, 5.3)) - .48 * time);
    float crossSea = sin(dot(landfall, vec2(-9.3, 6.1)) + .34 * time);
    float phase = COAST_RATE * time + 1.14 * set + .49 * crossSea;
    float packet = .5 + .5 * sin(dot(landfall, vec2(5.8, -3.6)) - .71 * time + set);
    return vec2(phase, smoothstep(.0, 1.0, packet + .19 * crossSea));
}

vec2 coastTiming(vec2 landfall) {
#ifdef VK_BOARD
    return coastTimingAt(landfall, u_fallTime);
#else
    return coastTimingAt(landfall, u_rainTime);
#endif
}

// Positive after the crest passes. Reset between waves, while the foam is invisible.
float coastAge(float phase) {
    return fract(phase * .15915494 + .25) * 6.2831853 - 1.5707963;
}

// Run-up loses speed climbing the beach, then drains more slowly.
float coastSurge(float phase) {
#ifdef VK_BOARD
    float t = max(0.0, phase);
#else
    float t = mod(phase, COAST_PERIOD);
#endif
    float speed = max(0.0, 1.0 - t / COAST_PEAK);
    return (1.0 - speed * speed) * (1.0 - smoothstep(COAST_PEAK, COAST_END, t));
}

#ifdef VK_BOARD
// Sample each packet at one fixed time. Its high-water mark stays on the ground as
// the front retreats, and the new packet inherits the exact mark of the last one.
const float COAST_STEP = .5 * COAST_PERIOD;
const float COAST_HIT = .35;
float coastPower(vec2 landfall, float beat) {
    float peak = (beat * COAST_STEP + COAST_PEAK) / COAST_RATE;
    // A smaller following crest breaks through the draining sheet of the main one.
    return coastTimingAt(landfall, peak).y * mix(1.0, .58, mod(beat, 2.0));
}

// The next crest can overtake the previous backwash. Keep them both alive until
// the old foam has drained. Change slots while both the new and oldest edges are dry.
struct CoastSet {
    float age;
    vec2 power;
};

CoastSet coastSet(vec2 landfall, float lead) {
    float phase = coastTiming(landfall).x + lead;
    float beat = floor((phase + .70) / COAST_STEP);
    vec2 power = vec2(coastPower(landfall, beat), coastPower(landfall, beat - 1.0));
    return CoastSet(phase - beat * COAST_STEP, power);
}

float coastImpact(vec2 seaward, float packet) {
    // The normal component breaks upward. Grazing waves skim along the wall,
    // while a face turned away from the oncoming sea carries only the wash.
    float incidence = -dot(u_seaWind.xy, seaward);
    float pressure = smoothstep(-.14, .25, incidence) * (.16 + .84 * max(0.0, incidence));
    // There is still a low sheet between the peaks of a strong wave train.
    float energy = .16 + .84 * smoothstep(.08, .97, packet);
    return smoothstep(.21, .94, u_seaWind.z) * pressure * energy;
}

float coastLeap(vec2 seaward, CoastSet waves) {
    return max(coastImpact(seaward, waves.power.x) * coastSurge(waves.age - COAST_HIT),
          coastImpact(seaward, waves.power.y) * coastSurge(waves.age + COAST_STEP - COAST_HIT));
}

// The same two crests climb walls, lift the water mesh and feed the rebounding foam.
float coastRun(CoastSet waves, float lag) {
    vec2 height = (.52 + .77 * waves.power) * vec2(coastSurge(waves.age - lag),
          coastSurge(waves.age + COAST_STEP - lag));
    return max(height.x, height.y);
}

float coastReach() {
    return .09 + .67 * u_seaWind.z;
}

// Travel time to the contact. Integrate the inverse square root of depth
// over a sloping shelf with a minimum speed for the last thin breaking lip.
float coastLead(float distance, float metresDeep) {
    return distance * (.29 + 1.76 / (1.0 + sqrt(1.0 + 2.45 * metresDeep + .56 * distance)));
}

// A deep column against a hard face can reflect a wave. Shelves absorb it.
float coastReflectance(float distance, float metresDeep) {
    return smoothstep(.65, 2.8, metresDeep - .87 * distance)
          * (1.0 - smoothstep(.0, 6.0, distance));
}

float windReflection(float distance, float metresDeep) {
    return .24 * u_seaWind.z * coastReflectance(distance, metresDeep);
}

// A crest returning from a hard face passes through the next incoming trough.
// The pulse and its derivative vanish before the phase wraps to the next slot.
vec2 coastEcho(CoastSet reflected) {
    float age = reflected.age - COAST_HIT;
    float width = max(0.0, 1.0 - age * age);
    return (.32 + .68 * reflected.power.x) * width * width * vec2(width, 6.0 * age);
}
#endif
