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
layout(binding=18) uniform sampler edgeFilter;
layout(location=0) out vec4 outColor;

#define specularAntialiasingFlag
MODEL_LIGHTING

void main() {
    // Negative cutoffs identify paint (-1) and its optional world-mapped road fill (-2).
    bool clampLayer = fract(surface.w) >= .5;
    bool edge = clampLayer || surface.z == -1.0;
    vec3 uv = vec3(texCoord, surface.w - (clampLayer ? .5 : 0.0));
    vec4 base;
    vec2 finish;
    if (surface.y == 1.75) {
        // The whole current or fall wraps within one padded atlas frame, never into the next one.
        float span = tint.z - 6.0 / float(textureSize(sampler2DArray(albedoMap, meshFilter), 0).x);
        uv.xy = tint.xy + (fract(texCoord) - .5) * span;
        base = textureGrad(sampler2DArray(albedoMap, meshFilter), uv, dFdx(texCoord) * span, dFdy(texCoord) * span);
        base.a = tint.a;
        finish = vec2(1.0);
    } else {
        base = edge ? texture(sampler2DArray(albedoMap, edgeFilter), uv)
                    : texture(sampler2DArray(albedoMap, meshFilter), uv);
        base *= tint;
        finish = edge ? texture(sampler2DArray(finishMap, edgeFilter), uv).rg
                      : texture(sampler2DArray(finishMap, meshFilter), uv).rg;
    }
    vec3 V = towardEye(world);
    vec3 face = visibleFace(dFdx(world), dFdy(world), V);
    vec3 N = shadingNormal(normalize(direction), face, V);
    float variance = specularVariance(N);
    float rough = boardRoughness(clamp(finish.g * surface.x, MIN_ROUGHNESS, 1.0), variance);
    // Glass reflects at full strength through a transparent pane. Bare patches of a stencil reflect nothing.
    bool paint = surface.z < 0.0 || surface.y > 1.0;
    float opacity = surface.z == -2.0 ? 1.0 : base.a;
    vec3 lit = boardSurface(base.rgb * (paint ? 1.0 : opacity), N, face, V, rough, 0.0, finish.r, 0.0);
    outColor = vec4(exposed(lit) * (paint ? opacity : 1.0), opacity);
}
