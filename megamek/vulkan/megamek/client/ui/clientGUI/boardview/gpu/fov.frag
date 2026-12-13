// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
#define BOARD_HEX_ONLY
layout(std430, set=0, binding=0) readonly buffer Visibility { uint cells[]; };
layout(input_attachment_index=0, set=0, binding=1) uniform subpassInput u_depth;
layout(set=0, binding=2) uniform sampler2D u_color;
layout(push_constant) uniform FieldOfView {
    mat4 u_fovInverseView;
    vec2 u_fovSize, u_fovHexSize;
    vec2 u_fovOptions;
    float u_fovEdge, u_dimmedDesaturation;
    vec4 u_fovEffect, u_sensorEffect;
};
layout(location=0) out vec4 outColor;

vec4 fovCell(ivec2 cell) {
    // BoardFieldOfView is column-major. The low byte of each packed RGBA word carries the state.
    return unpackUnorm4x8(cells[cell.x * int(u_fovSize.y) + cell.y]).wzyx;
}

// FIELD_OF_VIEW

void main() {
    float depth = subpassLoad(u_depth).r;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    vec4 point = u_fovInverseView * vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), depth, 1.0);
    vec3 position = point.xyz / point.w;
    vec3 normal = fovNormal(position);
    // Keep sky lanes for the derivatives at silhouettes. Zero is the reversed-depth clear value.
    if (depth <= 0.0) { discard; }
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    vec3 display = fieldOfViewAt(scene.rgb, position, normal);
    // The pass loads the original attachment. Leave unchanged pixels in their exact encoded form.
    if (all(equal(display, scene.rgb))) { discard; }
    outColor = vec4(toLinear(display), scene.a);
}
