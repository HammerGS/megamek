// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

layout(push_constant) uniform Chart {
    mat4 u_view;
    vec4 projection;
    vec2 u_far;
    float u_build;
    float u_fade;
};
layout(location=0) in vec2 v_uv;
layout(location=1) in float v_when;
layout(location=2) in float v_kind;
layout(location=3) in vec3 v_tone;
layout(location=4) in float v_near;
layout(location=0) out vec4 color;

// LIGHT_MODEL
vec4 starLight() {
    float since = u_build - v_when;
    if (since < 0.0) {
        discard;
    }
    float fresh = 1.0 - smoothstep(0.0, 0.06, since);
    vec2 d = v_uv * 2.0 - 1.0;
    float r2 = dot(d, d);
    float a;
    if (v_kind > 1.5) {
        a = exp(-r2 * 4.0) * 0.07 * smoothstep(0.0, 0.15, since);
        fresh = 0.0;
    } else if (v_kind > 0.5) {
        a = (exp(-r2 * 9.0) + 0.35 * exp(-r2 * 2.5)) * (0.8 + 1.5 * fresh);
    } else {
        float across = 1.0 - abs(v_uv.y * 2.0 - 1.0);
        a = across * across * 0.35 * (1.0 + 3.0 * fresh);
    }
    return vec4(v_tone + fresh * 0.4, clamp(a * v_near * u_fade, 0.0, 1.0));
}
void main() {
    vec4 light = starLight();
    color = vec4(toLinear(light.rgb) * light.a, 0.0);
}
