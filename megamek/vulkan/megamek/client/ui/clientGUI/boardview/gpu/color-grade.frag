// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
layout(binding=2) uniform sampler2D u_color;
layout(push_constant) uniform ColorGrade {
    vec3 u_whiteBalanceShift;
    float u_vignette;
    vec2 u_colorAdjust;
};
layout(location=0) out vec4 outColor;

// ATMOSPHERE_GRADE

void main() {
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    // Vulkan surfaces already applied the shoulder. Recover exposed light for the shared scene grade.
    vec3 display = displayScene(inverseShoulder(toLinear(scene.rgb)));
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    display *= vignetteGain((uv - 0.5) * 2.0, u_vignette);
    // The destination is the sRGB view of the scene attachment.
    outColor = vec4(toLinear(display), scene.a);
}
