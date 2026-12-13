// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(binding=3)
#endif
uniform sampler2D u_shadow;

bool orthographicView() {
    return all(equal(vec3(u_view[0][3], u_view[1][3], u_view[2][3]), vec3(0.0)));
}

vec3 towardEye(vec3 point) {
    // Orthographic depth increases toward the eye in Vulkan and away from it in the OpenGL reference.
    vec3 axis = vec3(u_view[0][2], u_view[1][2], u_view[2][2]);
#ifndef VK_BOARD
    axis = -axis;
#endif
    return normalize(orthographicView() ? axis : u_eye - point);
}

// Four depth comparisons combined using the subtexel position, including on portability devices.
float visibility(float NoL) {
    vec3 q = lightPosition * 0.5 + 0.5;
#ifdef VK_BOARD
    q.y = 1.0 - q.y;
#endif
    if (any(lessThan(q, vec3(0.0))) || any(greaterThan(q, vec3(1.0)))) { return 1.0; }
    float size = float(textureSize(u_shadow, 0).x);
    float ref = q.z - (0.35 + (1.0 - NoL) * 1.3) / size;
    vec2 p = q.xy * size - 0.5;
    vec2 f = fract(p);
    // Gather the footprint at its centre. Using q.xy directly can round across a texel before fract(p) does.
    vec4 depths = textureGather(u_shadow, (floor(p) + 1.0) / size).wzxy;
    vec4 lit = step(vec4(ref), depths);
    return mix(mix(lit.x, lit.y, f.x), mix(lit.z, lit.w, f.x), f.y);
}
