// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
#define BOARD_HEX_ONLY
layout(input_attachment_index=0, set=0, binding=1) uniform subpassInput u_depth;
layout(set=0, binding=2) uniform sampler2D u_color;
layout(location=0) out vec4 outColor;

// FIELD_OF_VIEW

void main() {
    float depth = subpassLoad(u_depth).r;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    vec3 position = fovPosition(uv, depth);
    vec3 normal = fovNormal(position);
    // Keep sky lanes for the derivatives at silhouettes. Zero is the reversed-depth clear value.
    if (depth <= 0.0) { discard; }
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    vec3 display = fieldOfViewAt(scene.rgb, position, normal);
    // The pass loads the original attachment. Leave unchanged pixels in their exact encoded form.
    if (all(equal(display, scene.rgb))) { discard; }
    outColor = vec4(toLinear(display), scene.a);
}
