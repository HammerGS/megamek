#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(push_constant) uniform View { mat4 u_projView; };
layout(location=0) in vec4 instanceData[7];
layout(location=0) flat out vec4 volume[7];
void main() {
    // Outward-wound strip, with the source on the lower face and the wind-sheared top at z = 1.
    const int strip[14] = int[14](0, 2, 1, 3, 7, 2, 6, 0, 4, 1, 5, 7, 4, 6);
    int corner = strip[gl_VertexIndex];
    vec3 a_position = vec3(ivec3(corner, corner >> 1, corner >> 2) & 1);
    a_position.xy = a_position.xy * 2.0 - 1.0;
    vec4 a_origin = instanceData[0], a_shape = instanceData[1];
    vec2 u_wind = instanceData[2].xy;
    vec2 u_drift = instanceData[4].zw;
    float u_spread = instanceData[2].z;
    volume = instanceData;
    // The straight proxy follows the top. The plume deviates by (wind - drift) * z * (1 - z)
    // times its height, greatest halfway up, including during a reversal.
    vec2 radius = vec2(a_origin.w * (1.0 + u_spread * a_position.z))
          + abs(u_wind - u_drift) * a_shape.x * 0.25;
    vec3 p = vec3(a_position.xy * radius, a_position.z * a_shape.x);
    p.xy += u_drift * p.z;
    gl_Position = u_projView * vec4(a_origin.xyz + p, 1.0);
    gl_Position.y = -gl_Position.y;
    gl_Position.z = max(gl_Position.z, 0.0);
}
