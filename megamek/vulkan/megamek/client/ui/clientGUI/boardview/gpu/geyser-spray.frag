#version 450
// TONE_CURVE
layout(push_constant) uniform Light { layout(offset=64) vec3 u_light; };
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location = 0) out vec4 fragColor;
layout(location=0) in vec2 v_uv;
layout(location=1) in vec2 v_effect;
 // The terrain's linear daylight, shaded before the shared atmosphere composite.
// This spray palette already represents linear scattering, like the incident light.

// EFFECT_NOISE

float turbulence(vec2 p) { return effectNoise(p) * .57 + effectNoise(p * 2.0) * .28 + effectNoise(p * 4.0) * .15; }

void main() {
    float kind = floor(v_effect.x / 100.0), seed = floor(mod(v_effect.x, 100.0)), age = fract(v_effect.x);
    vec2 p = v_uv;
    float radius = length(p), alpha = 0.0;
    vec3 color = vec3(.88, .94, .96);
    if (kind < .5) {
        float wave = .80 + .025 * sin((radius > 0.0 ? atan(p.y, p.x) : 0.0) * 13.0 + age * 6.283);
        alpha = (1.0 - smoothstep(.014, .075, abs(radius - wave))) * (.5 + .5 * effectNoise(p * 24.0));
    } else if (kind < 1.5) {
        float t = clamp(p.y, 0.0, 1.0);
        vec2 flow = vec2(p.x * 3.0 + seed * 7.0, t * 16.0 - age * 40.0);
        float grains = turbulence(flow), streaks = effectNoise(flow * vec2(2.5, .4));
        float edge = abs(p.x + .10 * sin(t * 24.0 + age * 6.283 + seed));
        alpha = (1.0 - smoothstep(.18 + .22 * t, .63 + .32 * t, edge));
        alpha *= smoothstep(0.0, .06, t) * (1.0 - smoothstep(.68, 1.0, t));
        alpha *= .36 + .64 * smoothstep(.18, .70, grains * .65 + streaks * .35);
        color = mix(vec3(.55, .71, .76), vec3(.99), grains);
    } else if (kind < 2.5) {
        vec2 curl = vec2(sin(p.y * 4.0 + age * 5.0 + seed), cos(p.x * 3.0 - age * 3.0));
        float vapour = turbulence(p * 3.5 + curl * .45 + vec2(seed * 3.0, -age * 2.5));
        alpha = (1.0 - smoothstep(.24, 1.0, radius)) * smoothstep(.20, .75, vapour);
        color = mix(vec3(.69, .76, .78), vec3(.98), vapour);
    } else if (kind < 3.5) {
        float tail = clamp(p.y, 0.0, 1.0);
        alpha = (1.0 - smoothstep(.10, .85, abs(p.x))) * sin(tail * 3.14159);
        color = vec3(.94, .98, 1.0);
    } else if (kind < 4.5) {
        float time = age * 6.283;
        float a = sin(p.x * 19.0 + p.y * 13.0 - time * 2.0);
        float b = sin(p.x * 11.0 - p.y * 23.0 + time * 3.0);
        float glint = pow(max(0.0, a * .55 + b * .45), 8.0);
        color = mix(vec3(.045, .22, .25), vec3(.76, .89, .9), glint);
        alpha = (1.0 - smoothstep(.74, 1.0, radius)) * (.26 + .5 * glint);
    } else if (kind > 6.5) {
        // The thin perimeter freezes first, leaving incandescent seams between dark flakes.
        float grain = turbulence(p * 3.5 + vec2(seed * 2.3, seed * 1.4));
        float edge = radius + .75 * (.5 - grain);
        float heat = 1.08 - 1.25 * age - .58 * edge + .66 * (grain - .5);
        vec3 basalt = vec3(.023, .016, .014) * (.56 + grain) * u_light;
        color = mix(basalt, vec3(1.4, .055, .001), smoothstep(.06, .48, heat));
        color = mix(color, vec3(3.4, .91, .057), smoothstep(.47, .99, heat));
        alpha = 1.0 - smoothstep(.58, .88, edge);
    } else {
        // The sheet stretches into a thin thread behind the heavier head. A bead has
        // padding in the same quad for its glow, so a bright speck never needs a bloom pass.
        bool sheet = kind < 5.5;
        if (!sheet) p *= 2.4;
        vec2 flow = sheet ? vec2(p.x * 2.6, p.y * 8.0 - age * 4.0) : p * 1.7;
        float grain = turbulence(flow + vec2(seed * 7.0, seed * 3.0));
        float edge = sheet ? abs(p.x) + .32 * p.y : length(p);
        if (sheet && seed >= 85.0) edge = length(vec2(p.x * (1.7 - p.y), 1.38 * (p.y - .62)));
        float rim = edge + (sheet ? .78 : .46) * (.5 - grain);
        float skin = 1.0 - smoothstep(.54, .81, rim);
        if (sheet) {
            skin *= smoothstep(0.0, .055, p.y) * (1.0 - smoothstep(.82, 1.0, p.y));
            skin *= smoothstep(.03, .28, grain - .23 * age);
        }
        // A hot interior, cooler ragged edges, then an oxidised shell as the clot descends.
        float heat = clamp(1.02 + .81 * (grain - .5) - .52 * rim - .58 * age * age, 0.0, 1.0);
        color = mix(vec3(.035, .003, .001), vec3(1.85, .062, .002), smoothstep(.10, .48, heat));
        color = mix(color, vec3(4.0, .53, .012), smoothstep(.42, .76, heat));
        color = mix(color, vec3(6.0, 1.85, .215), smoothstep(.67, .97, heat));
        float glow = sheet ? 0.0 : .24 * (1.0 - smoothstep(.35, 2.35, edge)) * (1.0 - .86 * age * age);
        alpha = mix(glow, 1.0, skin);
        color = mix(vec3(1.0, .12, .003), color, skin / max(.001, alpha));
    }
    if (kind < 4.5) color *= u_light;
    alpha *= v_effect.y;
    if (alpha < .002) discard;
    fragColor = vec4(shoulder(color), alpha);
}
