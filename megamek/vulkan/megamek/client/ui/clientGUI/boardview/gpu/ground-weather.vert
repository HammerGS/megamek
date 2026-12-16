// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

layout(location=0) in vec4 conditions[15];
layout(location=0) flat out vec4 layer[15];
layout(location=15) out vec2 edge;

void main() {
    vec2 corner = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    edge = corner * 2.0 - 1.0;
    gl_Position = vec4(edge, 0.0, 1.0);
    layer = conditions;
}
