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
// STAR_LIGHT
void main() {
    vec4 light = starLight();
    color = vec4(toLinear(light.rgb) * light.a, 0.0);
}
