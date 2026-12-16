// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=12) in vec4 recordData;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec4 tint;
layout(location=4) flat out float mode;
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;
INSTANCE_PLACE

// Match the supporting mesh exactly, including the order of the clip operations on the depth-equal coats.
invariant gl_Position;
void main() {
    precise vec3 placed = placePoint(place, turn, position);
    vec4 p = vec4(placed, 1.0);
    world = placed;
    direction = normal;
    // Coats reuse the terrain vertices. Their heights above water follow the actual bank,
    // including parts of a lakebed extending under a neighbouring frozen land hex.
    bool bank = material.w < 0.0 && material.x < 0.0 && material.z < 0.0 && material.z > -3.0;
    texCoord = recordData.w > 0.0 ? vec2(bank ? material.y : 1.0, float(bank)) : uv;
    tint = color;
    mode = recordData.w > 0.0 ? recordData.w : material.x;
    objectID = uint(recordData.y);
    lightPosition = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    precise vec4 clip = u_view * p;
    clip.y = -clip.y;
    gl_Position = clip;
}
