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
    // Negative cutoffs identify paint (-1) and its optional world-mapped road fill (-2).
    // Clamp artwork to its texel centres. The material array sampler repeats for the road and glass layers.
    vec2 edge = .5 / vec2(textureSize(sampler2DArray(albedoMap, meshFilter), 0).xy);
    vec2 st = surface.z == -1.0 ? clamp(texCoord, edge, 1.0 - edge) : texCoord;
    vec3 uv = vec3(st, surface.w);
    vec4 base = texture(sampler2DArray(albedoMap, meshFilter), uv) * tint;
    vec2 finish = texture(sampler2DArray(finishMap, meshFilter), uv).rg;
    vec3 V = towardEye(world);
    vec3 face = visibleFace(dFdx(world), dFdy(world), V);
    vec3 N = shadingNormal(normalize(direction), face, V);
    float variance = specularVariance(N);
    float rough = boardRoughness(clamp(finish.g * surface.x, MIN_ROUGHNESS, 1.0), variance);
    // Glass reflects at full strength through a transparent pane. Bare patches of a stencil reflect nothing.
    bool paint = surface.z < 0.0;
    float opacity = surface.z == -2.0 ? 1.0 : base.a;
    vec3 lit = boardSurface(base.rgb * (paint ? 1.0 : opacity), N, face, V, rough, 0.0, finish.r, 0.0);
    outColor = vec4(exposed(lit) * (paint ? opacity : 1.0), opacity);
}
