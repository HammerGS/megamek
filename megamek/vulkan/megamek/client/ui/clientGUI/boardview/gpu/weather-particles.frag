#version 450
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team.
// SPDX-License-Identifier: GPL-3.0-or-later

// LIGHT_MODEL
layout(location=0) in vec2 v_uv;
layout(location=1) in float v_fade;
layout(location=2) flat in vec3 v_light;
layout(location=3) flat in vec4 v_sun;
layout(location=4) flat in vec4 v_form;

float particleDisc(vec2 uv) {
    return 1.0 - smoothstep(0.15, 1.0, dot(uv, uv));
}

// WEATHER_CONDITION

void main() {
    vec4 particle = particleAppearance(v_uv);
    vec3 color = toLinear(particle.rgb);
    // Blend linear colors on the sRGB view of the exposed board.
    fragColor = vec4(shoulder(color * v_light), min(1.0, particle.a * v_fade));
}
