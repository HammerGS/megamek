// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
invariant gl_Position;
layout(location=0) in vec3 position;
#ifndef CAMERA_DEPTH
layout(location=1) in vec3 normal;
#endif
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=12) in vec4 recordData;
#ifdef VK_BOARD
layout(location=13) in vec4 crownWavesData;
#endif
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;

layout(location=0) out vec3 world;
layout(location=1) flat out vec3 direction;
layout(location=2) out vec3 v_impostorPoint;
layout(location=3) flat out vec4 tint;
layout(location=4) flat out vec4 surface;
layout(location=5) flat out uint objectID;
layout(location=6) flat out vec3 v_impostorFrame;
layout(location=7) flat out float v_levelDissolve;
layout(location=8) flat out vec4 v_impostorTree;

INSTANCE_PLACE
// IMPOSTOR_POSITION

void main() {
    // The stored UVs cover column zero of the top view.
    vec2 topCorner = (vec2(uv.x, 1.0 - uv.y) * vec2(IMPOSTOR_AZIMUTHS, IMPOSTOR_ROWS) * 2.0 - 1.0) * abs(position.x);
    vec3 front;
    world = impostorPosition(position, topCorner, v_impostorPoint, v_impostorFrame, front);
#ifdef VK_BOARD
    // Translate the entire distant crown and its depth bound together, keeping the baked frame intact.
    if (recordData.x > .5) {
        float height = max(position.z * turn.z, 0.0);
        vec4 waves = crownWavesData;
        vec2 lean = vec2(recordData.x - 1.0, recordData.w);
        mat3 rotation;
        bool tipped = recordData.x >= 2.0;
        if (tipped) { rotation = crownRotation(recordData, waves, lean); }
        vec2 offset = lean * (height * trunkBend(height * waves.w));
        world.xy += offset;
        front.xy += offset;
        if (tipped) {
            vec3 center = vec3(offset, height);
            world = place.xyz + rotation * (world - place.xyz);
            front += rotation * center - center;
        }
    }
#endif
    v_impostorTree = vec4(turn.xy, place.w, turn.z);
    v_levelDissolve = turn.w;
#ifndef CAMERA_DEPTH
    direction = placeTurn(turn, normal / placeScale(place, turn));
#endif
    tint = color;
    surface = material;
    objectID = uint(recordData.y);

    // Rasterize at the front of the scaled sphere. A texel writes its own depth behind this plane.
    vec4 clip = u_view * vec4(world, 1.0);
    vec4 bound = u_view * vec4(front, 1.0);
    float depth = bound.w > 0.0 ? min(1.0, bound.z / bound.w) : 1.0;
    gl_Position = vec4(clip.x, -clip.y, depth * clip.w, clip.w);
}
