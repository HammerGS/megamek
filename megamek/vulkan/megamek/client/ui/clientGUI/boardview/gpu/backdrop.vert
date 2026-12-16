// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(push_constant) uniform Palette {
    vec3 sky;
    float exposure;
    vec3 horizon;
    float rows;
};
layout(location=0) out vec3 color;

void main() {
    float height = float(gl_VertexIndex >> 1) / rows;
    float x = float(gl_VertexIndex & 1) * 2.0 - 1.0;
    gl_Position = vec4(x, 1.0 - 2.0 * height, 0.0, 1.0);
    color = backdropColor(backdropGradient(horizon, sky, height), exposure);
}
