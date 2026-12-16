// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
#define COAST_MAP sampler2DArray
vec4 coastField(COAST_MAP map, vec2 uv) { return textureLod(map, vec3(uv, 0.0), 0.0); }
#else
#define COAST_MAP sampler2D
vec4 coastField(COAST_MAP map, vec2 uv) { return textureLod(map, uv, 0.0); }
#endif

float coastSpeed(vec4 field) { return length(field.ba * 255.0 - 128.0) / 127.0; }

vec2 coastNormal(COAST_MAP map, vec2 uv, vec2 metre) {
    vec2 dx = vec2(metre.x * 1.8, 0.0), dy = vec2(0.0, metre.y * 1.8);
    vec2 normal = vec2(coastField(map, uv + dx).r - coastField(map, uv - dx).r,
          coastField(map, uv + dy).r - coastField(map, uv - dy).r);
    return normal / max(length(normal), .06);
}

// XY points offshore, Z is room for surf, W signed distance inland in metres.
vec4 coastBank(COAST_MAP map, vec2 uv, vec2 metre, vec4 field) {
    float inland = (.5 - field.r) * 24.0;
    float speed = coastSpeed(field);
    // Even where the current suppresses offshore surf, the last shallow
    // sheet needs a direction to carry its bubbles across the contact.
    if (abs(inland) > 10.0 || (speed >= .10 && abs(inland) > 1.75)) return vec4(0.0, 0.0, 0.0, inland);
    vec2 normal = coastNormal(map, uv, metre);
    // A channel or the lee of an island cuts the incoming wave short.
    vec4 beyond = coastField(map, uv + normal * metre * 10.5);
    float room = smoothstep(3.0, 7.0, (beyond.r - field.r) * 24.0 + min(-inland, 0.0));
    // The lee of a rock is slow even in a fast river. Test the approach as well as the
    // waterline so a passing eddy cannot launch a beach breaker back up the stream.
    room *= 1.0 - smoothstep(.01, .095, max(speed, coastSpeed(beyond)));
    return vec4(normal, room, inland);
}

#ifdef VK_BOARD
// Water just behind the edge means a small bar. Leave some windward chop
// without focusing a breaker or its drifting foam from every direction.
float coastBacking(COAST_MAP map, vec2 uv, vec2 metre, vec2 seaward, float distance) {
    vec2 inland = uv - seaward * metre * (distance + 3.2);
    float backing = smoothstep(.18, 2.4, (.5 - coastField(map, inland).r) * 24.0);
    float facing = max(0.0, -dot(u_seaWind.xy, seaward));
    return mix(.22 * facing * facing, 1.0, backing);
}
#endif
#undef COAST_MAP
