// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A single moving front. Offshore its position is measured along the shelf. Once
// it crosses zero, the height of the actual bank decides how far the sheet runs.
struct ShoreWave {
    float foam;
    float slope;
    float sheet;
    float damp;
};

// Project the bank's rise into the same units as distance across the shelf.
const float RUN_PER_RISE = 5.0;
ShoreWave shoreWave(sampler2DArray detail, vec2 p, vec2 seaward, float offshore, float pixel, float swell,
      float metresDeep) {
    float metres = u_boardScale.x / u_boardScale.z;
    vec2 landfall = p - seaward * (offshore / metres);
    float distance = max(0.0, offshore);
    // Travel time increases more slowly out in deeper water. At the contact the
    // incoming lip and the rising sheet have the same phase and texture origin.
    float lead = coastLead(distance, metresDeep);
    CoastSet waves = coastSet(landfall, lead);
    float incidence = max(0.0, -dot(seaward, u_seaWind.xy));
    float wind = u_seaWind.z * (.60 + .40 * incidence);
    float energy = max(.36 * swell, smoothstep(.025, .42, wind) * (.50 + .64 * wind));
    float lod = log2(max(.1, pixel * 38.0));
    vec2 at = p * metres;
    vec4 grain = textureLod(detail, vec3(at * .14, 0.0), lod) - .5;
    float rough = .34 * grain.r + .23 * grain.g;
    float width = .17 + .45 * pixel;
    float inland = max(0.0, -offshore) - rough;
    float stranded = 0.0;
    ShoreWave wave = ShoreWave(0.0, 0.0, 0.0, 0.0);
    for (int i = 0; i < 2; i++) {
        float age = waves.age + float(i) * COAST_STEP;
        float power = waves.power[i];
        float crest = (.50 + .69 * power) * energy;
        float peak = (.065 + .35 * wind) * (.21 + .87 * power);
        float ebb = smoothstep(COAST_PEAK, 2.8, age);
        float reach = peak * RUN_PER_RISE;
        // The same bubbles travel with the lip, slow at the high-water mark and
        // drain back. Offset successive trains so a rebound can pass under a crest.
        float travel = age - lead;
        float shift = travel < 0.0 ? travel : reach * coastSurge(travel);
        vec2 uv = (at + seaward * shift) * .29 + grain.rg * .12 + power * vec2(.37, -.43);
        vec4 lace = textureLod(detail, vec3(uv, 0.0), lod + 1.0) - .5;
        float froth = lace.b + .53 * lace.a + .46 * grain.b;
        float front = lead + shift - inland + .19 * lace.g;
        float alive = smoothstep(-.70, -.28, age) * (1.0 - smoothstep(4.2, 5.54, age));
        float sheet = smoothstep(-width, width, front) * smoothstep(-.38, .1, age)
              * (1.0 - smoothstep(2.65, COAST_END, age));
        float lip = 1.0 - smoothstep(.02, width + .17, abs(front - .07));
        float bubbles = smoothstep(-.11, .21, froth + .20 * lip);
        float decay = 1.0 - smoothstep(.59, 2.75, age);
        float broken = lip * (1.0 - .91 * ebb) + .96 * sheet * decay;
        float spill = smoothstep(-.22, .38, power + .43 * incidence + .39 * grain.a);
        float zone = 1.0 - smoothstep(.9, 2.7 + 2.5 * power, distance);
        float foam = crest * spill * zone * min(1.0, broken) * (.11 * lip + .065 * sheet + .95 * bubbles) * alive;
        wave.foam += (1.0 - wave.foam) * clamp(foam, .0, 1.0);
        wave.slope += crest * alive * (1.0 - smoothstep(.0, 1.62, abs(age))) * sin(3.7 * age);
        wave.sheet = max(wave.sheet, sheet * (.58 + .42 * smoothstep(.0, .66, front)));
#ifdef SOIL_PASS
        // Fixed bubbles and damp sand outlive the falling sheet. A fresh sheet
        // covers the mark regardless of which wave deposited it.
        float mark = reach - inland;
        float drained = ebb * (1.0 - smoothstep(3.3, 5.54, age + .55 * max(grain.b, 0.0)));
        wave.damp = max(wave.damp, drained * smoothstep(-width, width, mark));
        float trace = 1.0 - smoothstep(.04, width + .20, abs(mark - .17));
        stranded = max(stranded, drained * trace
              * smoothstep(.015, .29, grain.b + .5 * grain.a - .067 * (age - 3.0)));
#endif
    }
    wave.foam = max(wave.foam, .42 * energy * stranded * (1.0 - wave.sheet));
    return wave;
}
