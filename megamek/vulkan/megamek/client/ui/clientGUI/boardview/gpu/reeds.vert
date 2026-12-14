// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=12) in uint owner;
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 v_coverData;
layout(location=3) out vec2 texCoord;
layout(location=4) flat out vec2 v_coverFade;
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;

#define u_projViewTrans u_view
#define u_biomeLod u_groundMap.x
#define u_levelHeight u_boardScale.y
#define u_metre u_boardScale.z
#define u_worldMetre u_boardScale.z
vec2 v_coverRoot;

// REED_PLANTS

void main() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    vec4 color;
    if (!biomePlant(position, normal, vec4(1.0), world, direction, color)) { return; }
    texCoord = uv;
    objectID = owner;
    vec4 p = vec4(world, 1.0);
    lightPosition = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    gl_Position = u_view * p;
    gl_Position.y = -gl_Position.y;
}
