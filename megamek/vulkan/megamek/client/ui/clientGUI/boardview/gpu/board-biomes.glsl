// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(binding=12) uniform sampler2DArray u_hexes;
#define MAP_PASS
#define u_metre u_boardScale.z
#define u_levelHeight u_boardScale.y
#define u_board textureSize(u_hexes, 0).xy
#define u_biomeBoard vec2(u_board)
vec4 boardHex(ivec2 hex) { return texelFetch(u_hexes, ivec3(hex, 0), 0); }
