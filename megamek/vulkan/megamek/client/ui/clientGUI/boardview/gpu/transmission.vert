// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;
layout(location=0) out vec3 crystalLocal;
layout(location=1) out vec3 lightClip;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec3 tint;
layout(location=4) flat out vec4 surface;
layout(location=5) flat out vec4 crystalFrame;
layout(location=6) out float incidence;

void main() {
    vec4 p = vec4(placePoint(place, turn, position), 1.0);
    lightClip = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    gl_Position = vec4(lightClip.x, -lightClip.y, .5 * lightClip.z + .5, 1.0);
    crystalLocal = position;
    crystalFrame = vec4(turn.xy, place.w, turn.z);
    surface = material;
    texCoord = uv;
    tint = color.rgb;
    // A mirror reverses the winding. Use the transformed outward normal to count only the sun entry.
    incidence = dot(placeTurn(turn, normal / placeScale(place, turn)), -u_light[2].xyz);
}
