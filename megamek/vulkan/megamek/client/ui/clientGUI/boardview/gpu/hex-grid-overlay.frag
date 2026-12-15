// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
// The top view's grid over the completed scene, as hex-grid.frag draws it in OpenGL (GpuHexGrid): black display-space
// ink on every surface the pixel shows, as strong as the hex frame shade makes it.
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
    outColor = vec4(toLinear(scene.rgb * (1.0 - ink)), scene.a);
}
