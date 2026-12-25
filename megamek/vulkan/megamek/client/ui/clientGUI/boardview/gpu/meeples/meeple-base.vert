// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#include "color-space.glsl"
#include "light-model.glsl"
#include "tone-curve.glsl"

layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in float part;
layout(location=0) out vec3 ink;
uniform mat4 u_view;
uniform mat4 u_model;
uniform vec3 u_ground;
uniform vec3 u_rim;
uniform vec3 u_side;
uniform float u_lit;
uniform vec3 u_sun;
uniform vec3 u_direct;
uniform vec3 u_ambient;
uniform float u_exposure;

void main() {
    ink = part < 0.5 ? u_ground : part < 1.5 ? u_rim : u_side;
    if (u_lit > 0.5) {
        vec3 n = normalize(mat3(u_model) * normal);
        vec3 sky = hemisphere(u_ambient, u_direct * max(-u_sun.z, 0.0), GROUND_ALBEDO, n.z);
        vec3 light = sky + u_direct * max(0.0, dot(n, -u_sun));
        ink *= light;
    }
    // The supplied base colours are linear, including the force table's unlit materials.
    ink = toDisplay(shoulder(ink * u_exposure));
    gl_Position = u_view * (u_model * vec4(position, 1.0));
    gl_Position.y = -gl_Position.y;
    gl_Position.z = 0.5 * (gl_Position.w - gl_Position.z);
}
