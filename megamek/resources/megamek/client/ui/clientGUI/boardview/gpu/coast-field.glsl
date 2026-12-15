// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
#define COAST_MAP sampler2DArray
float coastDistance(COAST_MAP map, vec2 uv) { return textureLod(map, vec3(uv, 0.0), 0.0).r; }
#else
#define COAST_MAP sampler2D
float coastDistance(COAST_MAP map, vec2 uv) { return textureLod(map, uv, 0.0).r; }
#endif

// XY points offshore, Z is room for surf, W signed distance inland in metres.
vec4 coastBank(COAST_MAP map, vec2 uv, vec2 metre, vec4 field) {
    float inland = (.5 - field.r) * 24.0;
    vec2 current = (field.ba * 255.0 - 128.0) / 127.0;
    if (abs(inland) > 10.0 || dot(current, current) >= .01) return vec4(0.0, 0.0, 0.0, inland);
    vec2 dx = vec2(metre.x * 1.8, 0.0), dy = vec2(0.0, metre.y * 1.8);
    vec2 normal = vec2(coastDistance(map, uv + dx) - coastDistance(map, uv - dx),
          coastDistance(map, uv + dy) - coastDistance(map, uv - dy));
    normal /= max(length(normal), .06);
    // A channel or the lee of an island cuts the incoming wave short.
    float beyond = coastDistance(map, uv + normal * metre * 10.5);
    float room = smoothstep(3.0, 7.0, (beyond - field.r) * 24.0 + min(-inland, 0.0));
    room *= 1.0 - smoothstep(.01, .095, length(current));
    return vec4(normal, room, inland);
}
#undef COAST_MAP
