// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(std430, set=0, binding=0) readonly buffer Visibility { uint cells[]; };
layout(push_constant) uniform FieldOfView {
    mat4 u_fovInverseView;
    vec2 u_fovSize, u_fovHexSize;
    vec2 u_fovOptions;
    float u_fovEdge, u_dimmedDesaturation;
    vec4 u_fovEffect, u_sensorEffect;
};

vec4 fovCell(ivec2 cell) {
    // BoardFieldOfView is column-major. The low byte of each packed RGBA word carries the state.
    return unpackUnorm4x8(cells[cell.x * int(u_fovSize.y) + cell.y]).wzyx;
}

vec3 fovPosition(vec2 uv, float depth) {
    vec4 point = u_fovInverseView * vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), depth, 1.0);
    return point.xyz / point.w;
}
