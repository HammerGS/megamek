// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in vec4 rect;
layout(location=1) in vec4 bounds;
layout(location=2) in uint argb;
layout(location=3) in float elevation;
layout(location=4) in int key;
layout(location=5) in float clearance;
layout(push_constant) uniform View { mat4 projection; };
layout(std430, set=1, binding=0) readonly buffer History { vec4 board; vec4 thresholds; vec2 cells[]; };
layout(location=0) out vec2 uv;
layout(location=1) flat out vec4 ink;
layout(location=2) flat out float dark;
layout(location=3) out vec3 clip;
layout(location=4) out vec2 world;
layout(location=5) flat out vec2 surface;
// COLOR_SPACE

void main() {
    vec2 corner = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1);
    vec2 point = rect.xy + corner * rect.zw;
    uv = mix(bounds.xy, bounds.zw, corner);
    gl_Position = projection * vec4(point, elevation, 1.0);
    clip = gl_Position.xyw;
    world = point * vec2(1.0, -1.0);
    surface = vec2(elevation - thresholds.w, clearance);
    vec4 tint = unpackUnorm4x8(argb).bgra;
    if (key != 0) {
        float value = clamp(cells[abs(key) - 1].y, 0.0, 1.0);
        tint.rgb = vec3(key > 0 ? value : 1.0 - value);
    }
    ink = vec4(toLinear(tint.rgb) * tint.a, tint.a);
    dark = 1.0 - max(max(tint.r, tint.g), tint.b);
}
