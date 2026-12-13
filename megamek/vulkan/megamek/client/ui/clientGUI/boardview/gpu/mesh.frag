// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef IMPOSTOR_PASS
layout(location=3) flat in vec4 tint;
layout(location=1) flat in vec3 direction;
layout(depth_less) out float gl_FragDepth;
vec3 lightPosition;
#else
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
#endif
layout(location=4) flat in vec4 surface;
#ifdef IMPOSTOR_PASS
layout(binding=8)
#elif defined(VK_BOARD)
layout(binding=0)
#endif
uniform sampler2DArray u_albedo;
#ifndef IMPOSTOR_PASS
#ifdef VK_BOARD
layout(binding=4)
#endif
uniform sampler2DArray u_mask;
#endif
#ifndef SHADOW_PASS
layout(location=0) in vec3 world;
layout(location=5) flat in uint objectID;
#ifndef IMPOSTOR_PASS
layout(location=1) in vec3 direction;
layout(location=6) in vec3 lightPosition;
#endif
#ifdef IMPOSTOR_PASS
layout(binding=9)
#elif defined(VK_BOARD)
layout(binding=1)
#endif
uniform sampler2DArray u_finish;
#define specularAntialiasingFlag
MODEL_LIGHTING
#ifndef IMPOSTOR_PASS
#ifdef VK_BOARD
layout(binding=2)
#endif
uniform sampler2DArray u_metal;

// VulkanTextures keeps the array layer in the integer part. Its exact fraction selects zero, one, or
// the compact metal map. The fraction is below 0.5, so all filtered array reads use the original layer.
vec3 materialAt(vec3 uv, float lod, out vec2 normal) {
    vec4 data = textureLod(u_finish, uv, lod);
    normal = data.ba;
    float metal = fract(uv.z) * 4096.0;
    if (metal >= 2.0) { metal = textureLod(u_metal, vec3(uv.xy, metal - 2.0), lod).r; }
    return vec3(data.rg, metal);
}
// SOIL_SURFACE

// Mixed terrain only. UVs are metres here, with an independent repeat and mip choice per family.
// The same height-aware weights govern all maps. Fetch finish and normal only for surviving covers.
vec4 ground(float footprint, out vec4 color, out vec3 orm, out vec2 xy) {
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
    color = vec4(0.0, 0.0, 0.0, dot(weights, height));
    orm = vec3(0.0);
    xy = vec2(0.0);
    vec4 turf = vec4(0.0);
    for (int i = 0; i < 4; i++) {
        if (weights[i] <= 0.0) { continue; }
        vec4 entry = u_terrain[slots[i]];
        vec3 uv = vec3(texCoord * entry.y, entry.x);
        vec3 pigment = weights[i] * samples[i].rgb;
#ifdef SOIL_PASS
        if (slots[i] == int(u_coverParams.w)) { turf += vec4(pigment, weights[i]); }
#endif
        color.rgb += pigment;
        vec2 normal;
        orm += weights[i] * materialAt(uv, levels[i], normal) * vec3(1.0, entry.zw);
        xy += weights[i] * normal;
    }
    return turf;
}

