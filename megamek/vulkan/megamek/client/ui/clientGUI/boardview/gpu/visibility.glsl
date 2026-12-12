// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(binding=3)
#endif
uniform sampler2D u_shadow;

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
    vec2 uv = (floor(p) + 0.5) / size;
    vec4 depths = vec4(textureLod(u_shadow, uv, 0.0).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(1, 0)).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(0, 1)).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(1, 1)).r);
    vec4 lit = step(vec4(ref), depths);
    return mix(mix(lit.x, lit.y, f.x), mix(lit.z, lit.w, f.x), f.y);
}
