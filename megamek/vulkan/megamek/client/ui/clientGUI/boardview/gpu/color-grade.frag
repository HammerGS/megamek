// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(input_attachment_index=0, binding=1) uniform subpassInput u_depth;
layout(binding=2) uniform sampler2D u_color;
#ifdef HEAT_GLOW
layout(binding=4) uniform sampler2D u_heatGlow;
#endif
layout(push_constant) uniform ColorGrade {
    vec3 u_whiteBalanceShift;
    float u_vignette;
    vec2 u_colorAdjust;
    float u_nightVision;
    vec4 u_flash;
    vec3 u_flashCentre;
#ifdef HEAT_GLOW
    float u_heatGlowStrength;
#endif
};
layout(location=0) out vec4 outColor;

// ATMOSPHERE_GRADE

void main() {
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    // Vulkan surfaces already applied the shoulder. Recover exposed light for the shared scene grade.
    vec3 linear = inverseShoulder(toLinear(scene.rgb));
    // Reversed depth clears to zero. The sky already carries the time-of-day palette.
    bool onBoard = subpassLoad(u_depth).r > 0.0;
    if (u_nightVision > 0.0 && onBoard) linear = nightVision(linear, u_nightVision);
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
#ifdef HEAT_GLOW
    // A pool can reach a cut edge. Its heat falls on the scene, leaving the empty backdrop alone.
    linear += texture(u_heatGlow, uv).rgb * (onBoard ? u_heatGlowStrength * scene.a : 0.0);
#endif
    if (u_flash.r > 0.0) linear += flashGlare(vec2(uv.x, 1.0 - uv.y), u_flash, u_flashCentre);
    vec3 display = displayScene(linear);
    display *= vignetteGain((uv - 0.5) * 2.0, u_vignette);
    // The destination is the sRGB view of the scene attachment.
    outColor = vec4(toLinear(display), scene.a);
}
