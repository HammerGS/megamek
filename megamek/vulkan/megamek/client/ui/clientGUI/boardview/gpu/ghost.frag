// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in vec4 color;
layout(location=0) out vec4 outColor;
void main() {
    if (!gl_FrontFacing) { discard; }
    outColor = color;
}
