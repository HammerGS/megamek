#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location = 0) out vec4 fragColor;
in vec3 v_normal;
uniform float u_magmaMode;
#if defined(volcanicFlag) && defined(colorFlag)
in vec2 v_magmaUV;
in vec4 v_color;
#endif
uniform float u_normalMaps;
// 1 for a mirror image drawn as it is (a placed geyser), whose reversed winding turns its visible faces into back faces.
uniform float u_mirrored;
// magma-flow-functions
void main() {
    vec3 geometric = visibleFace(dFdx(v_cloudPosition), dFdy(v_cloudPosition), -viewDirection());
    vec3 face = normalize(v_normal);
    if (gl_FrontFacing == (u_mirrored > .5)) face = -face;
    vec3 position = v_cloudPosition / u_metre;
    vec3 eye = -viewDirection();
    vec2 current = vec2(0.0);
    float shore = .4, bank;
    if (u_magmaFieldMap.x > 0.0) {
        vec4 field = magmaField(v_cloudPosition.xy);
        current = magmaCurrent(field);
        shore = magmaShore(field);
    }
    vec4 sheet = vec4(0.0);
#if defined(volcanicFlag) && defined(colorFlag)
    if (u_magmaMode == 2.0) sheet = vec4(v_magmaUV, v_color.rg);
    else shore = min(shore, v_color.r);
#endif
    float coverage;
    Volcanic material = magmaFlowSurface(position, face, eye, current, sheet, shore, bank, coverage);
    fragColor = magmaOutput(magmaChill(material, shore), geometric, bank, 1.0);
    fragColor.a *= coverage;
}
