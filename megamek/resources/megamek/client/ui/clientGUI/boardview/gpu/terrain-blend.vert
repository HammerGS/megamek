// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Added to the sculpted terrain vertex shader; GpuSurfaceBlend calls terrainBlendWeights from main.
#ifdef terrainBlendFlag
// A height-field hex's weights come from its own attributes instead (field-morph.glsl, fieldCoverWeights).
#ifndef FIELD_COVER_LOCATION
in vec4 a_coverWeights;
in float a_coverInterpolation;
in vec4 a_coverFoot;
#endif
out vec4 v_coverWeights;
out float v_coverInterpolation;
out vec4 v_coverFoot;
#endif

// The shore field is coarse (16 samples per hex). Sample it at the bank vertices so the
// fragment stage can use the same waterline without another texture unit.
uniform sampler2D u_beachField;
uniform vec4 u_beachMap;
uniform float u_metre;
out vec4 v_beachBank;
// COAST_FIELD

void terrainBlendWeights() {
    v_beachBank = vec4(0.0, 0.0, 0.0, 25.0);
    #ifdef colorFlag
    if (u_beachMap.x > 0.0 && a_color.a < .25 && a_color.b < .125) {
        vec2 world = (u_worldTrans * vec4(a_position, 1.0)).xy;
        vec2 uv = world * u_beachMap.xy + u_beachMap.zw;
        v_beachBank = coastBank(u_beachField, uv, u_beachMap.xy * u_metre, textureLod(u_beachField, uv, 0.0));
    }
    #endif
    #if defined(terrainBlendFlag) && !defined(FIELD_COVER_LOCATION)
    v_coverWeights = a_coverWeights;
    v_coverInterpolation = a_coverInterpolation;
    v_coverFoot = a_coverFoot;
    #endif
}
