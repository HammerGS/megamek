#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later

layout(location=0) in vec2 position;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 texCoord;
layout(push_constant) uniform Screen { vec2 scale; };
layout(location=0) out vec4 ink;
layout(location=1) out vec2 uv;

void main() {
    gl_Position = vec4(position * scale + vec2(-1.0, 1.0), 0.0, 1.0);
    // Packed sprite colors reserve the low bit of the alpha byte to avoid floating-point NaNs.
    ink = vec4(tint.rgb, min(tint.a * (255.0 / 254.0), 1.0));
    uv = texCoord;
}
