// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

// LIGHT_MODEL
layout(set=0, binding=0) uniform sampler2D image;
layout(location=0) in vec2 coords;
layout(location=1) in vec4 tint;
layout(location=0) out vec4 color;

void main() {
    vec4 ink = texture(image, coords);
    float alpha = ink.a * tint.a;
    color = vec4(mix(toLinear(ink.rgb), tint.rgb, 0.48) * alpha, alpha);
}
