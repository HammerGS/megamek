// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in uint vertexIndex;
layout(location=12) in vec4 recordData;
layout(location=13) in vec4 extra;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;
layout(std430, set=1, binding=0) readonly buffer Vertices { vec4 vertices[]; };

layout(location=0) noperspective out vec3 barycentric;
layout(location=5) flat out uint objectID;

INSTANCE_PLACE
// IMPOSTOR_POSITION
invariant gl_Position;
void main() {
    // Draw one vertex per index. Shared positions keep the mesh pass's projection and depth,
    // while every triangle has three distinct corners for its screen-space edge distances.
    vec3 position = vertices[vertexIndex * 4u].xyz;
    precise vec3 placed;
    if (recordData.z > 0.5 && !fullPose(recordData)) {
        vec3 point, frame, front;
        placed = impostorPosition(position, position.xy, point, frame, front);
    } else {
        placed = boardPoint(place, turn, extra, recordData, position);
    }
    precise vec4 clip = u_view * vec4(placed, 1.0);
    clip.y = -clip.y;
    gl_Position = clip;
    barycentric = vec3(0.0);
    barycentric[gl_VertexIndex % 3] = 1.0;
    objectID = uint(recordData.y);
}
