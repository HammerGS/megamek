#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team.
// SPDX-License-Identifier: GPL-3.0-or-later

// LIGHT_MODEL
#ifdef VK_BOARD
layout(location=0) in vec2 v_uv;
layout(location=1) in float v_fade;
layout(location=2) flat in vec3 v_light;
layout(location=3) flat in vec4 v_sun;
layout(location=4) flat in vec4 v_form;
#else
uniform vec3 u_light; // Linear incident light, before exposure.
uniform sampler2D u_waterDepth;
uniform bool u_checkWater;
in vec2 v_uv;
in float v_fade;
flat in vec4 v_sun;
flat in vec4 v_form;
#endif

float particleDisc(vec2 uv) {
    return 1.0 - smoothstep(0.15, 1.0, dot(uv, uv));
}

// WEATHER_CONDITION

void main() {
#ifndef VK_BOARD
    // OpenGL keeps wave depth separate from opaque scene depth. Vulkan already tests both in hardware.
    if (u_checkWater && gl_FragCoord.z > texelFetch(u_waterDepth, ivec2(gl_FragCoord.xy), 0).r) discard;
#endif
    vec4 particle = particleAppearance(v_uv);
    vec3 color = toLinear(particle.rgb);
#ifdef VK_BOARD
    // Blend linear colors on the sRGB view of the exposed board.
    fragColor = vec4(shoulder(color * v_light), min(1.0, particle.a * v_fade));
#else
    fragColor = vec4(color * u_light, min(1.0, particle.a * v_fade));
#endif
}
