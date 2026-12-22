#version 450
// TONE_CURVE
layout(push_constant) uniform Light { layout(offset=64) vec3 u_light; };
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Soft luminous spore wisps. The shared effects batch supplies a seeded age and lifetime opacity per puff.
layout(location=0) in vec2 v_uv;
layout(location=1) in vec2 v_effect;
// LIGHT_MODEL

// EFFECT_NOISE

void main() {
    // Signed seeded age distinguishes low haze from a rising plume. Unseeded particles are motes.
    float age = fract(abs(v_effect.x)), seed = floor(abs(v_effect.x));
    float radial = dot(v_uv, v_uv);
    if (radial >= 1.0) discard;
    if (seed == 0.0) {
        float core = exp(-34.0 * radial);
        float bloom = exp(-4.8 * radial);
        fragColor = vec4(mix(vec3(1.0, .12, .47), vec3(1.0, .85, .59), core),
              v_effect.y * min(1.0, 1.7 * core + .28 * bloom));
        return;
    }
    bool haze = v_effect.x < 0.0;
    // Roll two scales of noise through each other as the parcel ascends. A softer outer
    // envelope scatters light beyond the bright filaments without showing the quad boundary.
    vec2 p = v_uv;
    vec2 q = p * 2.7 + vec2(seed, age * (haze ? -1.2 : -3.2));
    vec2 curl = vec2(effectNoise(q + age), effectNoise(q - age + 9.1)) - .5;
    q += curl * 1.35;
    float body = effectNoise(q) * .58 + effectNoise(q * 2.17 - age) * .29
          + effectNoise(q * 4.41 + 2.4 * age) * .13;
    float fringe = length(p + curl * .19);
    float billow = smoothstep(.0, .38, .53 + .55 * body - fringe);
    float fibre = smoothstep(.24, .72, body);
    float halo = exp(-2.95 * radial);
    float density = billow * (.08 + .92 * fibre) + .19 * halo;
    if (haze) { density = mix(density, halo, .34); }
    density *= 1.0 - smoothstep(.53, 1.0, radial);
    float cool = haze ? .58 + .25 * age : smoothstep(.18, .93, age);
    vec3 mist = mix(vec3(1.0, .09, .34), vec3(.51, .16, 1.0), cool);
    mist = mix(mist, vec3(1.0, .53, .77), .44 * fibre * billow);
    // Apply one exposure roll-off to the whole spectrum, preserving colour at night.
    float peak = max(mist.r, mist.b);
    mist *= shoulder(peak * u_light).r / peak;
    float glow = smoothstep(1.5, 10.0, u_light.r);
    fragColor = vec4(mist, density * v_effect.y * (1.0 + glow * .72));
}
