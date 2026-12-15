// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec3 pigment;
layout(location=4) in vec3 relative;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=7) flat in vec3 token;
layout(location=8) flat in ivec2 layers;
layout(location=9) in vec3 damage;
layout(location=10) flat in vec3 paint;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=1) uniform texture2DArray finishMap;
layout(binding=2) uniform texture2DArray metalMap;
layout(binding=15) uniform sampler meshFilter;
#define u_albedo sampler2DArray(albedoMap, meshFilter)
layout(std430, binding=14) readonly buffer UnitMaterials { vec4 u_unitMaterials[]; };
layout(binding=12) uniform sampler2DArray u_artwork;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
// UNIT_LIGHTING

// Explicit gradients keep mip selection stable across mirrored tile boundaries.
vec4 mirroredArtwork(vec2 uv, float layer) {
    vec2 du = dFdx(uv), dv = dFdy(uv);
    vec2 mirrored = 1.0 - abs(mod(uv, 2.0) - 1.0);
    vec2 edge = min(vec2(0.5), 0.5 * max(1.0 / vec2(textureSize(u_artwork, 0).xy), max(abs(du), abs(dv))));
    return textureGrad(u_artwork, vec3(clamp(mirrored, edge, 1.0 - edge), layer), du, dv);
}

void main() {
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
        if (mode == -1.0) {
            linear *= token.x < -2.0 ? mirroredArtwork(relative.xy, -3.0 - token.x).rgb : paint;
        } else if (token.x >= 0.0 && mode != 3.0) {
            linear *= textureGrad(u_artwork, vec3(texCoord, token.x), du, dv).rgb;
        }
        // Tactical icons and sensor glyphs keep their authored colors.
        if (mode <= 0.0) {
            vec3 face = visibleFace(dx, dy, V);
            vec3 N = normalize(direction);
            if (dot(N, face) < 0.0) { N = -N; }
            vec2 finish = token.x < -1.0 ? texCoord : vec2(0.85, 0.0);
            float occlusion = 1.0;
            if (layers.x >= 0) {
                int slot = layers.x;
                vec4 surface = u_unitMaterials[slot];
                vec3 at = vec3(texCoord, surface.x);
                vec3 tangent, bitangent;
                bool mapped = u_normalMaps > .5 && modelFrame(N, dx, dy, du, dv, tangent, bitangent);
                if (mapped && u_parallax > .5) {
                    at.xy += modelParallax(at, u_unitMaterials[slot + 1], V, tangent, bitangent, N, du, dv);
                }
                vec3 base = textureGrad(u_albedo, at, du, dv).rgb;
                vec4 maps = textureGrad(sampler2DArray(finishMap, meshFilter), at, du, dv);
                float metal = surface.w;
                if (metal >= 2.0) {
                    metal = textureGrad(sampler2DArray(metalMap, meshFilter), vec3(at.xy, metal - 2.0), du, dv).r;
                }
                finish = surface.yz * vec2(maps.g, metal);
                if (mode == -1.0) {
                    vec3 mean = textureLod(u_albedo, vec3(.5, .5, at.z), 16.0).rgb;
                    linear = paintedPlate(linear, base, mean, pigment, finish.y);
                } else if (layers.y != 1) {
                    linear *= base;
                }
                occlusion = maps.r;
                if (mapped) {
                    vec2 xy = maps.ba * 2.0 - 1.0;
                    vec3 detail = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
                    N = normalize(mat3(tangent, bitangent, N) * detail);
                }
            }
            if (layers.y > 0) {
                vec4 overlay = mirroredArtwork(damageUV(damage.xy), float(textureSize(u_artwork, 0).z - layers.y));
                if (layers.y == 1 || damage.z > .5) { linear = mix(linear, overlay.rgb, overlay.a); }
            }
            N = shadingNormal(N, face, V);
            vec3 emission = mode == -2.0 ? paint : vec3(0.0);
            linear = exposed(boardSurface(linear, N, face, V, finish.x, finish.y, occlusion, 0.0) + emission);
        }
    }
    outColor = vec4(toDisplay(linear), 1.0);
    outID = objectID;
}
