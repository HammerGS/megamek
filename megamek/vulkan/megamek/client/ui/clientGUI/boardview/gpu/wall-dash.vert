// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in vec3 position;
layout(location=1) in vec2 pattern;
layout(location=0) out float along;
layout(location=1) flat out int style;
layout(push_constant) uniform Wall { mat4 view; float scroll; int presentation; };
void main() {
    int key = int(pattern.y);
    int shown = key % 3;
    style = key / 3;
    along = pattern.x - scroll;
    gl_Position = shown == 0 || shown == presentation ? view * vec4(position, 1.0) : vec4(0, 0, -1, 1);
    gl_Position.y = -gl_Position.y;
}
