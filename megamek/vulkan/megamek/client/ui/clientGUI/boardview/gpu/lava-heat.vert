#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec4 pool;
layout(location=1) in float height;
layout(push_constant) uniform Heat {
    mat4 clip;
    vec4 eyeTime;
    vec4 forwardMetre;
    vec4 air;
    vec4 limits;
};
layout(location=0) out vec3 origin;
layout(location=1) out vec3 direction;
layout(location=2) out vec4 eddies;
layout(location=3) flat out vec4 depth;
layout(location=4) flat out float pixels;

void main() {
    vec3 radius = vec3(pool.ww, height);
    mat4 row = transpose(clip);
    vec4 center = clip * vec4(pool.xyz, 1.0);
    vec2 side = vec2((gl_VertexIndex & 1) * 2 - 1, (gl_VertexIndex & 2) - 1);
    // Bound the ellipsoid along the screen axes, including perspective foreshortening.
    vec2 reach = vec2(length(radius * row[0].xyz), length(radius * row[1].xyz));
    float extent = length(radius * row[3].xyz);
    vec2 edge = center.xy + side * reach;
    vec2 ndc = edge / max(vec2(.0001), center.w - sign(edge * side) * extent);
    ndc = center.w > extent ? clamp(ndc, -1.0, 1.0) : (center.w > -extent ? side : vec2(2.0));
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);

    // Parameterize each view ray by distance from the plane through the plume centre.
    // A flight camera can pass through a plume. Keep the reference plane in front of the eye.
    vec3 forward = forwardMetre.xyz;
    float reference = extent > 0.0 ? max(1.0, center.w) : 1.0;
    vec2 shift = ndc * reference - center.xy;
    vec3 right = row[0].xyz;
    vec3 up = row[1].xyz;
    vec3 delta = right * (shift.x / dot(right, right)) + up * (shift.y / dot(up, up));
    delta += forward * (reference - center.w);
    vec3 plane = pool.xyz + delta;
    vec3 ray = extent > 0.0 ? (plane - eyeTime.xyz) / reference : forward;
    origin = delta / radius;
    direction = ray / radius;
    float dz = dot(row[2].xyz, forward);
    depth = vec4(center.z + (reference - center.w) * dz, reference, dz, dot(row[3].xyz, forward));
    pixels = air.w * forwardMetre.w / reference;

    // Project rising, wind-advected air onto the view. Adjacent pools share the same eddies.
    vec3 metres = plane / forwardMetre.w;
    vec3 drift = vec3(air.xy * 4.0, eyeTime.w * 1.7);
    mat3x2 screen = transpose(mat2x3(normalize(right), normalize(up)));
    eddies.xy = (screen * (metres - drift)) * vec2(2.1, 1.25);
    eddies.zw = (screen * (metres - drift * 1.34)) * vec2(5.4, 3.1);
    // Small lateral changes remain visible even looking straight down in calm air.
    eddies.zw = mat2(.8, -.6, .6, .8) * eddies.zw + eyeTime.w * vec2(1.2, -.83);
}
