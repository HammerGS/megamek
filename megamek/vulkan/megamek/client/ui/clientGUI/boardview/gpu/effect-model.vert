#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 point;
layout(location=1) in vec4 tint;
layout(location=2) in vec4 rowX;
layout(location=3) in vec4 rowY;
layout(location=4) in vec4 rowZ;
layout(push_constant) uniform View { mat4 projection; };
layout(location=2) out vec4 v_color;
void main() {
    vec4 p = vec4(point, 1.0);
    vec3 world = vec3(dot(rowX,p), dot(rowY,p), dot(rowZ,p));
    gl_Position = projection * vec4(world, 1.0);
    gl_Position.y = -gl_Position.y;
    v_color = tint;
}
