// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) flat in vec3 pigment;
layout(location=4) in vec3 relative;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=7) flat in vec3 token;
layout(binding=10) uniform sampler2DArray u_artwork;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
// UNIT_LIGHTING

void main() {
    // The extruded contour already defines coverage. Only the cap samples the artwork.
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec3 dx = dFdx(world), dy = dFdy(world);
    float mode = token.y;
    vec3 linear;
    if (mode == 2.0) {
        float facing = abs(dot(normalize(direction), normalize(u_eye - world)));
        linear = thermalColor(token.z, relative, facing);
    } else {
        linear = pigment;
        if (token.x >= 0.0 && mode != 3.0) {
            linear *= textureGrad(u_artwork, vec3(texCoord, token.x), du, dv).rgb;
        }
        // Tactical icons and sensor glyphs keep their authored colors.
        if (mode == 0.0) {
            vec3 V = normalize(u_eye - world);
            vec3 face = visibleFace(dx, dy, V);
            vec3 N = normalize(direction);
            N = shadingNormal(dot(N, face) < 0.0 ? -N : N, face, V);
            vec3 L = normalize(-u_light[2].xyz);
            vec3 f0 = vec3(0.04);
            vec3 specular = surfaceReflectance(N, L, V, 0.85, f0);
            vec3 sun = ((1.0 - f0) * linear * max(dot(N, L), 0.0) + specular) * (vec3(3.5, 3.3, 3.0) / PI);
            vec3 sky = mix(vec3(0.14, 0.11, 0.09), vec3(0.36, 0.46, 0.62), N.z * 0.5 + 0.5);
            linear = sun * visibility(max(dot(face, L), 0.0)) + (linear + f0) * sky;
            linear /= 1.0 + linear;
        }
    }
    outColor = vec4(toDisplay(linear), 1.0);
    outID = objectID;
}
