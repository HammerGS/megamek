// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
#ifdef VK_BOARD
layout(binding=0)
#endif
uniform sampler2DArray u_albedo;
#ifdef VK_BOARD
layout(binding=4)
#endif
uniform sampler2DArray u_mask;
#ifndef SHADOW_PASS
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
#ifdef VK_BOARD
layout(binding=1)
#endif
uniform sampler2DArray u_finish;
#ifdef VK_BOARD
layout(binding=2)
#endif
uniform sampler2DArray u_normal;
#ifdef VK_BOARD
layout(binding=3)
#endif
uniform sampler2D u_shadow;
#define specularAntialiasingFlag
MODEL_LIGHTING
#ifdef VK_BOARD
layout(std140, binding=5) uniform Terrain { vec4 u_terrain[64]; };
#else
uniform vec4 u_terrain[64];
#endif

// Mixed terrain only. UVs are metres here, with an independent repeat and mip choice per family.
// The same height-aware weights govern all maps. Fetch finish and normal only for surviving covers.
void ground(float footprint, out vec4 color, out vec3 orm, out vec2 xy) {
    ivec4 slots = ivec4(-1.0 - surface.w, surface.xyz);
    vec4 coverage = tint / max(dot(tint, vec4(1.0)), .00001);
    vec4 samples[4];
    vec4 height = vec4(0.0);
    vec4 levels;
    for (int i = 0; i < 4; i++) {
        if (coverage[i] < .0001) { continue; }
        vec4 entry = u_terrain[slots[i]];
        levels[i] = 0.5 * log2(max(1.0, footprint * entry.y * entry.y));
        samples[i] = textureLod(u_albedo, vec3(texCoord * entry.y, entry.x), levels[i]);
        height[i] = samples[i].a;
    }
    vec4 weights = materialWeights(coverage, height * .45);
    color = vec4(0.0, 0.0, 0.0, 1.0);
    orm = vec3(0.0);
    xy = vec2(0.0);
    for (int i = 0; i < 4; i++) {
        if (weights[i] <= 0.0) { continue; }
        vec4 entry = u_terrain[slots[i]];
        vec3 uv = vec3(texCoord * entry.y, entry.x);
        color.rgb += weights[i] * samples[i].rgb;
        xy += weights[i] * textureLod(u_normal, uv, levels[i]).rg;
        orm += weights[i] * textureLod(u_finish, uv, levels[i]).rgb * vec3(1.0, entry.zw);
    }
}

layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

