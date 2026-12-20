#version 450
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec2 v_uv;
layout(location=1) in vec2 v_effect;
// Integer kind: tracer, energy trail, plasma glow, flare, spray, screen, physical contact, spark, shock front.
// Fractional phase and opacity come from the shared attack clock; no wall-clock animation.
// LIGHT_MODEL

void main() {
    float kind = floor(v_effect.x);
    float phase = fract(v_effect.x);
    vec3 color;
    float alpha;
    if (kind > 7.5) {
        // Uneven dust along a thin leading edge, with a softer compression band behind it.
        float angle = atan(v_uv.y, v_uv.x + .00001);
        float ripple = sin(angle * 13.0) + .55 * sin(angle * 29.0 + phase);
        float d = length(v_uv) + ripple * .009 - .87;
        float rim = 1.0 - smoothstep(.002, .019 + fwidth(d), abs(d));
        float wake = (1.0 - smoothstep(.0, .27, abs(d + .12))) * (1.0 - smoothstep(-.03, .0, d));
        color = vec3(1.0, .76, .51);
        alpha = (.18 * rim + .055 * wake) * (.64 + .36 * ripple) * (1.0 - smoothstep(.94, 1.0, length(v_uv)));
    } else if (kind > 6.5) {
        float along = v_uv.y * 2.0 - 1.0;
        float cap = sqrt(max(0.0, 1.0 - along * along));
        float radius = abs(v_uv.x) / max(0.02, cap);
        float core = 1.0 - smoothstep(.12, .5, radius);
        float halo = exp(-radius * radius * 5.0) * (1.0 - smoothstep(0.7, 1.0, radius));
        // Spark colour is authored in display space; intensity is a separate linear radiance multiplier.
        vec3 edge = 1.4 * toLinear(vec3(1.0, 0.4 / 1.4, 0.025 / 1.4));
        vec3 hot = mix(4.0 * toLinear(vec3(1.0, 0.9, 0.425)), 2.0 * toLinear(vec3(1.0, 0.35, 0.02)), phase);
        color = mix(edge, hot, core);
        alpha = max(core, halo * 0.5) * smoothstep(0.0, 0.08, v_uv.y)
              * (1.0 - smoothstep(0.92, 1.0, v_uv.y));
        alpha *= mix(.25, 1.0, v_uv.y);
    } else if (kind < 1.5) {
        // Lengthwise falloff leaves a bright head and a fine tapered tail in its wake.
        float t = v_uv.y;
        float d = abs(v_uv.x) / (.18 + .82 * t);
        float filament = 1.0 - smoothstep(.04, .33, d);
        float plume = exp(-d * d * 4.6);
        vec3 edge = toLinear(kind < .5 ? vec3(1, .32, .025) : vec3(.015, .5, 1));
        vec3 hot = toLinear(kind < .5 ? vec3(1, .95, .65) : vec3(.7, .98, 1));
        color = edge * plume + hot * (2.8 * filament);
        alpha = smoothstep(.0, .18, t) * (.28 + .72 * t) * (1.0 - smoothstep(.9, 1.0, t));
    } else {
        float radius = length(v_uv);
        float edge = 1.0 - smoothstep(0.8, 1.0, radius);
        float halo = exp(-radius * radius * 4.5) * edge;
        float core = 1.0 - smoothstep(0.06, 0.33, radius);
        if (kind < 2.5) {
            float roll = sin(v_uv.x * 9.0 + phase * 12.0) * sin(v_uv.y * 8.0 - phase * 13.0);
            float shell = pow(max(0.0, sin(radius * 19.0 - phase * 18.0 + roll * 2.0)), 5.0);
            shell *= smoothstep(.16, .34, radius) * (1.0 - smoothstep(.58, .96, radius));
            color = vec3(.08, .29, 1.0) * halo + vec3(.12, .82, 1.0) * shell + vec3(.78, 1, 1) * core * 2.5;
            alpha = edge;
        } else if (kind < 3.5) {
            float rays = exp(-min(abs(v_uv.x), abs(v_uv.y)) * 36.0) * halo;
            color = mix(toLinear(vec3(1.0, 0.5, 0.1)), toLinear(vec3(1.0, 0.99, 0.88)), max(core, rays));
            alpha = max(core, halo * 0.32 + rays * 0.48);
        } else if (kind < 5.5) {
            float billow = sin(v_uv.x * 9.0 + phase * 6.0) * sin(v_uv.y * 7.0 - phase * 4.0);
            float curl = radius + billow * .17 + .07 * sin(21.0 * v_uv.x + 13.0 * v_uv.y + billow);
            alpha = (1.0 - smoothstep(.2, .98, curl)) * edge;
            color = kind < 4.5 ? vec3(.35, .72, .96) : mix(vec3(.27, .04, .65), vec3(.77, .28, .93), curl);
        } else {
            float angle = radius > 0.0001 ? atan(v_uv.y, v_uv.x) : 0.0;
            float sparks = pow(abs(sin(angle * 5.0 + phase * 2.0)), 14.0);
            color = mix(toLinear(vec3(0.65, 0.42, 0.18)), toLinear(vec3(1.0, 0.96, 0.8)), core);
            alpha = max(core, halo * (0.15 + sparks * 0.6));
        }
    }
    fragColor = vec4(color, alpha * v_effect.y);
}
