// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec4 launch;
layout(location=1) in vec3 a_normal;
layout(location=2) in vec4 a_color;
layout(location=3) in vec2 landing;
layout(location=0) out vec3 world;
layout(location=1) out vec2 v_diffuseUV;
layout(location=2) flat out vec4 v_color;
layout(location=3) flat out float palette;
layout(location=4) flat out float against;
layout(location=6) out vec3 lightPosition;

#define waterSprayFlag
#define u_fallTime u_levelClock
#define u_metre u_boardScale.z
#define u_levelHeight u_boardScale.y
#define u_gravity u_eye.x
vec3 u_cameraDirection;
vec3 u_cameraUp;

// SPRAY_MOTION

void main() {
    // The first two projection rows span the image plane under either projection.
    vec3 right = vec3(u_view[0].x, u_view[1].x, u_view[2].x);
    u_cameraUp = normalize(vec3(u_view[0].y, u_view[1].y, u_view[2].y));
    u_cameraDirection = normalize(cross(u_cameraUp, right));
    against = max(dot(u_cameraDirection, normalize(u_light[2].xyz)), 0.0);
    palette = launch.w;
    v_diffuseUV = vec2(gl_VertexIndex < 2 ? 1.0 : 0.0, (gl_VertexIndex & 1) == 0 ? 0.0 : 1.0);
    vec4 pos = vec4(launch.xyz, 1.0);
    waterSpray(pos);
    world = pos.xyz;
    lightPosition = vec3(dot(u_light[0], pos), dot(u_light[1], pos), dot(u_light[2], pos));
    gl_Position = u_view * pos;
    gl_Position.y = -gl_Position.y;
}
