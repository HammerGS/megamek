#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Optical section where the board edge cuts the water column.
in vec3 v_waterRest;
in vec3 v_waterOpen;
// water-uniforms
// water-lighting-functions

void main() {
    WaterLighting illumination = waterLighting();
    // A clean section through the water body: the light it scatters at each depth, dimmed as the daylight is
    // absorbed on its way down, hiding more of what lies behind it the deeper it runs. Waves, foam, glints, rain
    // and the grid belong to the surface. Seen from inside, through the surface or the near section, it is not drawn:
    // the far side of a zig-zag board edge faces the camera too.
    if (!gl_FrontFacing || waterHidden()) discard;
    vec4 field = textureLod(u_waterField, v_waterRest.xy * u_waterFieldMap.xy + u_waterFieldMap.zw, 0.0);
    waterColumn(waterSurfaceCurrent(field), v_waterOpen.z);
    float palette = u_waterMaterial.x;
    vec3 kept = waterTransmission(palette, v_color.g * WATER_DEPTH_RANGE);
    float alpha = 1.0 - (1.0 - WATER_MAX_OPACITY) * max(max(kept.r, kept.g), kept.b);
    vec3 color = waterScatter(palette) * illumination.light * kept * alpha;
    waterOutput(vec4(color, alpha));
}
