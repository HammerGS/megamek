#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One instance is a quad in perimeter order. A four-vertex strip needs the last two corners reversed.
layout(location=0) in vec3 point[4];
layout(location=4) in float bottom;
layout(location=5) in vec2 effect;
layout(location=6) in vec4 tint;
layout(push_constant) uniform View { mat4 projection; };
layout(location=0) out vec2 v_uv;
layout(location=1) out vec2 v_effect;
layout(location=2) out vec4 v_color;
void main() {
    int i = gl_VertexIndex;
    gl_Position = projection * vec4(point[i < 2 ? i : 5 - i], 1.0);
    gl_Position.y = -gl_Position.y;
    v_uv = vec2((i & 1) == 0 ? -1.0 : 1.0, i < 2 ? bottom : 1.0);
    v_effect = effect;
    v_color = tint;
}
