// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
// FIELD_PARAMETERS
// The tactical terrain mesh carries a hex coordinate for each triangle.
layout(location=0) in vec3 a_xyz;
#define a_position vec4(a_xyz, 1.0)
layout(location=1) in vec2 a_texCoord0;
layout(location=0) flat out ivec2 v_cell;
layout(location=1) out vec2 v_local;
void main() {
    v_cell = ivec2(a_texCoord0 + 0.5);
    vec2 center = vec2((a_texCoord0.x * 0.75 + 0.5) * pc.board.z,
          (a_texCoord0.y + mod(a_texCoord0.x, 2.0) * 0.5 + 0.5) * pc.board.w);
    // Board pixels from the owner's centre, y down, as the hex-mask pass measures them.
    v_local = a_position.xy * vec2(1.0, -1.0) / pc.hexScale - center;
    gl_Position = pc.view * a_position;
    gl_Position.y = -gl_Position.y;
}
