// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(push_constant) uniform Space {
    vec3 forward;
    float seconds;
    vec3 right;
    vec3 up;
    vec4 source;
    vec3 tint;
};
layout(location=0) out vec3 ray;
layout(location=1) flat out float time;
layout(location=2) flat out vec4 light;
layout(location=3) flat out vec3 lightColor;

void main() {
    vec2 clip = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2) * 2.0 - 1.0;
    gl_Position = vec4(clip, 0.0, 1.0);
    ray = forward + clip.x * right - clip.y * up;
    time = seconds;
    light = source;
    lightColor = tint;
}
