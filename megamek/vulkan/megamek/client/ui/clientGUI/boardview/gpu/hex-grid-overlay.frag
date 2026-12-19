// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
// Match the labels' per-hex ink, mixed in display space as in hex-grid.frag.
layout(std430, set=0, binding=0) readonly buffer History { vec4 board; vec4 thresholds; vec2 cells[]; };
layout(input_attachment_index=0, set=0, binding=1) uniform subpassInput u_depth;
layout(set=0, binding=2) uniform sampler2D u_color;
layout(push_constant) uniform Grid {
    mat4 u_inverseView;
    float u_hexWidth;
    float u_gridShade;
};
layout(location=0) out vec4 outColor;

// GRID_PATTERN

void main() {
    float depth = subpassLoad(u_depth).r;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    vec4 point = u_inverseView * vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), depth, 1.0);
    // The pattern's derivatives need every lane of the quad, so it runs before the discard.
    float ink = 1.0 - terrainGrid(point.xy / (point.w * u_hexWidth));
    // Zero is the reversed-depth clear value: the sky has no grid.
    if (depth <= 0.0 || ink <= 0.0) { discard; }
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    vec2 owner = boardHex(point.xy * vec2(1.0, -1.0) / (point.w * board.zw));
    float tint = 0.0;
    if (all(greaterThanEqual(owner, vec2(0.0))) && all(lessThan(owner, board.xy))) {
        tint = clamp(cells[int(owner.y) * int(board.x) + int(owner.x)].y, 0.0, 1.0);
    }
    outColor = vec4(toLinear(mix(scene.rgb, vec3(tint), ink)), scene.a);
}
