// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(early_fragment_tests) in;
layout(location=0) in vec3 ray;
layout(location=1) flat in float time;
layout(location=2) flat in vec4 u_spaceLight;
layout(location=3) flat in vec3 u_spaceLightColor;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

const float PI = 3.141592653589793;
const float u_windowPixels = 1.0;
// SPACE_SKY

void main() {
    vec3 direction = normalize(ray);
    vec3 source = spaceLight(direction);
    vec3 sky = spaceSky(spaceTurn(direction, time), true);
    outColor = vec4(backdropColor(sky + source, 1.0), 1.0);
    outID = 0u;
}
