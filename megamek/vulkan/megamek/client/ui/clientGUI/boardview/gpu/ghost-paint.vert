// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

layout(location=0) in vec3 position;
layout(location=1) in vec2 uv;
layout(push_constant) uniform View {
    mat4 projection;
    uint rgba;
    float opacity;
};
layout(location=0) out vec2 coords;
layout(location=1) out vec4 tint;

void main() {
    gl_Position = projection * vec4(position, 1.0);
    gl_Position.y = -gl_Position.y;
    coords = uv;
    tint = unpackUnorm4x8(rgba).abgr;
    tint.a *= opacity;
}
