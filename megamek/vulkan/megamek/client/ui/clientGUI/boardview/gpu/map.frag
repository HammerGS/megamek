// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec4 weights;
layout(location=3) flat in float maskLayer;
layout(location=4) flat in uint owner;
layout(binding=4) uniform sampler2DArray u_mask;
layout(binding=12) uniform sampler2DArray u_hexes;
layout(location=0) out vec4 growth;
layout(location=1) out uint outID;

#define MAP_PASS
#define u_metre u_boardScale.z
#define u_levelHeight u_boardScale.y
#define u_board textureSize(u_hexes, 0).xy
#define u_biomeBoard vec2(u_board)
vec4 boardHex(ivec2 hex) { return texelFetch(u_hexes, ivec3(hex, 0), 0); }
// MAP_GROWTH

void main() {
    // Match the visible road coat's coverage, including the limits of its atlas cell.
    if (maskLayer >= 0.0) {
        if (any(lessThan(weights.zw, vec2(0.0))) || any(greaterThan(weights.zw, vec2(1.0)))) { discard; }
        if (textureLod(u_mask, vec3(weights.xy, maskLayer), 0.0).r < .5) { discard; }
    }
    outID = owner;
    if (owner == 0u) {
        growth = vec4(0.0);
    } else {
        growth = groundGrowth(world / u_metre, direction, weights.xyz / max(weights.w, .00001));
    }
}
