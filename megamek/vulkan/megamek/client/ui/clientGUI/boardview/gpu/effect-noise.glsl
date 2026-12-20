// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The steam texture scrolls exactly forty cells over its lifetime. Wrap all four integer
// corners before mixing so the cycle closes, with matching noise on different GPU drivers.
float effectNoise(vec2 p) {
    uvec2 a = uvec2(mod(floor(p), 40.0));
    uvec2 b = (a + 1u) % 40u;
    uvec4 key = uvec4(a.x, b.x, a.x, b.x) * 0x8da6b343u + uvec4(a.yy, b.yy) * 0xd8163841u;
    key ^= key >> 16u;
    key *= 0x7feb352du;
    key ^= key >> 15u;
    key *= 0x846ca68bu;
    vec4 value = vec4(key >> 8u) * (1.0 / 16777216.0);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(value.x, value.y, f.x), mix(value.z, value.w, f.x), f.y);
}
