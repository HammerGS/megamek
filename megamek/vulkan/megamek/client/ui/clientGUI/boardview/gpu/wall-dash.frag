// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in float along;
layout(location=1) flat in int style;
layout(location=0) out vec4 outColor;
layout(std430, set=0, binding=0) readonly buffer Styles { uint data[]; };
// COLOR_SPACE

// Integrate the dash over a pixel so a distant outline converges to its mean coverage.
float coverage(float x, float dash, float period) {
    return floor(x / period) * dash + min(mod(x, period), dash);
}

void main() {
    int at = style * 3;
    vec4 ink = unpackUnorm4x8(data[at]).bgra;
    float dash = uintBitsToFloat(data[at + 1]);
    float period = uintBitsToFloat(data[at + 2]);
    float width = max(fwidth(along), .001);
    float alpha = ink.a * clamp((coverage(along + width * .5, dash, period)
          - coverage(along - width * .5, dash, period)) / width, 0.0, 1.0);
    outColor = vec4(toLinear(ink.rgb) * alpha, alpha);
}
