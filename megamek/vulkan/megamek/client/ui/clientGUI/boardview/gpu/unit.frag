// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec3 pigment;
layout(location=4) in vec3 relative;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=7) flat in vec3 token;
layout(binding=12) uniform sampler2DArray u_artwork;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
// UNIT_LIGHTING

void main() {
    // The extruded contour already defines coverage. Only the cap samples the artwork.
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec3 dx = dFdx(world), dy = dFdy(world);
    float mode = token.y;
    vec3 V = towardEye(world);
    vec3 linear;
    if (mode == 2.0) {
        float facing = abs(dot(normalize(direction), V));
        linear = thermalColor(token.z, relative, facing);
    } else {
        linear = pigment;
        if (token.x >= 0.0 && mode != 3.0) {
            linear *= textureGrad(u_artwork, vec3(texCoord, token.x), du, dv).rgb;
        }
        // Tactical icons and sensor glyphs keep their authored colors.
        if (mode == 0.0) {
            vec3 face = visibleFace(dx, dy, V);
            vec3 N = normalize(direction);
            N = shadingNormal(dot(N, face) < 0.0 ? -N : N, face, V);
            // Opaque rigs store their material factors in the unused artwork UV pair.
            vec2 finish = token.x < -1.0 ? texCoord : vec2(0.85, 0.0);
            linear = exposed(boardSurface(linear, N, face, V, finish.x, finish.y, 1.0, 0.0));
        }
    }
    outColor = vec4(toDisplay(linear), 1.0);
    outID = objectID;
}
