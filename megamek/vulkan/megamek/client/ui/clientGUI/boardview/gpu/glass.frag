// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
layout(location=6) in vec3 lightPosition;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=1) uniform texture2DArray finishMap;
layout(binding=15) uniform sampler meshFilter;
layout(location=0) out vec4 outColor;

#define specularAntialiasingFlag
MODEL_LIGHTING

void main() {
    vec3 uv = vec3(texCoord, surface.w);
    vec4 base = texture(sampler2DArray(albedoMap, meshFilter), uv) * tint;
    vec2 finish = texture(sampler2DArray(finishMap, meshFilter), uv).rg;
    vec3 V = towardEye(world);
    vec3 face = visibleFace(dFdx(world), dFdy(world), V);
    vec3 N = shadingNormal(normalize(direction), face, V);
    float variance = normalVariance(dFdx(N), dFdy(N));
    float rough = antialiasedRoughness(clamp(finish.g * surface.x, MIN_ROUGHNESS, 1.0), variance);
    // Premultiply the pigment alone. The outside surface still reflects the sun and sky at full strength.
    vec3 lit = boardSurface(base.rgb * base.a, N, face, V, rough, 0.0, finish.r, 0.0);
    outColor = vec4(exposed(lit), base.a);
}
