// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The two time slices share the exact UV of the immutable current atlas, even at reduced resolution.
layout(binding=2) uniform texture2DArray u_liquidHistory;
layout(binding=18) uniform sampler historyFilter;

vec4 liquidHistory(vec2 uv) {
    if (u_transportMix < 0.0) return vec4(0.0);
    vec4 a = textureLod(sampler2DArray(u_liquidHistory, historyFilter), vec3(uv, 0.0), 0.0);
    vec4 b = textureLod(sampler2DArray(u_liquidHistory, historyFilter), vec3(uv, 1.0), 0.0);
    return mix(a, b, u_transportMix);
}
