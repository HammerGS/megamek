// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in vec3 color;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

void main() {
    outColor = vec4(color, 1.0);
    outID = 0u;
}
