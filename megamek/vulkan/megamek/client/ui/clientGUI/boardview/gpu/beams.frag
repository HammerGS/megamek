#version 450
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec2 v_uv;
layout(location=1) in vec2 v_effect;
// A laser's colour (display RGB) and, in alpha, how white its hot core burns (GpuAttackEffects.laserTint).
layout(location=2) in vec4 v_color;
// LIGHT_MODEL
// Integer kind: laser, PPC / arc, charge, TAG line, TAG spot, tinted glare, then a C3 network's link, node and relay
// (GpuNetworkLinks). Beam phase follows playback.

void main() {
    float kind = floor(v_effect.x);
    if (kind > 5.5) {
        // Faint light in the side's colour: a hair of light in a soft halo along a link, a small dot on each member,
        // and a small open diamond for a network's relay. The pulse travelling along a link is in its alpha.
        vec3 tint = toLinear(v_color.rgb);
        vec3 hot = mix(tint, vec3(1.0), .6);
        vec3 light;
        if (kind < 6.5) {
            float d = abs(v_uv.x);
            float aa = max(.02, fwidth(v_uv.x));
            float core = 1.0 - smoothstep(.13 - aa, .13 + aa, d);
            float halo = exp(-d * d * 7.0) * (1.0 - smoothstep(.8, 1.0, d));
            light = tint * halo * .5 + hot * core;
        } else {
            float r = length(v_uv);
            float aa = max(.02, fwidth(r));
            float halo = exp(-r * r * 6.0) * (1.0 - smoothstep(.75, 1.0, r));
            float mark = kind < 7.5 ? 1.0 - smoothstep(.16 - aa, .16 + aa, r)
                  : 1.0 - smoothstep(.05 - aa, .05 + aa, abs(abs(v_uv.x) + abs(v_uv.y) - .42));
            light = tint * halo * .55 + hot * mark;
        }
        fragColor = vec4(light, v_effect.y);
    } else if (kind > 4.5) {
        // A compact white source under a chromatic veil. The horizontal diffraction streak stays in screen space.
        float r2 = dot(v_uv, v_uv);
        float edge = 1.0 - smoothstep(.45, 1.0, r2);
        float source = exp(-r2 * 135.0);
        float streak = exp(-abs(v_uv.y) * 66.0 - abs(v_uv.x) * 3.5);
        vec3 tint = toLinear(v_color.rgb);
        vec3 veil = tint * (.18 * exp(-r2 * 4.8) + .65 * exp(-r2 * 23.0));
        vec3 hot = mix(tint, vec3(1.0), .68);
        fragColor = vec4(veil + hot * (2.8 * source + .65 * streak), edge * v_effect.y);
    } else if (kind > 3.5) {
        // The designator's spot: a small hot red point with a soft red bloom around it.
        float radius = length(v_uv);
        float core = 1.0 - smoothstep(.04, .16, radius);
        float halo = exp(-radius * radius * 5.0);
        float ring = 1.0 - smoothstep(.012, .065, abs(radius - .6));
        float ticks = smoothstep(.26, .42, min(abs(v_uv.x), abs(v_uv.y)) * 2.0);
        vec3 red = toLinear(vec3(1.0, .035, .014));
        fragColor = vec4(red * (halo + ring * ticks * .7) + vec3(2, .45, .28) * core, v_effect.y);
    } else if (kind > 2.5) {
        // The designator's line: thin, deep red and even, with none of a weapon laser's white-hot core.
        float d = abs(v_uv.x);
        float edge = exp(-d * d * 5.0);
        float core = 1.0 - smoothstep(.03, .35, d);
        fragColor = vec4(vec3(1.0, .012, .003), (.34 * edge + core) * v_effect.y);
    } else if (kind > 1.5) {
        float radius = length(v_uv);
        float core = 1.0 - smoothstep(0.08, 0.32, radius);
        float halo = exp(-radius * radius * 5.0) * (1.0 - smoothstep(0.7, 1.0, radius));
        vec3 color = mix(toLinear(vec3(0.08, 0.45, 1.0)), toLinear(vec3(0.92, 0.98, 1.0)), core);
        fragColor = vec4(color, max(core, halo * 0.8) * v_effect.y);
    } else {
        bool ppc = kind > .5;
        float train = 6.283185 * (v_uv.y * 2.0 - fract(v_effect.x));
        float pulse = pow(.5 + .5 * cos(train), 6.0);
        float d = abs(v_uv.x);
        float width = (ppc ? .088 : .063) * (1.0 + .26 * pulse);
        float aa = max(.02, .5 * fwidth(v_uv.x));
        float core = 1.0 - smoothstep(width - aa, width + aa, d);
        float sheath = exp(-d * d * 47.0);
        float halo = exp(-d * d * 5.2);
        vec3 outer = ppc ? toLinear(vec3(.09, .45, 1.0)) : toLinear(v_color.rgb);
        vec3 hot = ppc ? vec3(.74, .96, 1.0) : mix(toLinear(mix(v_color.rgb, vec3(1.0), .55)), vec3(1.0), v_color.a);
        vec3 light = outer * (sheath * 1.6 + halo * (.19 + .10 * pulse)) + hot * core * (1.5 + pulse);
        fragColor = vec4(light, v_effect.y);
    }
}
