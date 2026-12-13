// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(std140, binding=5) uniform Board {
    vec4 u_terrain[64];
    vec4 u_boardScale;
    vec4 u_illumination[2];
#if defined(COVER_PASS) || defined(SOIL_PASS)
    vec4 u_coverLight[3];
    vec4 u_coverParams;
    vec2 u_groundLevels;
    vec2 u_cropKeep;
    vec2 u_cropFade;
    float u_soilSlot;
    float u_pad;
    vec4 u_land[16];
    vec4 u_waterWind;
#endif
};
#ifdef COVER_PASS
#define u_light u_coverLight
#endif
#else
uniform vec4 u_terrain[64], u_illumination[2];
#endif
