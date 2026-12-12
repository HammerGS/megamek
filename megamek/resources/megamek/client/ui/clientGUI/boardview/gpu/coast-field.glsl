// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One description of the beach for the water and the bank. Compute on the mesh, at the scale
// of the shore field. XY points offshore, Z is room for surf, W signed distance inland in metres.
vec4 coastBank(sampler2D map, vec2 uv, vec2 metre, vec4 field) {
    float inland = (.5 - field.r) * 24.0;
    vec2 current = (field.ba * 255.0 - 128.0) / 127.0;
    if (abs(inland) > 10.0 || dot(current, current) >= .01) return vec4(0.0, 0.0, 0.0, inland);
    vec2 dx = vec2(metre.x * 1.8, 0.0), dy = vec2(0.0, metre.y * 1.8);
    vec2 normal = vec2(textureLod(map, uv + dx, 0.0).r - textureLod(map, uv - dx, 0.0).r,
          textureLod(map, uv + dy, 0.0).r - textureLod(map, uv - dy, 0.0).r);
    normal /= max(length(normal), .06);
    // A channel or the lee of an island cuts the incoming wave short.
    float beyond = textureLod(map, uv + normal * metre * 10.5, 0.0).r;
    float room = smoothstep(3.0, 7.0, (beyond - field.r) * 24.0 + min(-inland, 0.0));
    room *= 1.0 - smoothstep(.01, .095, length(current));
    return vec4(normal, room, inland);
}
