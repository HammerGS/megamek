// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(push_constant) uniform Preview {
    mat4 mvp;
    vec4 x, y, z;
    vec4 tint;
};
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=0) out vec4 color;
void main() {
    gl_Position = mvp * vec4(position, 1.0);
    gl_Position.y = -gl_Position.y;
    // Match the overhead and ambient lights of the board's deployment preview. The axis tails hold its glow.
    vec3 n = normalize(mat3(cross(y.xyz, z.xyz), cross(z.xyz, x.xyz), cross(x.xyz, y.xyz)) * normal);
    float diffuse = .6 + .5 * max(0.0, dot(n, normalize(vec3(.4, -.3, 1.0))));
    color = vec4((tint.rgb * diffuse + vec3(x.w, y.w, z.w)) * tint.a, tint.a);
}