#endif
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
#endif
#ifndef IMPOSTOR_PASS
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
#endif
void main() {
#ifdef IMPOSTOR_PASS
    // The selected frame can differ between neighbouring pixels. Its gradients come from the continuous quad.
    vec2 du, dv;
    vec3 frameView;
    vec3 uv = vec3(impostorUV(du, dv, frameView), surface.w);
    vec4 base = textureGrad(u_albedo, uv, du, dv);
    if (base.a <= (surface.z > 0.0 ? surface.z : 0.5)) { discard; }
    levelDissolve();

    // The finish layer stores the original object-space mean normal and signed depth about the sphere centre.
    vec4 shape = textureGrad(u_finish, uv, du, dv);
    vec4 point = vec4(world + impostorOffset(frameView, shape.a), 1.0);
    vec4 clip = u_view * point;
    gl_FragDepth = min(gl_FragCoord.z, clip.z / clip.w);
    lightPosition = vec3(dot(u_light[0], point), dot(u_light[1], point), dot(u_light[2], point));
    vec3 V = towardEye(point.xyz);
    vec3 meanNormal = (shape.xyz * 255.0 - 128.0) / 127.0;
    float coherence = min(1.0, length(meanNormal));
    vec3 N = coherence > 1e-5 ? impostorNormal(meanNormal) : normalize(direction);
    if (dot(N, V) < 0.0) { N = -N; }
    vec3 face = N;
    // The card stores occlusion, solid fraction, leaf roughness and leaf transmission in that order.
    vec3 orm = vec3(tint.r, mix(tint.b, 0.9, tint.g), 0.0);
    float variance = 1.0 - coherence;
#else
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
    vec4 turf = vec4(0.0);
    if (mixed) {
        pixelMetres = sqrt(max(dot(du, du), dot(dv, dv)));
        turf = ground(footprint, base, orm, xy);
    } else {
        base = textureLod(u_albedo, uv, lod) * (coat ? vec4(1.0) : tint);
        orm = materialAt(uv, lod, xy) * vec3(1.0, surface.xy);
    }
    vec3 V = towardEye(world);
    vec3 wx = dFdx(world), wy = dFdy(world);
    vec3 face = visibleFace(wx, wy, V);
    vec3 slopeNormal = normalize(direction);
    vec3 N = slopeNormal;
    float side = dot(N, face) < 0.0 ? -1.0 : 1.0;
    vec3 tangent, bitangent;
    if (modelFrame(N, wx, wy, du, dv, tangent, bitangent)) {
        xy = xy * 2.0 - 1.0;
        vec3 mapped = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
        N = normalize(mat3(tangent, bitangent, N) * mapped);
    }
    N *= side;
    float film = 0.0;
#ifdef SOIL_PASS
    // Resolve the original terrain family even when other layers blend into it.
    int layer = mixed ? int(u_terrain[int(-1.0 - surface.w)].x) : int(surface.w);
    int flags = layer >= 0 && layer < 64 ? int(u_land[layer / 4][layer % 4]) : 0;
    // Sample the tone fields once per pixel even where several families blend by height.
    if (!mixed && (flags & 1) != 0) { turf = vec4(base.rgb, 1.0); }
    if (turf.a > 0.0) {
        pixelMetres = sqrt(max(dot(wx, wx), dot(wy, wy))) / u_metre;
        grassSurface(world / u_metre, turf, slopeNormal, base, orm, N);
    }
    // A bare wall can carry peat down from a marsh even when its rock layer cannot grow vegetation.
    if (u_soilSlot >= 0.0 && (mixed || (flags & 2) != 0 || bankProfile.y != 0.0)) {
        float sand = (flags & 8) != 0 ? 1.0 : 0.0;
        film = soilSurface(world / u_metre, wx / u_metre, wy / u_metre, slopeNormal, V, sand, base, orm, N);
        orm.g = mix(orm.g, .06, film);
    }
#endif
    N = shadingNormal(N, face, V);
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
#endif
#endif
#ifndef SHADOW_PASS
    float rough = antialiasedRoughness(clamp(orm.g, MIN_ROUGHNESS, 1.0), variance);
#ifdef IMPOSTOR_PASS
    vec3 L = normalize(-u_light[2].xyz);
    float NoL = max(dot(N, L), 0.0);
    vec3 f0 = vec3(0.04);
    vec3 diffuse = base.rgb;
    vec3 specular = surfaceReflectance(N, L, V, rough, f0);
    // As in terrain-foliage.frag, widen the lobe of a texel averaging many different leaf directions.
    float wrap = 0.76 * clamp(5.0 * (1.0 - coherence), 0.0, 1.0);
    float wrapped = max(0.0, (dot(N, L) + wrap) / (1.0 + wrap));
    vec3 through = min(vec3((1.0 - tint.g) * tint.a), (1.0 - diffuse) / max(diffuse, vec3(1e-4)));
    vec3 incidence = mix(NoL, wrapped, wrap) + max(0.0, -dot(N, L)) * through;
    vec3 sun = ((1.0 - f0) * diffuse * incidence + specular) * coherence * directLight(NoL);
    vec3 sky = environmentRadiance(N, 1.0, groundBounce(L), u_illumination[1].rgb);
    vec3 linear = sun + (diffuse + f0) * sky * orm.r;
#else
    vec3 linear = boardSurface(base.rgb, N, face, V, rough, clamp(orm.b, 0.0, 1.0), orm.r, film);
#endif
    outColor = vec4(toDisplay(exposed(linear)), 1.0);
    outID = objectID;
#endif
}
