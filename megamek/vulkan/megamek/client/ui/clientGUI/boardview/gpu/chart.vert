// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

layout(location=0) in vec3 a_position;
layout(location=1) in vec2 a_texCoord0;
layout(location=2) in float a_when;
layout(location=3) in float a_kind;
layout(location=4) in vec3 a_tone;
layout(location=5) in float a_size;
layout(push_constant) uniform Chart {
    mat4 u_view;
    vec4 projection;
    vec2 u_far;
    float u_build;
    float u_fade;
};
layout(location=0) out vec2 v_uv;
layout(location=1) out float v_when;
layout(location=2) out float v_kind;
layout(location=3) out vec3 v_tone;
layout(location=4) out float v_near;

vec4 starView() {
    v_uv = a_texCoord0;
    v_when = a_when;
    v_kind = a_kind;
    v_tone = a_tone;
    vec4 view = u_view * vec4(a_position, 1.0);
    float d = length(view.xyz);
    v_near = smoothstep(0.08, 0.5, d) * (1.0 - smoothstep(u_far.x, u_far.y, d));
    view.xy += (a_texCoord0 * 2.0 - 1.0) * a_size;
    return view;
}
void main() {
    vec4 view = starView();
    vec2 xy = view.xy * projection.xy;
    float z = dot(view.zw, projection.zw);
    gl_Position = vec4(xy.x, -xy.y, (z - view.z) * 0.5, -view.z);
}
