// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 ink;
layout(location=0) out vec4 outColor;
uniform float u_opacity;

void main() {
    if (u_opacity < 1.0) {
        float threshold = fract(52.982 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
        if (threshold >= u_opacity) { discard; }
    }
    outColor = vec4(ink, 1.0);
}
