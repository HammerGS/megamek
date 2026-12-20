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
    float age = fract(v_effect.x), seed = floor(v_effect.x);
    vec2 p = v_uv;
    float radial = dot(p, p);
    float envelope = exp(-radial * 1.6) * (1.0 - smoothstep(.45, 1.0, radial));
    vec2 curl = vec2(sin(p.y * 4.0 + age * 3.0 + seed), cos(p.x * 3.0 - age * 2.0 + seed));
    vec2 q = p * 3.0 + curl * .45 + vec2(seed, -age * 2.0);
    float wisps = effectNoise(q) * .65 + effectNoise(q * 2.13 + 3.7) * .35;
    float density = smoothstep(.14, .72, wisps);
    // Magenta-violet, cooler than the orange-red cups so they stand apart from it, as in the map's concept art.
    vec3 mist = mix(toLinear(vec3(.60, .24, .72)), toLinear(vec3(.90, .70, 1.0)), wisps);
    // The blue channel is the peak throughout this ramp. Roll off its luminance once
    // for the entire spectrum so night adaptation cannot bleach the spores white.
    float glow = smoothstep(1.5, 10.0, u_light.b);
    mist *= shoulder(mist * u_light).b / mist.b;
    mist = mix(mist, vec3(.95, .32, .99), glow * (.20 + .25 * wisps));
    density *= 1.0 + glow * .65;
    fragColor = vec4(mist, envelope * density * v_effect.y);
}
