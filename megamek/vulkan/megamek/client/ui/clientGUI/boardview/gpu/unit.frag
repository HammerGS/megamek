// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec3 pigment;
layout(location=4) in vec3 relative;
#ifdef CASUALTY_PASS
layout(location=5) flat in float opacity;
#else
layout(location=5) flat in uint objectID;
layout(location=12) flat in vec4 transition;
layout(location=1) out uint outID;
#endif
layout(location=6) in vec3 lightPosition;
layout(location=7) flat in vec3 token;
layout(location=8) flat in ivec2 layers;
layout(location=9) in vec3 damage;
layout(location=10) flat in vec3 paint;
layout(location=11) in vec3 stripe;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=1) uniform texture2DArray finishMap;
layout(binding=2) uniform texture2DArray metalMap;
layout(binding=15) uniform sampler meshFilter;
#define u_albedo sampler2DArray(albedoMap, meshFilter)
layout(binding=12) uniform sampler2DArray u_artwork;
layout(location=0) out vec4 outColor;
#define specularAntialiasingFlag
// UNIT_LIGHTING

void main() {
#ifdef CASUALTY_PASS
    if (!gl_FrontFacing) { discard; }
#endif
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
            if (stripe.z >= 0.0) {
                vec4 mark = mirroredArtwork(clamp(stripe.xy, 0.0, 1.0), stripe.z);
                linear = mix(linear, mark.rgb, mark.a);
            }
            if (layers.y > 0) {
                vec4 overlay = mirroredArtwork(damageUV(damage.xy), float(textureSize(u_paint, 0).z - layers.y));
                linear = mix(linear, overlay.rgb, overlay.a * damage.z);
            }
            linear = materialReflectance(linear);
            finish.x = boardRoughness(clamp(finish.x, MIN_ROUGHNESS, 1.0), specularVariance(N));
            N = shadingNormal(N, face, V);
            vec3 emission = mode == -2.0 ? paint : vec3(0.0);
            linear = exposed(boardSurface(linear, N, face, V, finish.x, finish.y, occlusion, 0.0) + emission);
        }
    }
#ifdef CASUALTY_PASS
    // The fragment pass blends into the sRGB view in linear light and never writes a picking ID.
    outColor = vec4(linear * opacity, opacity);
#else
    if (transition.x > 0.0) {
        float height = (world.z - transition.y) / transition.z;
        vec3 cell = floor(world / max(0.001, transition.z / 28.0));
        float noise = fract(sin(dot(cell, vec3(12.9898, 78.233, 37.719))) * 43758.5453) - 0.5;
        float past = (1.0 - transition.x) * 1.25 - 0.1 - height + noise * 0.12;
        if (past < 0.0) { discard; }
        linear = mix(linear, vec3(0.45, 1.6, 1.9), 1.0 - smoothstep(0.0, 0.09, past));
    }
    if (transition.w > 0.0) {
        // Screen-door fade also releases depth and picking at the uncovered samples.
        float threshold = fract(52.982 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
        if (threshold < transition.w) { discard; }
    }
    outColor = vec4(toDisplay(linear), 1.0);
    outID = objectID;
#endif
}