// Four depth comparisons combined using the subtexel position, including on portability devices.
float visibility(float NoL) {
    vec3 q = lightPosition * 0.5 + 0.5;
#ifdef VK_BOARD
    q.y = 1.0 - q.y;
#endif
    if (any(lessThan(q, vec3(0.0))) || any(greaterThan(q, vec3(1.0)))) { return 1.0; }
    float size = float(textureSize(u_shadow, 0).x);
    float ref = q.z - (0.35 + (1.0 - NoL) * 1.3) / size;
    vec2 p = q.xy * size - 0.5;
    vec2 f = fract(p);
    vec2 uv = (floor(p) + 0.5) / size;
    vec4 depths = vec4(textureLod(u_shadow, uv, 0.0).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(1, 0)).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(0, 1)).r,
                       textureLodOffset(u_shadow, uv, 0.0, ivec2(1, 1)).r);
    vec4 lit = step(vec4(ref), depths);
    return mix(mix(lit.x, lit.y, f.x), mix(lit.z, lit.w, f.x), f.y);
}
#endif
// Alpha lies in a UNORM channel. Avoid driver-dependent filtering precision right at the coverage threshold.
float coverageAt(vec2 uv, int layer, int level) {
    ivec2 size = textureSize(u_albedo, level).xy;
    vec2 p = fract(uv) * vec2(size) - 0.5;
    vec2 f = fract(p);
    ivec2 a = (ivec2(floor(p)) + size) % size;
    ivec2 b = (a + 1) % size;
    float tl = texelFetch(u_albedo, ivec3(a, layer), level).a;
    float tr = texelFetch(u_albedo, ivec3(b.x, a.y, layer), level).a;
    float bl = texelFetch(u_albedo, ivec3(a.x, b.y, layer), level).a;
    float br = texelFetch(u_albedo, ivec3(b, layer), level).a;
    return mix(mix(tl, tr, f.x), mix(bl, br, f.x), f.y);
}
void main() {
    vec3 uv = vec3(texCoord, surface.w);
    // Pick the same footprint for all maps before the cutout branch. Implicit trilinear LOD
    // approximations on different devices otherwise change which leaf texels pass the cutoff.
    vec2 texels = texCoord * vec2(textureSize(u_albedo, 0).xy);
    vec2 dx = dFdx(texels), dy = dFdy(texels);
    float footprint = max(dot(dx, dx), dot(dy, dy));
    float lod = 0.5 * log2(max(1.0, footprint));
    bool mixed = surface.w < 0.0;
    bool coat = surface.z < 0.0;
    vec4 base;
#ifdef SHADOW_PASS
    if (mixed || surface.z == 0.0) { return; }
    if (!coat) { base = textureLod(u_albedo, uv, lod) * tint; }
#else
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec3 orm;
    vec2 xy;
    if (mixed) {
        pixelMetres = sqrt(max(dot(du, du), dot(dv, dv)));
        ground(footprint, base, orm, xy);
    } else {
        base = textureLod(u_albedo, uv, lod) * (coat ? vec4(1.0) : tint);
        xy = textureLod(u_normal, uv, lod).rg;
    }
    vec3 V = normalize(u_eye - world);
    vec3 wx = dFdx(world), wy = dFdy(world);
    vec3 face = visibleFace(wx, wy, V);
    vec3 N = normalize(direction);
    float side = dot(N, face) < 0.0 ? -1.0 : 1.0;
    vec3 tangent, bitangent;
    if (modelFrame(N, wx, wy, du, dv, tangent, bitangent)) {
        xy = xy * 2.0 - 1.0;
        vec3 mapped = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
        N = normalize(mat3(tangent, bitangent, N) * mapped);
    }
    N = shadingNormal(N * side, face, V);
    float variance = normalVariance(dFdx(N), dFdy(N));
#endif
    if (coat) {
        if (any(lessThan(tint.zw, vec2(0.0))) || any(greaterThan(tint.zw, vec2(1.0)))) { discard; }
        if (textureLod(u_mask, vec3(tint.xy, -1.0 - surface.z), 0.0).r < 0.5) { discard; }
    } else if (!mixed && surface.z > 0.0) {
        float alpha = base.a;
        if (abs(alpha - surface.z) < 0.01) {
            int last = int(log2(float(textureSize(u_albedo, 0).x)));
            int level = min(int(lod), last);
            alpha = tint.a * mix(coverageAt(texCoord, int(surface.w), level),
                                 coverageAt(texCoord, int(surface.w), min(level + 1, last)), fract(lod));
        }
        if (alpha < surface.z) { discard; }
    }
#ifndef SHADOW_PASS
    levelDissolve();
    if (!mixed) { orm = textureLod(u_finish, uv, lod).rgb * vec3(1.0, surface.xy); }
    vec3 L = normalize(-u_light[2].xyz);
    float NoL = max(dot(N, L), 0.0);
    float rough = antialiasedRoughness(clamp(orm.g, MIN_ROUGHNESS, 1.0), variance);
    float metal = clamp(orm.b, 0.0, 1.0);
    vec3 f0 = mix(vec3(0.04), base.rgb, metal);
    vec3 diffuse = base.rgb * (1.0 - metal);
    vec3 specular = surfaceReflectance(N, L, V, rough, f0);
    vec3 sun = ((1.0 - f0) * diffuse * NoL + specular) * (vec3(3.5, 3.3, 3.0) / PI);
    vec3 sky = mix(vec3(0.14, 0.11, 0.09), vec3(0.36, 0.46, 0.62), N.z * 0.5 + 0.5);
    vec3 linear = sun * visibility(max(dot(face, L), 0.0)) + (diffuse + f0) * sky * orm.r;
    outColor = vec4(toDisplay(linear / (1.0 + linear)), 1.0);
    outID = objectID;
#endif
}
