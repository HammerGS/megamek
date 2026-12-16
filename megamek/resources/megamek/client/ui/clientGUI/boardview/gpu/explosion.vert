#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(push_constant) uniform View { mat4 u_projView; };
layout(location=0) in vec4 instanceData[8];
layout(location=0) flat out vec4 volume[8];
#define u_centerRadius instanceData[0]
#define u_axis instanceData[2]
#define u_wind instanceData[5].xyz
#define u_stretch instanceData[5].w
#else
in vec3 a_position;
uniform mat4 u_projView;
uniform vec4 u_centerRadius;
uniform vec3 u_wind;
uniform float u_stretch;
// Unit direction of a thrown spike in XYZ and how far the volume is drawn out along it in W (0 keeps it round).
uniform vec4 u_axis;
#endif
void main() {
#ifdef VK_BOARD
    // Outward-wound cube strip. Render its back faces even when the camera is inside.
    const int strip[14] = int[14](0, 2, 1, 3, 7, 2, 6, 0, 4, 1, 5, 7, 4, 6);
    int corner = strip[gl_VertexIndex];
    vec3 a_position = vec3(ivec3(corner, corner >> 1, corner >> 2) & 1) * 2.0 - 1.0;
    volume = instanceData;
#endif
    // A reusable unit cube provides coverage; the ray-marched density defines the visible shape.
    vec3 local = a_position * u_centerRadius.w;
    local += u_axis.xyz * dot(local, u_axis.xyz) * u_axis.w;
    local.xy += u_wind.xy * dot(local.xy, u_wind.xy) * u_stretch;
    vec3 world = u_centerRadius.xyz + local;
    gl_Position = u_projView * vec4(world, 1.0);
    // Keep coverage when the camera's far plane cuts the cube. The fragment shader clips the actual ray.
#ifdef VK_BOARD
    gl_Position.y = -gl_Position.y;
    gl_Position.z = max(gl_Position.z, 0.0);
#else
    gl_Position.z = min(gl_Position.z, gl_Position.w);
#endif
}
