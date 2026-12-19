// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#define MAP_PASS
#define u_metre u_boardScale.z
#define u_levelHeight u_boardScale.y
#ifdef WATER_PASS
// Width, height and scalar offset follow the table in the immutable part of the light buffer.
#define waterHexes lightData[int(u_reliefLayers) - 1]
#define u_biomeBoard vec2(waterHexes.xy)
vec4 boardHex(ivec2 hex) {
    return unpackUnorm4x8(uint(lightWord(waterHexes.z + hex.y * waterHexes.x + hex.x))).wzyx;
}
#else
layout(binding=12) uniform sampler2DArray u_hexes;
#define u_board textureSize(u_hexes, 0).xy
#define u_biomeBoard vec2(u_board)
vec4 boardHex(ivec2 hex) { return texelFetch(u_hexes, ivec3(hex, 0), 0); }
#endif
