// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#if defined(SOIL_PASS) || defined(CRUST_PASS)
// These pipelines draw only the opaque prefix before firstRoad. Coats and cutouts need late depth tests.
#define OPAQUE_GROUND
layout(early_fragment_tests) in;
#endif
#if defined(IMPOSTOR_PASS) || defined(CAMERA_DEPTH)
layout(depth_less) out float gl_FragDepth;
#endif
#ifdef CAMERA_DEPTH
// Leave a narrow guard band in reversed D32. The first visible fragment must win strict GREATER,
// including equal-depth ties for picking. The horizon shader decodes the original depth.
float occluderDepth(float z) {
    return intBitsToFloat(max(4, floatBitsToInt(z)) - 4);
}
#endif
#ifdef SOIL_PASS
layout(constant_id=0) const int biomeLayers = 0;
const bool hasBiomes = (biomeLayers & 1) != 0;
const bool hasTundra = (biomeLayers & 2) != 0;
layout(constant_id=2) const int desertLayers = 0;
const bool hasDesert = desertLayers > 0;
layout(constant_id=1) const bool topOnly = false;
const bool hasShore = (biomeLayers & 4) != 0;
// Only standard world projections. Backdrops, cast wall panels and authored UVs require other paths.
layout(constant_id=6) const bool projectedOnly = false;
#else
const bool projectedOnly = false;
const bool topOnly = false;
#endif
#ifdef IMPOSTOR_PASS
layout(location=3) flat in vec4 tint;
layout(location=1) flat in vec3 direction;
vec3 lightPosition;
#else
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
#endif
layout(location=4) flat in vec4 surface;
bool clampedUV() { return surface.w >= 0.0 && fract(surface.w) >= .5; }
#ifdef IMPOSTOR_PASS
layout(binding=8) uniform sampler2DArray u_albedo;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=15) uniform sampler meshFilter;
#else
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=15) uniform sampler meshFilter;
layout(binding=16) uniform sampler groundFilter;
layout(binding=18) uniform sampler edgeFilter;
vec4 modelSample(texture2DArray image, vec3 uv, float lod) {
    return clampedUV() ? textureLod(sampler2DArray(image, edgeFilter), uv, lod)
                       : textureLod(sampler2DArray(image, meshFilter), uv, lod);
}
#define u_albedo sampler2DArray(albedoMap, meshFilter)
#define u_groundAlbedo sampler2DArray(albedoMap, groundFilter)
#endif
#if !defined(IMPOSTOR_PASS) && !defined(OPAQUE_GROUND)
layout(binding=6)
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
layout(binding=9) uniform sampler2DArray u_finish;
#else
layout(binding=1) uniform texture2DArray finishMap;
#define u_finish sampler2DArray(finishMap, meshFilter)
#define u_groundFinish sampler2DArray(finishMap, groundFilter)
#endif
#define specularAntialiasingFlag
#if defined(THIN_LIGHTING) || defined(IMPOSTOR_PASS)
vec3 snowOnSpray(vec3 pigment, float up) {
    // Frost follows the veins. Upward facing needles carry a thicker cap of snow.
    float leaf = dot(pigment, vec3(.2126, .7152, .0722));
    vec3 winter = mix(pigment, vec3(leaf), .68);
    float frost = smoothstep(-.08, .95, up + .6 * leaf);
    float snow = (.06 + .69 * frost) * smoothstep(.005, .17, leaf);
    return mix(winter, vec3(.71, .79, .88), snow);
}
#endif
#if defined(THIN_LIGHTING) && !defined(CRYSTAL_PASS)
layout(location=10) flat in vec2 stoneTurn;
#define STONE_TURN
#endif
#ifdef THIN_LIGHTING
// Dielectric models with a scatter map in place of metal keep their ordinary normals and finish.
bool scatteringModel() { return surface.y == 1.5 && surface.x >= 0.0 && surface.w >= 0.0; }
bool canopyCard() {
    return surface.y <= -2.0 && surface.x >= 0.0 && surface.z >= 0.0 && surface.w >= 0.0;
}
#endif
#ifdef CRYSTAL_PASS
layout(location=8) in vec3 crystalLocal;
layout(location=10) flat in vec4 crystalFrame;
bool ruby() { return surface.y >= 32.0 && surface.x >= 0.0 && surface.w >= 0.0; }
#endif
#if !defined(SHADOW_PASS) && !defined(CAMERA_DEPTH)
#define RECEIVE_TRANSMISSION
#endif
MODEL_LIGHTING
// The half-resolution grid is centred on even scene pixels. Reject samples across
// depth edges before interpolating sky and contact visibility.
#if !defined(CAMERA_DEPTH)
layout(set=1,binding=0) uniform sampler2D localVisibility;

vec2 screenVisibility(float depth) {
#ifdef SOIL_PASS
    if (dryLight) { return vec2(1.0); }
#endif
    // The wider reflection view has no screen-space occlusion buffer of its own.
    if (u_aoFootprint.z + u_aoFootprint.w <= 0.0 || u_view == u_reflectionView) { return vec2(1.0); }
    float range = u_aoDepth.w > 0.0 ? u_aoDepth.w * u_aoDepth.x / (depth + u_aoDepth.w)
                                    : fma(u_aoDepth.y, depth, u_aoDepth.x - u_aoDepth.z);
    float tolerance = 16.0 * (u_aoFootprint.z + u_aoFootprint.w * range);
    vec2 at = gl_FragCoord.xy * .5 - .25;
    ivec2 last = textureSize(localVisibility, 0) - 1;
    vec2 f = fract(at);
    vec2 light = vec2(0.0);
    float total = 0.0;
    for (int i = 0; i < 4; i++) {
        ivec2 corner = ivec2(i & 1, i >> 1);
        vec3 sampleLight = texelFetch(localVisibility, min(ivec2(at) + corner, last), 0).rgb;
        vec2 bilinear = mix(1.0 - f, f, vec2(corner));
        float weight = (bilinear.x * bilinear.y + .001) * max(0.0, 1.0 - abs(sampleLight.g - range) / tolerance);
        light += sampleLight.rb * weight;
        total += weight;
    }
    return total > .0001 ? light / total : vec2(1.0);
}
#else
vec2 screenVisibility(float depth) { return vec2(1.0); }
#endif
#if defined(THIN_LIGHTING) || defined(ROAD_PASS) || defined(IMPOSTOR_PASS)
vec4 materialVector(int at) {
    return intBitsToFloat(ivec4(u_surfaceData[at], u_surfaceData[at + 1], u_surfaceData[at + 2], u_surfaceData[at + 3]));
}
#endif
#if (defined(THIN_LIGHTING) && !defined(CRYSTAL_PASS)) || defined(IMPOSTOR_PASS)
// On colonies the metal slot holds a light record. Both the mesh and its distant view carry the same UVs.
vec3 fungalLight(vec2 uv, float lod, vec3 pigmentColor, vec3 N, vec3 V) {
    int at = int(surface.y - 16777216.0);
    vec4 pigment = materialVector(at);
    vec3 glow = materialVector(at + 4).rgb;
    if (pigment.w >= 0.0) {
        glow += pigment.rgb * textureLod(sampler2DArray(albedoMap, meshFilter), vec3(uv, pigment.w), lod).rgb;
    }
    if ((int(materialVector(at + 12).w) & 4) != 0) {
        // The stem, lip, gills and pod skin occupy four islands. Hanging mycelium has no mask.
        vec3 strength = materialVector(at + 16).yzw;
        vec2 p = fract(uv);
        if (p.y < .5) {
            glow *= p.x < .5 ? 0.0 : strength.x;
        } else if (p.x < .5) {
            // Let unresolved gills converge to their mean light without flickering as the camera moves.
            float ribs = sin(263.9 * p.x + 1.7 * sin(18.0 * p.y + 35.0 * p.x));
            glow *= strength.y * (1.0 + .93 * ribs * (1.0 - smoothstep(1.0, 2.7, lod)));
        } else {
            glow *= strength.z;
        }
    }
    float pulse = .94 + .06 * sin(u_levelClock * .65 + dot(world.xy / u_boardScale.z, vec2(.073, .051)));
    // Light travels further through a folded lip seen edge-on. Upward-facing gills light the bowl.
    float facing = abs(dot(N, V));
    float flesh = max(pigmentColor.r, max(pigmentColor.g, pigmentColor.b));
    float transmission = (.53 + .47 * sqrt(facing)) * mix(.65, 1.08, sqrt(clamp(flesh, 0.0, 1.0)));
    transmission *= mix(.84, 1.19, smoothstep(-.35, .85, N.z));
    return glow * (transmission * pulse * min(1.0, 10.0 / u_illumination[1].w));
}
#endif
#ifndef IMPOSTOR_PASS
layout(binding=2) uniform texture2DArray metalMap;
#define u_metal sampler2DArray(metalMap, meshFilter)
#define u_groundMetal sampler2DArray(metalMap, groundFilter)

// VulkanTextures keeps the array layer in the integer part. Its exact fraction selects zero, one, or
// the compact metal or leaf transmission map. The fraction is below 0.5, so all filtered array reads use the original layer.
// Keep the explicit mesh LOD for alpha coverage. Projected surfaces use both gradient axes at every layer.
vec3 materialAt(vec3 uv, float lod, mat2 grad, bool projected, out vec2 normal) {
    vec4 data = projected ? textureGrad(u_groundFinish, uv, grad[0], grad[1]) : modelSample(finishMap, uv, lod);
    normal = data.ba;
    float metal = fract(uv.z) * 4096.0;
#ifdef SOIL_PASS
    if (!metalMaps && projected) { return vec3(data.rg, metal); }
#endif
    if (metal >= 2.0) {
        vec3 at = vec3(uv.xy, metal - 2.0);
        metal = projected ? textureGrad(u_groundMetal, at, grad[0], grad[1]).r : modelSample(metalMap, at, lod).r;
    }
    return vec3(data.rg, metal);
}

vec3 groundFinish(vec3 uv, mat2 grad, out vec2 normal) {
    vec3 finish = materialAt(uv, 0.0, grad, true, normal);
#ifdef SOIL_PASS
    // The terrain AO map describes pores, not fully enclosed cavities (rockNormal).
    finish.r = mix(.55, 1.0, finish.r);
#endif
    return finish;
}
#if defined(SOIL_PASS) || defined(CRUST_PASS)
ivec4 paletteSlots;
vec4 paletteCoverage, groundContact;
float groundGradient;

// All four families see the same continuous world field on the top and its walls.
vec4 contactPatches(vec4 shares, ivec4 ids, vec3 n) {
    vec4 patches = vec4(0.0);
    vec2 contact = (world.xy + world.z * vec2(.47, .29)) / (21.0 * u_boardScale.z);
    float strength = mix(1.5, 2.4, 1.0 - smoothstep(.35, .85, n.z));
    for (int i = 0; i < 4; i++) {
        if (shares[i] < .0001) { continue; }
        vec2 uv = contact + float(ids[i]) * vec2(.17, .31);
        patches[i] = (.5 + (textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0).r - .5) * .8) * strength;
    }
    return patches;
}
#endif
// SOIL_SURFACE
#ifdef SOIL_PASS
int landFlags(int layer) {
    return layer >= 0 && layer < 64 ? int(u_land[layer / 4][layer % 4]) : 0;
}

// A recessed joint in one material must not shade its neighbour. Apply the
// response to exposed grains in each layer before mixing the surviving colours.
float mineralLight(int family, vec3 uv, mat2 grad, float cavity, inout vec2 normal) {
    float light;
    if (family == 3) { // Rock
        light = smoothstep(.93, .997, cavity) - .806;
        // Weathered chips break up a broad slab at ground level. Follow their own
        // rotated surface gradients and filter them out before they become subpixel.
        float close = 1.0 - smoothstep(.016, .075, pixelMetres);
        if (close > 0.0) {
            const mat2 crossed = mat2(.8, .6, -.6, .8);
            mat2 fine = crossed * 4.72;
            GroundPatch chips = groundPatch(vec3(fine * uv.xy, uv.z));
            vec4 flecks = patchBlend(finishMap, chips, fine * grad, true);
            light += 1.19 * close * (smoothstep(.89, 1.0, flecks.r) - .65);
            normal += .51 * close * ((flecks.ba - .5) * crossed);
        }
    } else if (family == 2) { // Sand
        light = .51 * (smoothstep(.898, .99, cavity) - .53);
    } else if (family == int(LUNAR_FAMILY)) { light = .68 * (smoothstep(.91, .997, cavity) - .54); }
    else { return 1.0; }
    return 1.0 + max(light, -.72) * (1.0 - smoothstep(.055, .20, pixelMetres));
}

GroundPatch coverPatch(vec3 uv) {
    return groundPatch(uv, (landFlags(int(uv.z)) & 8) != 0);
}
#endif

// CRUST_SURFACE

#if defined(SOIL_PASS) || defined(CRUST_PASS)
// Resolve the palette once for all three projections. Only sampled height varies with the plane.
void preparePalette(vec3 n) {
    int palette = int(-1.0 - surface.w);
    ivec4 ids = terrainFamilies(palette);
    vec4 raw = max(tint, vec4(0.0));
#ifdef CRUST_PASS
    bool molten = any(greaterThan(solidSlots, vec4(0.0)));
    if (molten) { raw = crustCoverage; }
#endif
#ifdef SOIL_PASS
    // Slot zero carries the local substrate. Wind exposes the same patches on both sides
    // of the bank. Fade them below the waterline, where the bed keeps its sediment.
    if (ids.x != 2 && ids.x < 12 && raw.x > 0.0 && any(equal(ids.yzw, ivec3(2)))) {
        float dry = bankProfile.y < 0.0 ? smoothstep(-.4, 0.0, bankProfile.x) : 1.0;
        scour = vec4(equal(ids, ivec4(2))) * sandExposure(world.xy / u_metre)
              * smoothstep(0.0, .06, raw.x) * dry;
    }
    if (!topOnly && texCoord.x < 0.0) {
        prepareCliff(ids, n, raw);
        return;
    }
    raw = snowFringe(ids, raw);
#endif
    paletteSlots = ivec4(palette & 63, surface.xyz);
    paletteCoverage = raw / max(dot(raw, vec4(1.0)), .00001);
    groundGradient = .55;
#ifdef SOIL_PASS
#ifdef CRUST_PASS
    if (!molten)
#endif
    { groundGradient = coverGradient(paletteCoverage, ids); }
#endif
    groundContact = groundGradient < 1.0 ? contactPatches(paletteCoverage, ids, n) : vec4(0.0);
}
#endif

#if defined(THIN_LIGHTING) || defined(ROAD_PASS)
#if defined(THIN_LIGHTING) && !defined(IMPOSTOR_PASS)
layout(location=12) flat in vec2 structure;

// The paint mask belongs to the albedo, not the silhouette. Preserve the material factor on bare areas.
vec4 modelPaint(int at, vec4 albedo) {
    vec4 info = materialVector(at + 12);
    int flags = int(info.w);
    vec4 color = tint;
    if ((flags & 2) != 0 && structure.x < -1.0) {
        color.rgb *= toLinear(unpackUnorm4x8(uint(16777216.0 + structure.x)).bgr);
    }
    if ((flags & 1) != 0) {
        color.rgb = mix(info.rgb, color.rgb, albedo.a);
        albedo.a = 1.0;
    }
    return albedo * color;
}
#endif

// VulkanTextures.modelSurface keeps per-material lighting independent of the shared albedo layer.
vec3 materialEmission(int at, vec2 uv, float lod, float facing, inout vec3 diffuse, out vec2 finish) {
    vec4 properties = materialVector(at + 8);
    finish = properties.xy;
#if defined(THIN_LIGHTING) && !defined(IMPOSTOR_PASS)
    if (structure.y < 0.0) { return vec3(0.0); }
#endif
    vec4 glow = materialVector(at + 4);
    float strength = glow.w == 1.0 ? 1.0 - u_daylight : 1.0;
    if (glow.w >= 2.0) {
        // Amber signals flash once a second. Aviation lights retain their slower cycle.
        bool traffic = glow.w == 3.0;
        float period = traffic ? 1.0 : 1.5;
        if (mod(u_levelClock, period) >= .5 * period) {
            diffuse *= traffic ? .06 : .3;
            return vec3(0.0);
        }
    }
    if (strength <= 0.0) { return vec3(0.0); }
    if (properties.z > 0.0) { strength *= clamp(properties.z * (facing - properties.w), 0.0, 1.0); }
    vec4 pigment = materialVector(at);
    if (pigment.w >= 0.0) { glow.rgb += pigment.rgb * modelSample(albedoMap, vec3(uv, pigment.w), lod).rgb; }
    return glow.rgb * strength;
}
#endif

// A page denotes a cell on one signed face of one receiver. The sparse directory is built by VulkanDamage.
// Use gradients of unwrapped world position. The lookup, projection axis and even the layer can change per pixel.
layout(location=9) flat in int surfaceOwner;
vec4 surfaceDamage(vec3 normal, vec3 wx, vec3 wy) {
    vec3 magnitude = abs(normal);
    int axis = magnitude.x >= max(magnitude.y, magnitude.z) ? 0 : magnitude.y >= magnitude.z ? 1 : 2;
    int side = normal[axis] < 0.0 ? axis + 3 : axis;
    vec3 local = world / u_groundDamageGrid.x;
    ivec3 cell = ivec3(floor(local));
    uint mask = uint(u_groundDamageSize.y);
    uint slot = (uint(surfaceOwner) * 31u ^ uint(cell.x) * 73856093u ^ uint(cell.y) * 19349663u
          ^ uint(cell.z) * 83492791u ^ uint(side)) & mask;
    for (;;) {
        uint at = uint(u_reliefLayers) * 4u + slot * 5u;
        int owner = u_surfaceData[at];
        if (owner == 0) { return vec4(0.0); }
        int page = u_surfaceData[at + 4];
        if (owner == surfaceOwner && (page & 7) == side && u_surfaceData[at + 1] == cell.x
              && u_surfaceData[at + 2] == cell.y && u_surfaceData[at + 3] == cell.z) {
            vec2 p = axis == 0 ? local.yz : axis == 1 ? local.xz : local.xy;
            vec2 dx = axis == 0 ? wx.yz : axis == 1 ? wx.xz : wx.xy;
            vec2 dy = axis == 0 ? wy.yz : axis == 1 ? wy.xz : wy.xy;
            vec2 uv = (fract(p) * GROUND_DAMAGE_INNER + GROUND_DAMAGE_BORDER) / GROUND_DAMAGE_TILE;
            float scale = GROUND_DAMAGE_INNER / (GROUND_DAMAGE_TILE * u_groundDamageGrid.x);
            return textureGrad(u_groundDamage, vec3(uv, float(page >> 3)), dx * scale, dy * scale);
        }
        slot = (slot + 1u) & mask;
    }
}

// Retention and the share that can take liquid water. Snow contributes neither.
vec2 rainResponse(int index) {
    if (index >= 12) { return vec2(0.0); }
    float rate = u_retention[index / 4][index % 4];
    return vec2(max(rate, 0.0), step(0.0, rate));
}

#ifdef SOIL_PASS
bool rockyTop(int id) {
    return id == 1 || id == 3 || id == int(LUNAR_FAMILY);
}

bool mineralCap(int id) {
    return id == int(MARS_FAMILY) || id == int(VOLCANO_FAMILY);
}

#endif

// A wall's vertical projections must meet at the same bed height.
vec2 groundShift(int axis) {
    if (axis != 1) { return vec2(0.0); }
#ifdef SOIL_PASS
    if (bankProfile.y > 0.0) { return CLIFF_Y_OFFSET; }
#endif
    return vec2(.37);
}

// Top projections share one phase across single and mixed materials. Keep vertical strata straight.
vec3 paletteUV(vec2 projected, int axis, vec4 entry) {
    return vec3(projected * entry.y + groundShift(axis), entry.x);
}

// Mixed terrain only. UVs are metres here, with an independent repeat and mip choice per family.
// The same height-aware weights govern all maps. Fetch finish and normal only for surviving covers.
vec4 mixedGround(vec2 projected, int axis, mat2 grad, out vec4 color, out vec3 orm, out vec2 xy,
      out vec2 rain, float axisWeight, out float solid, int desertSlot) {
    solid = 0.0;
    int palette = int(-1.0 - surface.w);
#if defined(SOIL_PASS) || defined(CRUST_PASS)
    ivec4 slots = paletteSlots;
    vec4 coverage = paletteCoverage;
#else
    ivec4 slots = ivec4(palette & 63, surface.xyz);
    vec4 coverage = tint / max(dot(tint, vec4(1.0)), .00001);
#endif
#ifdef SOIL_PASS
    bool wall = !topOnly && texCoord.x < 0.0;
    vec4 joints = vec4(0.0);
#endif
    // Component vectors avoid a dynamically indexed local array of texels across height competition.
    vec4 red = vec4(0.0), green = vec4(0.0), blue = vec4(0.0);
    vec4 height = vec4(0.0);
#if !defined(CRUST_PASS) && !defined(SOIL_PASS)
    // Material weights add at most .38 * .45 to any share (height <= 1, 4*c*(1-c) <= 1).
    // Skip even the height read if this cannot reach the leading cover's blend interval.
    float leading = max(max(coverage.x, coverage.y), max(coverage.z, coverage.w));
    float cutoff = max(.0001, leading - materialBlendWidth() - .38 * .45 - .0001);
#endif
    for (int i = 0; i < 4; i++) {
#ifdef CRUST_PASS
        // Crust palettes retain some raw coverage below the materialWeights cutoff.
        if (coverage[i] <= 0.0) { continue; }
        if (solidSlots[i] > 0.0) {
            red[i] = crust.albedo.r;
            green[i] = crust.albedo.g;
            blue[i] = crust.albedo.b;
            height[i] = crust.surface.r;
            continue;
        }
#elif defined(SOIL_PASS)
        if (coverage[i] <= 0.0) { continue; }
#else
        if (coverage[i] < cutoff) { continue; }
#endif
        vec4 entry = u_terrain[slots[i]];
        vec3 uv = paletteUV(projected, axis, entry);
        vec4 pigment;
#ifdef SOIL_PASS
        if (wall && cliff.rock[i] > 0.0) {
            pigment = cliffPigment(uv, grad * entry.y, joints[i]);
        } else if (hasDesert && slots[i] == desertSlot) { pigment = desertSample.pigment; }
        else if (axis == 2) { pigment = patchRead(albedoMap, coverPatch(uv), grad * entry.y); }
        else
#endif
        { pigment = textureGrad(u_groundAlbedo, uv, grad[0] * entry.y, grad[1] * entry.y); }
        red[i] = pigment.r;
        green[i] = pigment.g;
        blue[i] = pigment.b;
        height[i] = pigment.a;
    }
    vec4 weights;
#if defined(SOIL_PASS) || defined(CRUST_PASS)
#ifdef SOIL_PASS
    if (wall) { weights = cliffWeights(height, axisWeight); }
    else
#endif
    {
        weights = mix(materialWeights(coverage, height * .45 + groundContact), coverage, groundGradient);
#ifdef SOIL_PASS
        // Transfer the shaded material, including normal, finish, rain response and vegetation.
        weights = scouredGround(weights);
        coverShares += weights * axisWeight;
#endif
    }
#else
    weights = materialWeights(coverage, height * .45);
#endif
#ifdef CRUST_PASS
    if (any(greaterThan(solidSlots, vec4(0.0)))) {
        solid = clamp(dot(weights, solidSlots), 0.0, 1.0);
        if (solid > 0.0) {
            volcanic += axisWeight * solid;
            float strength = solid - dot(weights, bankSlots) * (1.0 - bankHeat);
            heat += axisWeight * magmaEmission(crust.heat, strength);
        }
    }
#endif
    rain = vec2(0.0);
    color = vec4(dot(red, weights), dot(green, weights), dot(blue, weights), dot(height, weights));
    orm = vec3(0.0);
    xy = vec2(0.0);
    vec4 turf = vec4(0.0);
#ifdef SOIL_PASS
    vec4 grass = weights * vec4(equal(slots, ivec4(int(u_coverParams.w))));
#ifdef CRUST_PASS
    grass *= 1.0 - solidSlots;
#endif
    turf = vec4(dot(red, grass), dot(green, grass), dot(blue, grass), dot(grass, vec4(1.0)));
#endif
    for (int i = 0; i < 4; i++) {
        if (weights[i] <= 0.0) { continue; }
#ifdef CRUST_PASS
        if (solidSlots[i] > 0.0) {
            orm += weights[i] * crustFinish();
            continue;
        }
#endif
        vec4 entry = u_terrain[slots[i]];
        vec3 uv = paletteUV(projected, axis, entry);
        int family = i;
#ifdef SOIL_PASS
        if (wall) { family = cliff.indices[i / 2]; }
#endif
        int id = (palette >> (6 + family * 4)) & 15;
        if (u_wetness > 0.0) { rain += weights[i] * rainResponse(id); }
        vec2 normal;
        vec3 finish;
#ifdef SOIL_PASS
        if (wall && cliff.rock[i] > 0.0) {
            finish = cliffFinish(uv, grad * entry.y, joints[i], normal);
        } else if (hasDesert && slots[i] == desertSlot) { finish = desertFinish(normal); }
        else if (axis == 2) {
            finish = patchFinish(coverPatch(uv), grad * entry.y, normal);
            // Where the bank meets level ground, its horizontal layer has the same mineral finish.
            if (!wall || (bankProfile.w > 0.0 && slots[i] == int(u_cliffLayers[id].x))) {
                float response = mineralLight(id, uv, grad * entry.y, finish.r, normal);
                color.rgb += weights[i] * vec3(red[i], green[i], blue[i]) * (response - 1.0);
            }
        } else
#endif
        { finish = groundFinish(uv, grad * entry.y, normal); }
        orm += weights[i] * finish * vec3(1.0, entry.zw);
        xy += weights[i] * normal;
    }
#ifdef CRUST_PASS
    xy /= max(1.0 - solid, .00001);
#endif
    return turf;
}

vec3 groundNormal(vec3 n, vec2 xy, int axis) {
    xy = xy * 2.0 - 1.0;
    float z = sqrt(max(0.0, 1.0 - dot(xy, xy)));
    if (axis == 2) { return vec3(n.x + xy.x, n.y - xy.y, n.z * z); }
    if (axis == 0) { return vec3(n.x * z, n.y + xy.x * sign(n.x), n.z - xy.y); }
    return vec3(n.x - xy.x * sign(n.y), n.y * z, n.z - xy.y);
}

vec3 groundLayer(vec2 p, mat2 grad, out vec4 pigment, out vec2 xy, int desertSlot, bool topProjection) {
#ifdef SOIL_PASS
    if (hasDesert && desertSlot >= 0) {
        pigment = desertSample.pigment;
        return desertFinish(xy) * vec3(1.0, -1.0 - surface.x, surface.y);
    }
#endif
    vec3 uv = vec3(p, surface.w);
#ifdef SOIL_PASS
    if (!topOnly && bankProfile.y > 0.0 && tint.r >= 0.0 && texCoord.y >= 0.0) {
        float joints;
        pigment = cliffPigment(uv, grad, joints);
        return cliffFinish(uv, grad, joints, xy) * vec3(1.0, -1.0 - surface.x, surface.y);
    }
    if (topProjection && texCoord.y >= 0.0) {
        GroundPatch patchUVs = coverPatch(uv);
        pigment = patchRead(albedoMap, patchUVs, grad);
        vec3 finish = patchFinish(patchUVs, grad, xy);
        pigment.rgb *= mineralLight(int(round(tint.a)), uv, grad, finish.r, xy);
        return finish * vec3(1.0, -1.0 - surface.x, surface.y);
    }
#endif
    pigment = textureGrad(u_groundAlbedo, uv, grad[0], grad[1]);
    vec3 finish = groundFinish(uv, grad, xy);
    if (texCoord.y < 0.0) {
        // Resolve fine chips across the broader joints only where the footprint can show them.
        float grain = 1.0 - smoothstep(.008, .036, max(length(grad[0]), length(grad[1])));
        if (grain > 0.0) {
            const mat2 crosscut = mat2(.8, .6, -.6, .8);
            mat2 fine = crosscut * 3.71;
            vec3 at = vec3(fine * p + .27, surface.w);
            mat2 stepUV = fine * grad;
            vec4 flecks = textureGrad(u_groundAlbedo, at, stepUV[0], stepUV[1]);
            vec2 detail;
            vec3 mineral = groundFinish(at, stepUV, detail);
            pigment = mix(pigment, flecks, .29 * grain);
            finish = mix(finish, mineral, .29 * grain);
            xy += .44 * grain * ((detail - .5) * crosscut);
        }
    }
    return finish * vec3(1.0, -1.0 - surface.x, surface.y);
}

#ifdef SOIL_PASS
const float GRAVEL_UP = .68;
bool gravelOnly = false;

bool gravelBed() {
    // Project sediment onto the bed, never down the vertical sides of immersed boulders.
    return hasShore && u_gravelSlot >= 0.0 && texCoord.y >= 0.0 && bankProfile.y < 0.0 && bankProfile.y >= -1.5;
}

// Ground, its settled floor and the raised fungal crust share the same world projection.
// Use explicit gradients even when only a narrow slope contains both materials.
float lowerCoverShare = 0.0;

vec4 levelLayer(vec4 entry, vec2 wx, vec2 wy, out vec3 finish, out vec2 xy) {
    vec2 scale = vec2(1.0, -1.0) * (entry.y / u_metre);
    vec3 at = vec3(world.xy * scale, entry.x);
    mat2 grad = mat2(wx * scale, wy * scale);
    GroundPatch floorUVs = groundPatch(at);
    finish = patchFinish(floorUVs, grad, xy) * vec3(1.0, entry.zw);
    return patchRead(albedoMap, floorUVs, grad);
}

void settleGround(ivec4 ids, int count, float fungus, vec3 face, vec2 wx, vec2 wy,
      inout vec4 base, inout vec3 orm, inout vec3 normal, inout vec4 turf) {
    if (hasFloors && lowerCoverShare > 0.0) {
        vec4 pigment = vec4(0.0);
        vec3 finish = vec3(0.0);
        vec2 direction = vec2(0.0);
        float share = 0.0;
        for (int i = 0; i < count; i++) {
            if (coverShares[i] <= 0.0 || ids[i] < 0 || ids[i] >= 12) { continue; }
            vec4 entry = u_floorLayers[ids[i]];
            if (entry.x < 0.0) { continue; }
            vec3 material;
            vec2 xy;
            vec4 floorColor = levelLayer(entry, wx, wy, material, xy);
            float weight = coverShares[i] * floorRoleWeight(base.a, floorColor.a, lowerCoverShare);
            pigment += weight * floorColor;
            finish += weight * material;
            direction += weight * xy;
            share += weight;
        }
        base = base * (1.0 - share) + pigment;
        // grassSurface replaces only the turf still present in the blended pigment.
        turf *= 1.0 - share;
        orm = orm * (1.0 - share) + finish;
        if (u_normalMaps > .5 && share > 0.0) {
            normal = normalize(mix(normal, groundNormal(face, direction / share, 2), share));
        }
    }
    // The wall already uses these roles in prepareCliff. Continue the same colony,
    // foot and lip fields onto the plateau instead of ending at its last triangle.
    if (hasFungus && fungus > 0.0 && bankProfile.y == 0.0 && face.z > .48) {
        // A deep floor beyond both the 3 m lip and the toe cannot reach the .20 blend threshold.
        if (world.z <= -.85 * u_levelHeight && bankProfile.x >= 3.0 && bankProfile.z >= 3.1) { return; }
        float variation, foot, rim, plates;
        vec4 roles = cliffRoles(FUNGUS_FAMILY, true, world / u_metre, face.z, bankProfile.z, bankProfile.x, 1.0,
              groundFields, 0.0, 0.0, false, 0.0, world.z, variation, foot, rim, plates);
        // The felt hides the exposed stone in hollows. A raised rim can still support spores.
        float abraded = roles.w * smoothstep(-.85, -.10, world.z / u_levelHeight);
        float amount = max(roles.z, abraded);
        if (amount < .20) { return; }
        vec4 layer = roles.z > abraded ? u_fungalCrust : u_fungalRock;
        vec3 finish;
        vec2 xy;
        vec4 pigment = levelLayer(layer, wx, wy, finish, xy);
        float share = fungus * materialWeights(vec4(1.0 - amount, amount, 0.0, 0.0), vec4(base.a, pigment.a, 0.0, 0.0)).y;
        base = mix(base, pigment, share);
        turf *= 1.0 - share;
        orm = mix(orm, finish, share);
        if (u_normalMaps > .5) { normal = normalize(mix(normal, groundNormal(face, xy, 2), share)); }
    }
}

// Widen the shoreline transition on a sandy bank.
void beachSurface(ivec4 families, float desert, float sediment, vec3 face, vec2 dx, vec2 dy,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    if (u_beachShoreCount == 0.0 || face.z <= .25 || bankProfile.y < -1.0) { return; }
    float soil = desert + dot(coverShares, vec4(lessThan(families, ivec4(3)))
          + vec4(equal(families, ivec4(5))) + vec4(equal(families, ivec4(int(TROPICAL_FAMILY)))));
    if (soil <= 0.0) { return; }
    vec3 p = world / u_metre;
    float level = world.z / u_levelHeight;
    bool shore = bankProfile.y < 0.0;
    float shelf = 1.0;
    if (shore) {
        float depth = max(0.0, -bankProfile.x) * u_metre / u_levelHeight;
        shelf = beachShelf(depth, groundFields.xy);
        level = max(level, (world.z - bankProfile.x * u_metre + u_boardScale.x / BOARD_HEX.x) / u_levelHeight);
    }
    vec2 beach = beachCover(p.xy, level) * shelf * sandOnSlope(face.z);
    float sand = dot(coverShares, vec4(equal(families, ivec4(2))));
    float dry = sand * (1.0 - sediment) * smoothstep(.7, .94, face.z);
    vec3 bank = vec3(0.0, 0.0, 25.0);
    if (dry > 0.0 && beach.y < 1.0) { bank = sandBank(p.xy, world.z / u_levelHeight); }
    dry *= 1.0 - smoothstep(14.0, 24.0, bank.z);
    float amount = max(dry, mix(beach.x, beach.y, max(sand, sediment))) * soil;
    if (amount <= 0.0) { return; }
    vec2 uv = (p.xy * vec2(1, -1) + groundFields.xy * vec2(2.0, .65)) * u_beachMaterial.y;
    mat2 grad = mat2(dx * vec2(1, -1), dy * vec2(1, -1)) * (u_beachMaterial.y / u_metre);
    GroundPatch at = groundPatch(vec3(uv, u_beachMaterial.x));
    vec4 grain = patchRead(albedoMap, at, grad);
    // Small bars of the underlying river gravel show through where the wash carries off fines.
    if (shore && sediment > .0) {
        float rise = bankProfile.x;
        float scour = 1.0 - smoothstep(-1.42, .62, rise);
        float bars = smoothstep(.38, .69, .52 * groundFields.y + .23 * groundFields.x + .25 * base.a);
        amount *= 1.0 - sediment * scour * (.21 + .79 * bars);
    }
    amount = heightFeather(amount, grain.a, base.a);
    vec3 tone = groundToneOf(bvec4(true, false, false, false), grain.rgb, p, groundFields.x,
          groundFields.y, groundFields.z, 0.0, 0.0) * mix(vec3(1.0), vec3(1.04, .88, .74), desert);
    vec2 xy;
    vec3 finish = patchFinish(at, grad, xy) * vec3(1.0, u_beachMaterial.zw);
    beachRidges(bank, groundFields, dry, pixelMetres, grain.a, xy, tone);
    if (shore) {
        // Capillary wetting darkens sand past the last wave even on a still day.
        float line = bankProfile.x + .21 * (groundFields.y - .5) + .09 * (grain.a - .5);
        tone *= mix(vec3(.74, .71, .66), vec3(1.0), smoothstep(.025, .46, line));
    }
    base = mix(base, vec4(tone, grain.a), amount);
    orm = mix(orm, finish, amount);
    if (u_normalMaps > .5) { N = normalize(mix(N, groundNormal(face, xy, 2), amount)); }
}

vec4 groundDeposit(float slot, float frequency, vec2 wx, vec2 wy, out vec3 finish, out vec2 xy) {
    vec4 entry = u_terrain[int(slot)];
    entry.y *= frequency;
    return levelLayer(entry, wx, wy, finish, xy);
}

// The coarse relief between islands of hardpan shares the fine material. Turn the explicit
// gradients into its projection and transform the sampled slopes back to the ground basis.
void coarseGround(int family, float amount, vec3 face, float side, vec2 wx, vec2 wy,
      inout vec4 base, inout vec3 orm, inout vec3 normal) {
    const float period = 2.37;
    vec4 entry = u_terrain[int(u_cliffLayers[family].x)];
    vec2 scale = vec2(1, -1) * (entry.y / (period * u_metre));
    vec3 at = vec3(TURN * (world.xy * scale) + .31, entry.x);
    mat2 grad = TURN * mat2(wx * scale, wy * scale);
    GroundPatch plate = groundPatch(at);
    vec4 coarse = patchRead(albedoMap, plate, grad);
    vec2 xy;
    vec3 material = patchFinish(plate, grad, xy) * vec3(1.0, entry.zw);
    amount = clamp(amount + (coarse.a - base.a) * 1.34 * amount * (1.0 - amount), 0.0, 1.0);
    base = mix(base, coarse, amount);
    orm = mix(orm, material, amount);
    if (u_normalMaps > .5) {
        xy = .5 + ((xy - .5) * TURN) / period;
        normal = normalize(mix(normal, groundNormal(face, xy, 2) * side, amount));
    }
}

// Wet and dry banks retain the same foot distance on both sides of a cliff. Let fine debris
// collect across that join, then break it up into islands as turf returns on the gentler slope.
void bankDeposits(vec3 p, vec3 fields, float desert, float earth, int apron, vec3 face, float side, vec2 wx, vec2 wy,
      inout vec4 base, inout vec3 orm, inout vec3 normal) {
    float up = clamp(face.z, 0.0, 1.0);
    float below = bankProfile.y < 0.0 ? 99.0 : bankProfile.x;
    float above = bankProfile.z;
    float pockets = GROUND_NOISE((p.xy + p.z * vec2(.43, .27)) / 92.0 + .57).g;
    float variation = dot(vec3(fields.xy, pockets), vec3(.4, .25, .35));
    float want = 0.0, slot = u_gravelSlot;
    float share = max(max(coverShares.x, coverShares.y), max(coverShares.z, coverShares.w));
    float exposure = 0.0;
    // All three dry mineral surfaces expose their own fractured cap under the same wind field.
    bool mineral = mineralCap(apron);
    bool basalt = apron == int(VOLCANO_FAMILY);
    float cap = mineral ? u_cliffLayers[apron].y : u_desertCap;
    if (mineral) { desert = smoothstep(.50, .92, share); }
    // Dry banks carry the same fractured cap as the adjoining ground down to the waterline.
    if (bankProfile.y < 0.0) { desert *= smoothstep(-.45, .24, bankProfile.x); }
    if (cap >= 0.0 && desert > 0.0) {
        float foot = exp(-above / (1.5 + 6.0 * variation));
        float scree = 0.0;
        float shelf = bankShelf(up);
        if (!mineral && u_aridGravel.x >= 0.0 && shelf > 0.0) {
            // Fragments settle in the pockets above the toe, thinning on steeper rock and the plateau.
            float talus = smoothstep(.63, .85, up) * (1.0 - smoothstep(.86, .99, up));
            scree = max(foot * .55 * smoothstep(.28, .64, variation) * smoothstep(.25, .6, up),
                  talus * (.34 + .33 * variation)) * shelf;
        }
        float shell = dot(fields, vec3(.365, .085, .55));
        if (below < 4.8 || shell > .31) {
            float fray = GROUND_NOISE((p.xy + p.z * vec2(.43, .27)) / 25.0 + .17).g - .5;
            float broken = dot(vec2(fields.y, pockets) - .5, vec2(.135, .33)) + fray * .21;
            float wind = smoothstep(.493, .708, shell + .395 * broken + (basalt ? .011 : 0.0));
            // The wind scours one continuous surface. On level sand the water mesh has no
            // cliff-rim distance, so use the slope to fade out the rim accent on both sides.
            float wornShelf = .92 * wind * (mineral ? smoothstep(.79, .97, up) * (1.0 - .83 * foot)
                  : smoothstep(.72, .96, up));
            float edge = 1.0 - smoothstep(.05, 1.15 + 3.65 * variation, below);
            if (!mineral) { edge *= 1.0 - smoothstep(.78, .96, up); }
            float shoulder = edge * smoothstep(.35, .86, up)
                  * (.08 + .90 * smoothstep(.235, .71, fields.x * .4 + pockets * .6 + broken));
            float basin = 1.0 - smoothstep(-u_levelHeight, 0.0, world.z);
            exposure = desert * mix(wornShelf, 1.0, shoulder) * (1.0 - .38 * basin);
        }
        if (broadGrain && mineral && up > .60 && exposure < .92) {
            float amount = (.70 - .44 * smoothstep(.29, .68, fields.x)) * desert;
            amount *= smoothstep(.60, .91, up) * (1.0 - smoothstep(.22, .92, exposure));
            amount *= smoothstep(-u_levelHeight, 0.0, world.z);
            if (amount > .02) { coarseGround(apron, amount, face, side, wx, wy, base, orm, normal); }
        }
        if (basalt) {
            // Fine ash settles in broad drifts. The lower shelf stays cooler where bare stone shows through.
            float ash = smoothstep(.27, .72, fields.y * .48 + fields.x * .34 + pockets * .18);
            float dust = desert * smoothstep(.62, .94, up);
            base.rgb *= authoredPigmentGain(vec3(1.0) + dust * mix(vec3(-.044, -.041, -.030),
                  vec3(.068, .049, .021), ash));
        }
        // Martian and basalt debris already use the local ground. Keep the sublevel floor
        // intact instead of covering it again with the higher plateau right at the waterline.
        if (!mineral) {
            slot = u_aridGravel.x;
            want = scree * desert;
        }
    }
    // The ground side has no upright wall and already carries its mantle. Continue the
    // same cliff-foot deposit, using the weathered stone on the worn patches of bare soil.
    if (apron >= 0 && !mineral && apron != int(DESERT_FAMILY)) {
        float foot = exp(-above / (1.5 + 6.0 * variation));
        float scatter = foot * smoothstep(.28, .64, variation);
        float rock = rockiness(lowerCover.x);
        float rubble = scatter * bankScatter(float(apron), rock, pockets);
        bool bedrock = false;
        if (apron == 5) {
            float scoured = snowScour(p, below, fields, pockets);
            // Match the foot of the snowy face, including where the ground flattens out.
            float debris = SNOW_DEBRIS * scatter;
            rubble = max(debris, scoured);
            bedrock = scoured > debris && u_cliffLayers[apron].w >= 0.0;
        } else if (apron == 2) {
            rubble *= .55;
        } else if (rockyTop(apron)) {
            if (apron == 1) { rubble *= .60; }
            float bare = smoothstep(.50, .72, dot(fields, vec3(.3, .1, .6)));
            bare *= (1.0 - scatter) * (1.0 - .75 * foot) * smoothstep(.82, .97, up);
            float crest = 1.0 - smoothstep(.12, 1.6 + 3.8 * fields.x, below);
            float chips = crest * smoothstep(.26, .69, pockets) * rock;
            // Worn level dirt opens onto solid rock. Keep loose debris along the crest and foot.
            rubble = max(rubble, .82 * chips);
            bedrock = apron == 1 && .9 * bare > rubble;
            // The crater rim can expose chunks of rock. Only isolated chips break
            // through the dust on the level plain between craters.
            if (apron == int(LUNAR_FAMILY)) {
                bare = max(.66 * bare, smoothstep(.015, .18, lowerCover.y));
            }
            rubble = max(rubble, .9 * bare);
        }
        float settled = 1.0 - smoothstep(-u_levelHeight, 0.0, world.z);
        float worn = rubble * smoothstep(.50, .88, share) * (1.0 - .37 * settled);
        if (bankProfile.y < 0.0) { worn *= smoothstep(.02, .35, bankProfile.x); }
        if (worn > want) {
            slot = bedrock ? u_cliffLayers[apron].w : u_cliffLayers[apron].z;
            want = worn;
        }
    }
    float slip = 0.0;
    if (earth > 0.0) {
        float lift = up + .12 * (fields.y - .5);
        float loose = smoothstep(.28, .64, up) * (1.0 - smoothstep(.78, .93, lift));
        float reach = mix(1.2, 4.8, variation);
        float height = bankProfile.y > 0.0 ? above : above * .56;
        slip = earth * loose * (1.0 - smoothstep(.05, reach, height));
    }
    bool alluvium = slip > want;
    want = max(want, slip);
    // Fade through the underlying sand wherever the exposed plate meets a loose deposit.
    // The two lookups remain shared even in the overlap.
    bool plates = exposure > want;
    if (exposure > 0.0) {
        float clearance = smoothstep(0.0, .115, abs(exposure - want));
        if (plates) {
            slot = cap;
            alluvium = false;
        }
        want = max(want, exposure) * clearance;
    }
    // Reject deposits beneath the existing material before reading any of their maps.
    float best = 2.0 * want - 1.0 + 1.52 * want * (1.0 - want) * (1.0 - base.a);
    if (plates ? want < .06 : alluvium ? want < .08 : best < -materialBlendWidth() - .0001) { return; }
    vec2 xy;
    vec3 finish;
    float frequency = alluvium ? 1.68 : slot == u_aridGravel.x ? 3.2 : 1.0;
    vec4 grain;
    if (apron == 5 && !alluvium && slot == u_cliffLayers[5].w) {
        // The exposed ledge continues the cliff's bedding across the horizontal shoulder.
        cliffStone(p);
        vec4 stone = u_terrain[int(slot)];
        vec2 scale = vec2(1.0, -1.0) * (stone.y / u_metre);
        vec3 uv = vec3(world.xy * scale, stone.x);
        mat2 grad = mat2(wx * scale, wy * scale);
        float blend;
        grain = cliffPigment(uv, grad, blend);
        finish = cliffFinish(uv, grad, blend, xy) * vec3(1.0, stone.zw);
        weatherCliff(p, up, above, below, .5, 1.0, vec2(0), cliff.faults, grain.a, finish.r, grain.rgb, finish.g);
    } else {
        grain = groundDeposit(alluvium ? u_gravelSlot : slot, frequency, wx, wy, finish, xy);
    }
    float weight;
    if (alluvium) {
        weight = smoothstep(.12, .98, want + (grain.a - .5) * want * (1.0 - want));
        xy = mix(vec2(.5), xy, .52);
        grain.rgb *= authoredPigmentGain(vec3(1.11, 1.04, .94));
    } else if (plates) {
        if (mineral) {
            // Dust collects in the relief first while the raised faces catch the sun.
            weight = smoothstep(.1, .92, want + (grain.a - base.a - .25) * .76 * want * (1.0 - want));
            float fissure = 1.0 - smoothstep(.14, .65, grain.a);
            vec3 tone = basalt ? vec3(.911, .945, .981) : vec3(.948, .918, .876);
            grain.rgb *= authoredPigmentGain(tone) * (1.0 - (basalt ? .34 : .19) * fissure);
        } else {
            // Desert dust lies over the pan. Its cracks show as a faint trace, and the sand takes over without an edge.
            weight = .75 * smoothstep(.04, .95, want);
            finish = mix(orm, finish, .35);
            xy = mix(vec2(.5), xy, .35);
        }
    } else {
        weight = materialWeights(vec4(1.0 - want, want, 0.0, 0.0), vec4(base.a, grain.a, 0.0, 0.0)).y;
        if (apron == 5) { weight = mix(weight, smoothstep(.34, .82, want), .52); }
        if (apron == int(LUNAR_FAMILY)) {
            weight *= mix(smoothstep(.33, .77, grain.a), 1.0, smoothstep(.57, .93, want));
        }
    }
    base = mix(base, grain, weight);
    orm = mix(orm, finish, weight);
    if (u_normalMaps > .5) { normal = normalize(mix(normal, groundNormal(face, xy, 2) * side, weight)); }
}
#endif

// Sample the mineral bands in metres once across all three projections. A vein continues across a
// broken edge even where the surface grain changes direction. Keep its width stable as it recedes.
void stoneWeathering(vec3 local, float up, inout vec4 base, inout vec3 orm) {
    vec3 p = world / u_boardScale.z;
    vec2 q = p.xy + p.z * vec2(.64, -.79);
    vec2 crossGrain = p.yz + p.x * vec2(-.54, .76);
    vec3 chips = textureLod(u_surfaceNoise, rainNoiseAt(crossGrain / 14.0), 0.0).rgb - .5;
    chips *= 1.0 - smoothstep(.09, .41, pixelMetres);
    vec3 patches = textureLod(u_surfaceNoise, rainNoiseAt((q + .41 * chips.xy) / 63.0), 0.0).rgb - .5;
    patches *= 1.0 - smoothstep(.45, 1.8, pixelMetres);
    float grit = base.a - .5;
    float tone = .9 * patches.g + .32 * chips.g + .2 * grit;
    base.rgb *= 1.0 + tone + vec3(.31, .01, -.32) * patches.b;
    float family = round(tint.a);
    if (family == 2.0 || family == 8.0) {
        // Porous beds trap darker iron oxides along the sandstone's grain.
        float bed = local.z + .11 * patches.b + .047 * chips.r + .06 * grit;
        vec2 uv = vec2((local.x + .71 * local.y) / 104.0, bed / 12.0);
        vec2 strata = textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0).rg;
        float band = strata.r - .44 - .53 * smoothstep(.59, .88, strata.g + .25 * chips.g);
        base.rgb *= 1.0 + vec3(.57, .91, 1.04) * band * (1.0 - smoothstep(.04, .23, pixelMetres));
    } else if (family == 0.0 || family == 1.0 || family == 3.0 || family == 11.0) {
        float seam = local.z + .41 * local.x + .52 * patches.r + .12 * chips.r + .09 * grit;
        float offset = abs(fract(seam / 3.7) - .5) * 3.7;
        float width = .046 + .062 * patches.b;
        float aa = .018 + .6 * pixelMetres;
        float quartz = (1.0 - smoothstep(width - aa, width + aa, offset))
              * smoothstep(-.24, .22, patches.b + .23 * chips.b) * min(1.0, width / aa);
        base.rgb = mix(base.rgb, vec3(.66, .62, .54) * (1.0 + grit), .66 * quartz);
        orm.g = mix(orm.g, .48, quartz);
#ifdef SOIL_PASS
        // Lichen favours damp, upward-facing pockets above the water. Leave the submerged rock bare.
        float moisture = bankProfile.y > -1.5
              ? smoothstep(.03, .29, bankProfile.x) * (1.0 - smoothstep(.6, 2.3, bankProfile.x)) : 0.0;
        float cover = .49 * patches.r + .41 * chips.b - .4 * grit + .12 * up + .22 * moisture;
        float lichen = smoothstep(.25, .38, cover) * smoothstep(-.2, .51, up + .61 * moisture);
        lichen *= smoothstep(.01, .16, bankProfile.x);
        vec3 crust = mix(vec3(.22, .23, .14), vec3(.073, .102, .022), moisture);
        base.rgb = mix(base.rgb, crust * (1.0 + grit + .53 * chips.g), .87 * lichen);
        orm.g = mix(orm.g, .94, lichen);
#endif
    }
}

vec2 groundPlane(vec3 p, vec3 n, int axis) {
    if (axis == 2) return vec2(p.x, -p.y);
    float along = axis == 0 ? (n.x < 0.0 ? -p.y : p.y) : (n.y < 0.0 ? p.x : -p.x);
    return vec2(along, -p.z);
}

#ifdef SOIL_PASS
const vec3 SANDSTONE_WALL = vec3(.98, .91, .85);

// A smoothed rim can have a nearly upright normal on a steep triangle. Limit how far the cap
// projects down the side, without making each small facet choose its own cover.
float bankUp(vec3 n, vec3 face) {
    return min(n.z, abs(face.z) + .16);
}

// A stream cuts through the cap and into the wall. Continue the surrounding cliff's bedding,
// joint offsets and normal maps across the steep parts of the dry banks.
void cutBank(vec3 n, vec3 face, vec3 wx, vec3 wy, float side, int family,
      inout vec4 color, inout vec3 finish, inout vec3 normal) {
    if (family >= 12 || family == 4) return;
    float slot = u_cliffLayers[family].w;
    if (slot < 0.0) return;
    vec3 p = world / u_metre;
    float up = clamp(n.z, 0.0, 1.0);
    float foot = bankProfile.y < 0.0 ? max(bankProfile.x, 0.0) : bankProfile.z;
    float rim = bankProfile.y < 0.0 ? 4.0 : bankProfile.x;
    // Keep the same turf, snow or weathered cap on the shoulder as on this family's cliff.
    float variation, toe, lip, cap;
    float bare = cliffRoles(float(family), family == int(FUNGUS_FAMILY), p, up, foot, rim,
          1.0, groundFields, 0.0, 0.0, true, 0.0, world.z, variation, toe, lip, cap).w;
    if (bare <= .001) return;
    cliffStone(p);
    vec4 entry = u_terrain[int(slot)];
    float scale = entry.y / u_metre;
    vec3 weights = cliffPlanes(n, face);
    vec4 stone = vec4(0.0);
    vec3 orm = vec3(0.0), mapped = vec3(0.0);
    for (int axis = 0; axis < 3; axis++) {
        float weight = weights[axis];
        if (weight == 0.0) continue;
        vec2 uv = groundPlane(world, n, axis) * scale + (axis == 1 ? CLIFF_Y_OFFSET : vec2(0.0));
        mat2 grad = mat2(groundPlane(wx, n, axis), groundPlane(wy, n, axis)) * scale;
        float blend;
        vec2 xy;
        stone += weight * cliffPigment(vec3(uv, entry.x), grad, blend);
        orm += weight * cliffFinish(vec3(uv, entry.x), grad, blend, xy) * vec3(1.0, entry.zw);
        if (u_normalMaps > .5) mapped += weight * groundNormal(n, xy, axis);
    }
    // On a sloping river the extended water plane can run through a dry
    // buttress. Carry the wall's colour across the joint above the splash zone.
    float wall = bankProfile.y < 0.0 ? (1.0 - smoothstep(.24, 1.15, bankProfile.z)) * smoothstep(.03, .48, foot) : 0.0;
    foot = max(foot, 2.35 * wall);
    weatherCliff(p, n.z, foot, rim, .5, 1.0, cliffDeposits(float(family)), cliff.faults,
          stone.a, orm.r, stone.rgb, orm.g);
    if (bankProfile.y < 0.0) {
        if (family == int(DESERT_FAMILY)) stone.rgb *= mix(vec3(1.0), authoredPigmentGain(SANDSTONE_WALL), wall);
        stone.rgb *= mix(.43, 1.0, smoothstep(.04, 1.65, foot + .61 * (stone.a - .5)));
    }
    float exposure = heightFeather(bare * (1.0 - weights.z), stone.a, color.a);
    color = mix(color, stone, exposure);
    finish = mix(finish, orm, exposure);
    normal = normalize(mix(normal, side * (u_normalMaps > .5 ? normalize(mapped) : n), exposure));
}
#endif

// Project only the planes that contribute. Flat ground and vertical axis-aligned faces need a single sample set.
// Derive the footprint from world gradients so changes of projection and material never enter the derivatives.
vec4 projectedGround(vec3 n, vec3 face, vec3 wx, vec3 wy, out vec4 color, out vec3 orm, out vec3 normal, inout vec2 rain) {
#ifdef CRUST_PASS
    if (surface.w >= 0.0 && solidSlots.x > 0.0) {
        volcanic = 1.0;
        heat = magmaEmission(crust.heat, bankSlots.x > 0.0 ? bankHeat : 1.0);
        color = vec4(crust.albedo, crust.surface.r);
        orm = crustFinish();
        normal = crust.normal;
        return vec4(0.0);
    }
#endif
    float scale = texCoord.x;
    float up = n.z;
#ifdef SOIL_PASS
    if (!topOnly && texCoord.y >= 0.0) up = bankUp(n, face);
#endif
#if defined(SOIL_PASS) || defined(CRUST_PASS)
    if (surface.w < 0.0) {
        // Smooth normals carry the cap and the soil across neighbouring triangles. Use
        // the geometric slope only to choose the projection, never to cut the material.
        preparePalette(n);
        scale = 1.0 / u_boardScale.z;
    }
#endif
    int desertSlot = -1;
#ifdef SOIL_PASS
    // Mixed ground samples rock by layer. A helper invocation outside a thin triangle can
    // extrapolate the bank profile below zero and still supply a normal for specular filtering.
    cliff.exposed = vec4(surface.w >= 0.0 ? 1.0 : 0.0, 0.0, 0.0, 0.0);
    bool extra = !topOnly && surface.w < 0.0 && texCoord.x < 0.0 && cliff.extraWeight > 0.0;
    if (!topOnly && (surface.w < 0.0 ? texCoord.x < 0.0 && (extra || dot(cliff.rock, paletteCoverage) > 0.0)
                                     : bankProfile.y > 0.0 && texCoord.y >= 0.0)) {
        cliffStone(world / u_metre);
    }
    if (topOnly || texCoord.x >= 0.0) { groundFields = groundPatches(world / u_metre); }
    // A single non-volcanic bed can be fully covered by the gravel below. Keep the fields for beach
    // and biome overlays. Even snow's .12 m height offset cannot expose soil below -.16 - .12 m.
    gravelOnly = gravelBed() && bankProfile.y <= -1.0 && bankProfile.x <= GRAVEL_LINE && n.z >= GRAVEL_UP
          && surface.w >= 0.0 && texCoord.y >= 0.0 && int(round(tint.a)) != int(VOLCANO_FAMILY);
    if (gravelOnly) {
        color = vec4(0.0);
        orm = vec3(0.0);
        normal = n;
        return vec4(0.0);
    }
    // A stone below level zero still exposes its own grain above the basin floor.
    if (hasFloors && texCoord.y >= 0.0) {
        lowerCoverShare = sunkenShare(world / u_metre, n.z);
        // A flat, single-family hollow needs only its own material, even on a desert map.
        if (lowerCoverShare == 1.0 && surface.w >= 0.0 && n.z >= .87) {
            int id = int(round(tint.a));
            if (id >= 0 && id < 12 && u_floorLayers[id].x >= 0.0) {
                vec2 xy;
                color = levelLayer(u_floorLayers[id], wx.xy, wy.xy, orm, xy);
                normal = u_normalMaps > .5 ? normalize(groundNormal(n, xy, 2)) : n;
                lowerCoverShare = 0.0;
                return vec4(0.0);
            }
        }
    }
    if (hasDesert && (topOnly || n.z > .25)) {
        int slot = int(u_desertSlot);
        vec4 ground = u_terrain[slot];
        if (surface.w >= 0.0 ? surface.w == ground.x
              : dot(paletteCoverage, vec4(equal(paletteSlots, ivec4(slot)))) > 0.0
              || (extra && cliff.extraDesert)) {
            desertSlot = slot;
            vec2 basis = vec2(1, -1) / u_metre;
            sampleDesert(ground, groundFields, mat2(wx.xy * basis, wy.xy * basis));
        }
    }
#endif
    // Single-layer tops bypass the wall and palette loops entirely.
    bool stone = texCoord.y < 0.0;
    if (surface.w >= 0.0 && (topOnly || (up >= .87 && !stone))) {
        vec2 uvScale = vec2(scale, -scale);
        vec2 xy;
        orm = groundLayer(world.xy * uvScale, mat2(wx.xy * uvScale, wy.xy * uvScale), color, xy, desertSlot, true);
        normal = u_normalMaps > .5 ? normalize(groundNormal(n, xy, 2)) : n;
        return vec4(0.0);
    }
    // The underside of a rock shelf needs the horizontal projection too.
    float top = topOnly ? 1.0 : smoothstep(.25, .87, abs(up));
    vec2 axes = n.xy * n.xy;
    axes *= axes;
    float side = axes.x / max(axes.x + axes.y, .00001);
    vec3 weights = vec3((1.0 - top) * side, (1.0 - top) * (1.0 - side), top);
    vec3 point = world;
    mat3 frame = mat3(1.0);
    vec3 planes = n;
#ifdef SOIL_PASS
    if (!topOnly && bankProfile.y > 0.0 && texCoord.x < 0.0) {
        // Bias the projection away from the edge of a fold without turning its cover into turf.
        weights = mix(weights, cliffPlanes(n, face), cliffExposure());
    }
#endif
    if (stone) {
        // Turn the whole stone projection together, including the footprint and the normal maps.
#ifdef STONE_TURN
        vec2 turn = stoneTurn;
#else
        float strike = 31.0 * scale * u_boardScale.z;
        vec2 turn = vec2(cos(strike), sin(strike));
#endif
        float dip = .6 * sin(14.0 * scale * u_boardScale.z);
        vec2 tilt = vec2(cos(dip), sin(dip));
        frame = mat3(turn.x, -turn.y * tilt.x, turn.y * tilt.y,
                     turn.y, turn.x * tilt.x, -turn.x * tilt.y, 0.0, tilt.y, tilt.x);
        point = frame * world;
        wx = frame * wx;
        wy = frame * wy;
        // A rounded edge can borrow a steep normal from a neighbour. Weight the grain by the
        // actual plane of the facet as well so it cannot stretch down the side of a chip.
#ifdef SOIL_PASS
        planes = frame * normalize(mix(face, n, .82));
        weights = cliffPlanes(planes, frame * face);
#else
        planes = frame * normalize(mix(face, n, .36));
        weights = max(abs(planes) - .26, 0.0);
        weights *= weights;
        weights /= weights.x + weights.y + weights.z;
#endif
        n = frame * n;
    }
    vec4 turf = vec4(0.0);
    color = vec4(0.0);
    orm = vec3(0.0);
    normal = vec3(0.0);
#ifdef SOIL_PASS
    int projections = extra ? 6 : 3;
#else
    const int projections = 3;
#endif
    // Only three- and four-way contacts need the second trip through the projections.
    // Reuse the same footprint and weight every channel, including rain, turf and emission.
    for (int plane = topOnly ? 2 : 0; plane < projections; plane++) {
        int axis = plane < 3 ? plane : plane - 3;
        float amount = weights[axis];
#ifdef SOIL_PASS
        if (extra) {
            if (plane == 3) {
                ivec4 ids = terrainFamilies(int(-1.0 - surface.w));
                prepareCliffPair(ids, n, world / u_metre, cliff.extraShares);
                cliff.gradient = 1.0;
            }
            amount *= plane < 3 ? 1.0 - cliff.extraWeight : cliff.extraWeight;
        }
#endif
        if (amount == 0.0) { continue; }
        vec2 p = groundPlane(point, planes, axis) * scale;
        mat2 grad = mat2(groundPlane(wx, planes, axis), groundPlane(wy, planes, axis)) * scale;
        vec2 shift = groundShift(axis);
        vec4 pigment;
        vec3 finish;
        vec2 xy;
        float solid = 0.0;
        if (surface.w < 0.0) {
            vec2 layerRain;
            turf += amount * mixedGround(p, axis, grad, pigment, finish, xy, layerRain, amount, solid,
                  axis == 2 ? desertSlot : -1);
            rain += amount * layerRain;
        } else {
            finish = groundLayer(p + shift, grad, pigment, xy, axis == 2 ? desertSlot : -1, axis == 2);
        }
        color += amount * pigment;
        orm += amount * finish;
        if (u_normalMaps > .5) {
            vec3 mapped = groundNormal(n, xy, axis);
#ifdef CRUST_PASS
            if (solid > 0.0) { mapped = mix(mapped, crust.normal, solid); }
#endif
            normal += amount * mapped;
        }
    }
    normal = u_normalMaps > .5 ? normalize(normal) : n;
    if (stone) {
        normal = normal * frame;
        stoneWeathering(point / u_boardScale.z, up, color, orm);
    }
    return turf;
}

#endif
#ifndef CAMERA_DEPTH
layout(location=0) out vec4 outColor;
#ifdef FADE_PASS
layout(early_fragment_tests) in;
uint outID;
#else
layout(location=1) out uint outID;
#endif
#endif
#endif
#if !defined(IMPOSTOR_PASS) && !defined(OPAQUE_GROUND)
// Alpha lies in a UNORM channel. Avoid driver-dependent filtering precision right at the coverage threshold.
float coverageAt(vec2 uv, int layer, int level) {
    ivec2 size = textureSize(u_albedo, level).xy;
    vec2 p = (clampedUV() ? clamp(uv, 0.0, 1.0) : fract(uv)) * vec2(size) - 0.5;
    vec2 f = fract(p);
    // Only one texel can straddle either edge after fract. Avoid per-lane integer division.
    ivec2 a = ivec2(floor(p));
    ivec2 b = a + 1;
    if (clampedUV()) {
        a = max(a, ivec2(0));
        b = min(b, size - 1);
    } else {
        a += size * ivec2(lessThan(a, ivec2(0)));
        b -= size * ivec2(equal(b, size));
    }
    float tl = texelFetch(u_albedo, ivec3(a, layer), level).a;
    float tr = texelFetch(u_albedo, ivec3(b.x, a.y, layer), level).a;
    float bl = texelFetch(u_albedo, ivec3(a.x, b.y, layer), level).a;
    float br = texelFetch(u_albedo, ivec3(b, layer), level).a;
    return mix(mix(tl, tr, f.x), mix(bl, br, f.x), f.y);
}

void rejectCutout(vec4 base, float lod) {
    // A fade material adds one to its cutoff. The camera prepass must agree with the visible solid pass
    // or a depth-only texel can hide the background and leave a hole in the ID buffer. Shadows keep the file cutoff.
    bool fade = surface.z > 1.0;
    float cutoff = fade ? surface.z - 1.0 : surface.z;
#ifdef FADE_PASS
    // The solid pass already owns all samples at equal depth. Match GpuCutoutFade's lower bound.
    cutoff = .02;
#elif defined(THIN_LIGHTING) || defined(CAMERA_DEPTH)
    if (fade) { cutoff = mix(.98, cutoff, smoothstep(1.0, 4.0, lod)); }
#endif
    float alpha = base.a;
    if (abs(alpha - cutoff) < 0.01) {
        int last = int(log2(float(textureSize(u_albedo, 0).x)));
        int level = min(int(lod), last);
        alpha = coverageAt(texCoord, int(surface.w), level);
        if (level < last && fract(lod) != 0.0) {
            alpha = mix(alpha, coverageAt(texCoord, int(surface.w), level + 1), fract(lod));
        }
        alpha *= tint.a;
    }
    if (alpha < cutoff) { discard; }
}
#endif
#if defined(THIN_LIGHTING)
// VulkanBoardSession selects a contiguous draw range. Terrain and projected stones stay in range 0.
layout(constant_id=0) const int meshRange = 0;
layout(constant_id=1) const bool editorCard = false;
#else
const int meshRange = 0;
const bool editorCard = false;
#endif
const bool foliageOnly = meshRange >= 2;
const bool plainFoliage = meshRange == 3;

void main() {
#ifdef SOIL_PASS
    // Top draws contain dry ground only. Fold out shore, submersion and wall shading at pipeline creation.
    bankProfile = profileData;
    if (topOnly) { bankProfile.y = 0.0; }
    else if (!hasShore) { bankProfile.y = max(0.0, bankProfile.y); }
#endif
#ifdef IMPOSTOR_PASS
    // The selected frame can differ between neighbouring pixels. Its gradients come from the continuous quad.
    vec2 du, dv;
    vec3 frameView;
    vec3 uv = vec3(impostorUV(du, dv, frameView), surface.w);
    vec4 base = textureGrad(u_albedo, uv, du, dv);
    if (base.a <= (surface.z > 0.0 ? surface.z : 0.5)) { discard; }
    levelDissolve(u_detailTime);

    // The coverage-weighted normal and signed depth use precisely the same samples as the leaf alpha.
    vec4 shape = textureGrad(u_finish, uv, du, dv);
    float along = .5 + (shape.a - 128.0 / 255.0) / base.a;
    vec4 point = vec4(world + impostorOffset(frameView, along), 1.0);
    vec4 clip = u_view * point;
    gl_FragDepth = min(gl_FragCoord.z, clip.z / clip.w);
#ifdef CAMERA_DEPTH
    gl_FragDepth = occluderDepth(gl_FragDepth);
#endif
    lightPosition = vec3(dot(u_light[0], point), dot(u_light[1], point), dot(u_light[2], point));
    vec3 V = towardEye(point.xyz);
    vec3 meanNormal = (shape.xyz * 255.0 - 128.0) / (127.0 * base.a);
    float coherence = min(1.0, length(meanNormal));
    vec3 N = coherence > 1e-5 ? impostorNormal(meanNormal) : normalize(direction);
    if (dot(N, V) < 0.0) { N = -N; }
    vec3 face = N;
    // The colour plane contains vertex light and coverage. The mesh address selects a real material
    // at the current palette's layer. Look it up discretely, filtering pigment only on the original map.
    ivec2 cells = textureSize(u_albedo, 0).xy / 2;
    ivec2 cell = clamp(ivec2(uv.xy * cells), ivec2(0), cells - 1);
    int table = int(surface.x) * 4;
    int address = int(intBitsToFloat(u_surfaceData[table + 4 + cell.y * cells.x + cell.x])) - 1;
    int side = textureSize(sampler2DArray(albedoMap, meshFilter), 0).x;
    int pointID = max(address, 0);
    float layer = intBitsToFloat(u_surfaceData[table + pointID / (side * side)]);
    vec2 leafUV = (vec2(pointID % side, (pointID / side) % side) + .5) / float(side);
    // A filtered silhouette can extend beyond the last covered sample. Use the plant's mean there.
    float lod = address < 0 ? 9.0 : clamp(3.25 + log2(max(length(du * cells), length(dv * cells))), 3.0, 8.0);
    base.rgb *= textureLod(sampler2DArray(albedoMap, meshFilter), vec3(leafUV, abs(layer) - 1.0), lod).rgb;
    if (layer < 0.0) { base.rgb = snowOnSpray(base.rgb, N.z); }
    base.rgb *= mix(crownPigment(v_impostorTree.xy), vec3(1.0), tint.g);
    // Unresolved sprays reach unit roughness in branchSurface. Using the baked leaf finish here
    // restores sharp glints at the switch. Keep bark and snow at their solid finish (tint.g).
    vec3 orm = vec3(tint.r, 1.0 - .1 * tint.g, 0.0);
    float variance = 1.0 - coherence;
#else
    vec3 uv = vec3(texCoord, surface.w - (clampedUV() ? .5 : 0.0));
    // Pick the same footprint for all maps before the cutout branch. Implicit trilinear LOD
    // approximations on different devices otherwise change which leaf texels pass the cutoff.
    vec2 texels = texCoord * vec2(textureSize(u_albedo, 0).xy);
    vec2 dx = dFdx(texels), dy = dFdy(texels);
    float footprint = max(dot(dx, dx), dot(dy, dy));
    float lod = 0.5 * log2(max(1.0, footprint));
    // A card is one spray on a larger atlas. The last mips average in empty margins and neighbouring
    // plants. Keep the same footprint in colour, depth and shadows until the directional quad takes over.
    if (surface.z > 0.0 && (surface.y == -2.0 || surface.y == -3.0)) { lod = min(lod, 4.5); }
    float burned = 0.0;
#ifdef ROAD_PASS
    const bool mixed = false, coat = true;
    float roadOpacity, roadWater, roadResponse;
#else
    bool mixed = meshRange == 0 && surface.w < 0.0;
#ifdef SHADOW_PASS
    bool coat = surface.z < 0.0;
#else
    const bool coat = false;
#endif
#endif
    vec4 base;
    bool earlyCutout = false;
#ifdef SHADOW_PASS
#ifdef CAMERA_DEPTH
    levelDissolve(u_detailTime);
    if (!mixed && surface.y == -10.0) { discard; }
    gl_FragDepth = occluderDepth(gl_FragCoord.z);
#endif
    if (mixed || surface.z == 0.0) { return; }
    if (!coat) { base = modelSample(albedoMap, uv, lod) * tint; }
#else
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec3 V = towardEye(world);
    vec3 wx = dFdx(world), wy = dFdy(world);
#ifdef SOIL_PASS
    float border = min(bankProfile.x, bankProfile.z - .48);
    float borderDx = dFdx(border), borderDy = dFdy(border);
    // Rock profiles measure height above the moving stream. Reconstruct its grade from
    // the same local waterline, independently of the slope of the rock itself.
    float waterZ = world.z - bankProfile.x * u_metre;
    vec3 waterPlane = cross(vec3(wx.xy, dFdx(waterZ)), vec3(wy.xy, dFdy(waterZ)));
    // Near vertical rock the footprint in XY degenerates. Keep water height rounding
    // from turning one face into a speckled patch of alternating dry and soaked pixels.
    float waterArea = max(abs(waterPlane.z), .28 * length(cross(wx, wy)));
    float rush = smoothstep(.20, .78, length(waterPlane.xy) / max(1.e-9, waterArea));
#endif
    vec3 face = visibleFace(wx, wy, V);
    vec3 slopeNormal = normalize(direction);
    vec3 N = slopeNormal;
#ifdef THIN_LIGHTING
    // The branch plane supplies UV gradients and coverage. Its winding is unrelated to the foliage normal.
    bool canopy = canopyCard();
    bool branch = canopy && surface.y == -2.0 && surface.z > 0.0;
    if (canopy) { face = dot(N, V) < 0.0 ? -N : N; }
#endif
    float side = dot(N, face) < 0.0 ? -1.0 : 1.0;
    vec3 orm;
    vec3 emission = vec3(0.0);
#ifdef ROAD_PASS
    const bool projected = false;
    float layer = -1.0 - surface.z;
    int tag = int(round(fract(layer) * 64.0));
    vec4 mask = roadMask(vec3(tint.xy, floor(layer)), surface.y);
    // Differentiate the continuous slab phase before unwrapping it. This keeps the mip and tangent
    // frame stable at the join between two slab periods, including when a section curves.
    vec2 phase = (mask.rg * 255.0 - 128.0) / 127.0;
    vec2 turn = vec2(-phase.y, phase.x) / (6.2831853 * max(dot(phase, phase), .0001));
    vec2 slabX = vec2(dFdx(mask.b), dot(turn, dFdx(phase)));
    vec2 slabY = vec2(dFdy(mask.b), dot(turn, dFdy(phase)));
    if ((tag & 15) == 0) {
        uv.xy = vec2(mask.b, dot(phase, phase) > .000001 ? atan(phase.y, phase.x) / 6.2831853 : 0.0);
        du = slabX;
        dv = slabY;
        float size = float(textureSize(u_albedo, 0).x);
        lod = .5 * log2(max(1.0, max(dot(du, du), dot(dv, dv)) * size * size));
    }
    vec3 anchored = uv;
#else
    bool projected = projectedOnly || topOnly || (meshRange == 0 && (mixed || surface.x < 0.0));
#endif
#ifdef THIN_LIGHTING
    bool tunnel = !foliageOnly && !projected && surface.y == 2.0;
#else
    const bool tunnel = false;
#endif
#ifdef PORTAL_LIGHTING
    if (!foliageOnly) { portalDaylight(wx, wy); }
#endif
    // Opaque Classic magma uses the same animated atlas as the translucent pools in glass.frag.
    if (!projected && meshRange == 0 && surface.y == 1.75) {
        float span = tint.z - 6.0 / float(textureSize(u_albedo, 0).x);
        uv.xy = tint.xy + (fract(texCoord) - .5) * span;
        vec3 lava = modelSample(albedoMap, uv, max(0.0, lod + log2(span))).rgb;
        vec3 lit = boardSurface(lava * toLinear(vec3(.35)), shadingNormal(N, face, V), face, V, .5, 0.0, 1.0, 0.0);
        outColor = vec4(toDisplay(exposed(lit + lava * toLinear(vec3(.65)))), 1.0);
        outID = objectID;
        return;
    }
    // Ultra-sublevels absorb even grazing reflections, with the same pick and depth as a solid hex.
    if (!projectedOnly && !topOnly && meshRange == 0 && !coat && surface.y == -12.0) {
        outColor = vec4(0.0, 0.0, 0.0, 1.0);
        outID = objectID;
        return;
    }
    // Opaque low-altitude sky occupies the hex. Only SPACE leaves the far plane exposed.
    if (!projectedOnly && !topOnly && meshRange == 0 && !coat && surface.y == -10.0) {
        float skyPixel = max(length(du), length(dv));
        vec3 sky = backdropClouds(texCoord, skyPixel, normalize(-u_light[2].xyz));
        outColor = vec4(toDisplay(exposed(sky)), 1.0);
        outID = objectID;
        return;
    }
    vec2 rain = vec2(0.0);
#ifdef CRUST_PASS
    prepareCrust(slopeNormal, V);
#endif
    vec4 turf = vec4(0.0);
    float surfaceOcclusion = abs(texCoord.y);
    if (projected) {
        if (texCoord.y < 0.0) {
            // A narrow chipped face can share both its edges with much larger planes. Keep the
            // projection close to its own slope where interpolated normals would smear the grain.
            float alignment = dot(face, slopeNormal);
            slopeNormal = normalize(mix(face, slopeNormal, smoothstep(-.20, 1.0, alignment)));
            side = 1.0;
        }
        shadowOffset = terrainShadowOffset(face);
        pixelMetres = sqrt(max(dot(wx, wx), dot(wy, wy))) / u_boardScale.z;
        if (!mixed && u_wetness > 0.0) { rain = rainResponse(int(round(tint.a))); }
        if (!projectedOnly && !topOnly && !mixed && tint.r < 0.0) {
            // VulkanScene.slabPoint keeps the same rim direction across each cast wall's facets.
            float metre = u_boardScale.z;
            ConcretePanel panel = concretePanel(world / metre, wx / metre, wy / metre, vec2(cos(tint.b), sin(tint.b)),
                  -1.0 - tint.r, tint.g, u_boardScale.y / metre, 1.0 / (texCoord.x * metre), texCoord.y, vec2(du.y, dv.y), slopeNormal.z);
            vec2 xy;
            orm = groundLayer(panel.uv, panel.gradient, base, xy, -1, false);
            base.rgb *= panel.shade;
            surfaceOcclusion = panel.occlusion;
            if (u_normalMaps > .5) {
                xy = xy * 2.0 - 1.0;
                vec3 scan = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
                N = concreteNormal(panel.tangent, slopeNormal, scan + vec3(panel.bevel, 0.0));
            }
        } else {
            turf = projectedGround(slopeNormal, face, wx, wy, base, orm, N, rain);
            // Single projections carry linear pigment. Palettes use the same channels for material weights.
            if (!mixed && tint.g >= 0.0) { base.rgb *= tint.rgb; }
        }
    } else
    {
#if defined(THIN_LIGHTING)
        // Keep helper lanes alive through the final mapped normal derivatives when filtering is enabled.
        earlyCutout = foliageOnly && surface.z > 0.0 && u_specularAA < .5;
        if (earlyCutout) {
            base = modelSample(albedoMap, uv, lod) * tint;
            rejectCutout(base, lod);
        }
#endif
        vec2 xy;
        vec3 tangent, bitangent;
#if defined(THIN_LIGHTING) || defined(ROAD_PASS)
        vec2 stemSlope = vec2(0.0);
        vec4 fittings = vec4(0.0);
        float aperture = 1.0;
        if (!plainFoliage && surface.x >= 16777216.0) {
            int at = int(surface.x - 16777216.0);
            if ((int(materialVector(at + 12).w) & 4) != 0) { fittings = materialVector(at + 16); }
        }
#ifndef ROAD_PASS
        if (fittings.x == 3.0) {
            // One circuit of tread follows the strip on the tyre. Differentiate before wrapping.
            uv.xy = vec2(.04 + fract(texCoord.y) * fittings.w, fittings.y + texCoord.x * fittings.z);
            du = du.yx * fittings.wz;
            dv = dv.yx * fittings.wz;
            float size = float(textureSize(u_albedo, 0).x);
            lod = .5 * log2(max(1.0, max(dot(du, du), dot(dv, dv)) * size * size));
        } else if (fittings.x == 25.0) {
            // The steel grain repeats within the fixed door and warning plate layout.
            uv.xy *= fittings.w;
            lod = max(0.0, lod + log2(fittings.w));
        }
#endif
#endif
        bool mapped = u_normalMaps > .5 && modelFrame(N, wx, wy, du, dv, tangent, bitangent);
#if (defined(THIN_LIGHTING) || defined(ROAD_PASS))
        // Move the material together. The coat mask, silhouette coverage and world-space damage stay fixed.
        // Cutouts reserve alpha for coverage. Opaque models and road coats can carry relief.
        if (mapped && u_parallax > .5 && surface.z <= 0.0 && uv.z < u_reliefLayers) {
            vec4 relief = materialVector(4 * int(uv.z));
            uv.xy += modelParallax(uv, relief, V, tangent, bitangent, N, du, dv);
        }
#endif
        if (!earlyCutout) {
            base = modelSample(albedoMap, uv, lod);
#if defined(THIN_LIGHTING) || defined(ROAD_PASS)
            if (fittings.x > 0.0) {
                float aa = max(.0004, max(length(du), length(dv)) * .83);
#ifdef ROAD_PASS
                aperture = colonySlab(fittings.yzw, anchored.xy, aa, base.rgb);
#else
                if (fittings.x == 27.0) { stemSlope = cactusSkin(fittings.yzw, texCoord, du, dv, base.rgb); }
                else if (fittings.x >= 11.0) { aperture = installation(fittings, fract(texCoord), aa, base); }
                else { base = fittedFinish(fittings, texCoord, aa, base); }
#endif
            }
#endif
#if defined(THIN_LIGHTING) && !defined(IMPOSTOR_PASS)
            if (!plainFoliage && surface.x >= 16777216.0) { base = modelPaint(int(surface.x - 16777216.0), base); }
            else
#endif
            if (!coat && !tunnel) { base *= tint; }
        }
#ifdef ROAD_PASS
        int factors = int(surface.x);
        vec2 finish = vec2(factors >> 12, factors & 4095) / 4095.0;
#else
        vec2 finish = surface.xy;
        // Classic art uses its original UVs and shares only the elevation cue with projected terrain.
        if (meshRange == 0 && surface.y == 1.25) {
            finish.y = 0.0;
            base.rgb = levelGrade(base.rgb, world.z / u_boardScale.y);
        }
#ifdef THIN_LIGHTING
        if (tunnel || surface.y >= 16777216.0) { finish.y = 0.0; }
#endif
#ifdef CRYSTAL_PASS
        if (ruby()) { finish.y = 0.0; }
#endif
#endif
#if (defined(THIN_LIGHTING) || defined(ROAD_PASS))
        // Ordinary coats use at most 24 bits for their finish. Paint and lights reference four aligned vectors.
        if (!plainFoliage && surface.x >= 16777216.0) {
            emission = materialEmission(int(surface.x - 16777216.0), uv.xy, lod, dot(face, V), base.rgb, finish) * aperture;
        }
#endif
        float finishLod = lod;
#ifdef THIN_LIGHTING
        if (branch) { finishLod += BRANCH_DETAIL_BIAS; }
#endif
        orm = materialAt(uv, finishLod, mat2(0.0), false, xy);
#ifdef THIN_LIGHTING
        if (canopy) {
            if (branch) { orm.b = -orm.b; }
            else { orm.gb = vec2(1.0, 0.0); }
        } else if (scatteringModel()) {
            orm.gb *= vec2(finish.x, -1.0);
        } else
#endif
        { orm.gb *= finish; }
#ifdef ROAD_PASS
        vec2 metres = vec2(world.x, -world.y) / u_boardScale.z;
        float pixel = max(max(length(wx.xy), length(wy.xy)) / u_boardScale.z, .00001);
        vec3 bump;
        // Anchor cutouts to the unshifted height so changing parallax never changes depth or IDs.
        float grain = all(equal(uv.xy, anchored.xy)) ? base.a : textureLod(u_albedo, anchored, lod).a;
        roadOpacity = roadCoat(mask, tag, metres, pixel, anchored, lod, grain, base, orm, bump, roadWater, roadResponse);
        if (surfaceOwner > 0) { burned = brokenEnd(surfaceOwner, world.xy, metres, pixel, roadOpacity); }
#endif
        if (mapped) {
#ifdef ROAD_PASS
            xy = (xy * 255.0 - 128.0) / 127.0;
#else
            xy = xy * 2.0 - 1.0;
#endif
            vec3 detail = vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy))));
#ifdef ROAD_PASS
            detail.xy *= bump.z;
#elif defined(THIN_LIGHTING)
            if (branch) {
                // Match the signed 8-bit neutral (128) of the authored spray normals.
                detail = branchRelief((xy * 255.0 - 1.0) / 254.0, uv.xy, du, dv);
            } else if (fittings.x == 27.0) {
                detail = normalize(detail + vec3(stemSlope, 0.0));
            }
#endif
            N = normalize(mat3(tangent, bitangent, N) * detail);
        }
#ifdef ROAD_PASS
        // Rut walls and potholes come from the road profile, independently of the normal texture.
        N = normalize(N + vec3(bump.xy, 0.0));
#endif
    }
    N *= side;
    float film = 0.0;
    float damp = 0.0;
#ifdef SOIL_PASS
    // Resolve the original terrain family even when other layers blend into it.
    int layer = mixed ? int(u_terrain[int(-1.0 - surface.w) & 63].x) : int(surface.w);
    int flags = projected ? landFlags(layer) : 0;
    // Sample the tone fields once per pixel even where several families blend by height.
    if (!mixed && (flags & 1) != 0) { turf = vec4(base.rgb, 1.0); }
    ivec4 families = mixed ? terrainFamilies(int(-1.0 - surface.w)) : ivec4(int(round(tint.a)));
    if (!mixed) { coverShares = vec4(1.0, 0.0, 0.0, 0.0); }
    float desert = dot(coverShares, vec4(equal(families, ivec4(int(DESERT_FAMILY)))));
    float fungus = hasFungus ? dot(coverShares, vec4(equal(families, ivec4(int(FUNGUS_FAMILY))))) : 0.0;
    bool natural = projected;
#ifdef CRUST_PASS
    natural = natural && volcanic < .999;
#endif
    if (natural && (lowerCoverShare > 0.0 || (hasFungus && bankProfile.y >= 0.0))) {
        settleGround(families, mixed ? 4 : 1, fungus, slopeNormal, wx.xy, wy.xy, base, orm, N, turf);
    }
    if (natural && !topOnly && bankProfile.y > 0.0 && texCoord.y >= 0.0 && tint.r >= 0.0) {
        // Dense tropical cover reflects less light onto the shaded rock below it.
        float tropical = dot(coverShares, vec4(equal(families, ivec4(int(TROPICAL_FAMILY)))));
        groundReflectance = mix(GROUND_ALBEDO, TROPICAL_GROUND, tropical);
        float exposed = dot(cliff.exposed, vec4(1.0));
        if (exposed > 0.0) {
            vec2 deposits = vec2(0.0);
            for (int i = 0; i < 4; i++) {
                if (cliff.exposed[i] > 0.0) { deposits += cliff.exposed[i] * cliffDeposits(float(families[i])); }
            }
            deposits /= exposed;
            weatherCliff(world / u_metre, slopeNormal.z, bankProfile.z, bankProfile.x, bankProfile.y - 1.0,
                  exposed, deposits, cliff.faults, base.a, orm.r, base.rgb, orm.g);
        }
    }
    if (natural && desert > 0.0 && bankProfile.y > 0.0) {
        float abrasion = (1.0 - smoothstep(.15, 2.2, bankProfile.x)) * smoothstep(.45, .95, slopeNormal.z);
        vec3 rock = mix(SANDSTONE_WALL, vec3(1.14, 1.15, 1.13), abrasion);
        base.rgb *= mix(vec3(1.0), authoredPigmentGain(rock), desert * (1.0 - smoothstep(.76, .98, slopeNormal.z)));
    }
    // Extend the local cliff-foot and cap material onto the shelf. Only loose soil feeds gravel.
    vec2 bankFields = vec2(.5);
    float remainingTurf = 0.0;
    float earth = 0.0, sandstone = 0.0;
    int apron = -1;
    ivec2 pair = mixed ? dominantPair(coverShares) : ivec2(0, 1);
    float up = slopeNormal.z;
    bool weathered = bankProfile.y < 0.0 ? bankProfile.x > -1.0 : bankProfile.y == 0.0 || up > .75;
    if (natural && !gravelOnly && up >= .25 && texCoord.y >= 0.0) {
        int id = families[pair.x];
        bool mineral = mineralCap(id);
        bool exposed = bankProfile.y >= 0.0 || bankProfile.x > -.45;
        if (mineral && u_cliffLayers[id].y >= 0.0 && exposed) {
            apron = id;
        } else if (hasDesert && exposed && up > .35) {
            sandstone = desert;
            if (mixed && desert > 0.0) {
                // Fade the sandstone away at a transition to a different cap.
                vec4 competing = vec4(equal(families, ivec4(int(MARS_FAMILY))))
                      + vec4(equal(families, ivec4(int(VOLCANO_FAMILY))));
                sandstone *= 1.0 - smoothstep(.0, .5, dot(coverShares, competing));
            }
        }
        if (texCoord.x >= 0.0 && !mineral) {
            // An exposed shelf and its continuation inside a water hex share the same weathered rock.
            bool rocky = rockyTop(id) && exposed && bankProfile.y <= 0.0;
            bool foot = bankProfile.y == 0.0 && lowerCover.x > 0.0 && (bankProfile.x < 7.0 || bankProfile.z < 11.0);
            if ((rocky || foot)
                  && id < 12 && id != 4 && id != int(FUNGUS_FAMILY) && u_cliffLayers[id].z >= 0.0) {
                apron = id;
            } else if (u_gravelSlot >= 0.0 && up < .99 && bankProfile.z < (bankProfile.y > 0.0 ? 4.8 : 8.6)) {
                // Sandstone already sheds its own arid scree. Ordinary gravel belongs at the waterline.
                earth = dot(coverShares, vec4(lessThanEqual(families, ivec4(3))));
            }
        }
    }
    if (natural && !gravelOnly && (weathered || turf.a > 0.0 || earth > 0.0 || sandstone > 0.0 || apron >= 0)) {
        vec3 p = world / u_metre;
        vec3 fields = groundFields;
        bankFields = fields.xy;
        bool paving = (flags & 16) != 0 && !mixed && texCoord.y >= 0.0 && up > .96 && bankProfile.y == 0.0;
        float setback = (paving || turf.a > 0.0) && bankProfile.y == 0.0 ? foundationDistance(objectID, p.xy) : 2.0;
        float trampled = foundationWear(setback, p.xy);
        if (turf.a > 0.0) {
            mat2 grad = mat2(wx.xy * vec2(1, -1), wy.xy * vec2(1, -1)) / u_metre;
            float foot = exp(-bankProfile.z / (1.5 + 6.0 * fields.x));
            remainingTurf = grassSurface(p, grad, turf, slopeNormal, fields, foot, trampled, base, orm, N);
            vec2 canopy = woodlandCover(objectID, p, slopeNormal.z) * turf.a;
            if (canopy.x > 0.0) {
                // In the hollows this same forest floor already replaces the meadow at basin scale.
                // Under individual crowns bring its leaves and stems down to a four-metre patch.
                vec4 litter = u_floorLayers[0];
                litter.y *= 3.0;
                vec2 xy;
                vec3 finish;
                vec4 leaves = levelLayer(litter, wx.xy, wy.xy, finish, xy);
                float share = heightFeather(canopy.x, leaves.a, base.a);
                leaves.rgb *= 1.0 - .28 * canopy.y;
                base = mix(base, leaves, share);
                orm = mix(orm, finish, share);
                if (u_normalMaps > .5) { N = normalize(mix(N, groundNormal(slopeNormal, xy, 2), share)); }
            }
        }
        naturalGround(p, fields, slopeNormal, N, families, mixed ? 4 : 1, fungus, base, orm);
        if (paving) {
            // Recover the inward direction of the coping on the ground, independent of the screen axes.
            vec2 inward = vec2(wy.y * borderDx - wx.y * borderDy, wx.x * borderDy - wy.x * borderDx);
            inward *= sign(wx.x * wy.y - wx.y * wy.x) / max(length(inward), 1e-10);
            concreteYard(p.xy, setback, border, inward, base.rgb, orm, N);
        }
        if (setback < 1.65) {
            float contact = 1.0 - smoothstep(.015, .27, setback);
            float dirt = trampled * (.17 + .33 * fields.y);
            base.rgb *= (1.0 - .28 * contact) * (1.0 - dirt * vec3(.82, .93, 1.0));
            orm.r *= 1.0 - .38 * contact;
        }
        if (earth > 0.0 || sandstone > 0.0 || apron >= 0) {
            sandstone *= smoothstep(.25, .68, abs(face.z));
            bankDeposits(p, fields, sandstone, earth, apron, slopeNormal, side, wx.xy, wy.xy, base, orm, N);
        }
    }
    if (natural && !topOnly && texCoord.x >= 0.0 && bankProfile.y <= 0.0 && texCoord.y >= 0.0
          && !gravelOnly && slopeNormal.z < .88) {
        // Continue both sides of a terrain transition down the cut, in their ground proportions.
        vec4 firstColor = base;
        vec3 firstFinish = orm, firstNormal = N;
        cutBank(slopeNormal, face, wx, wy, side, families[pair.x], firstColor, firstFinish, firstNormal);
        float other = coverShares[pair.y];
        if (other > .01 && families[pair.x] != families[pair.y]) {
            cutBank(slopeNormal, face, wx, wy, side, families[pair.y], base, orm, N);
            other /= coverShares[pair.x] + other;
            firstColor = mix(firstColor, base, other);
            firstFinish = mix(firstFinish, orm, other);
            firstNormal = normalize(mix(firstNormal, N, other));
        }
        base = firstColor;
        orm = firstFinish;
        N = firstNormal;
    }
    // A common film of regolith settles on loose grains and exposed rocks.
    float lunar = 0.0;
    if (natural && !gravelOnly) {
        lunar = smoothstep(.16, .91, dot(coverShares, vec4(equal(families, ivec4(int(LUNAR_FAMILY))))));
        if (lunar > 0.0) {
            float dust = dot(base.rgb, vec3(.2126, .7152, .0722));
            float fines = smoothstep(.20, .80, dot(groundFields, vec3(.38, .08, .54)));
            vec3 regolith = vec3(1.060, 1.0, .910) * (dust * mix(.91, 1.42, fines));
            base.rgb = mix(base.rgb, regolith, .88 * lunar);
        }
    }
    float gravelCover = 0.0;
    // A washed bed follows the local water surface through a descent. Keep the material and its
    // normal fixed in world space as the current refracts them. Dry terrain skips both texture reads.
    float waterLine = u_boardScale.x / (BOARD_HEX.x * u_metre);
    // Volcanic banks expose their own dark debris. Only wash the other families with river gravel.
    float basalt = dot(coverShares, vec4(equal(families, ivec4(int(VOLCANO_FAMILY)))));
    // A snowy surface ends at the waterline even on a steep bank. Fading sediment to the dry
    // material there would expose white snow under the water. Rock faces have a separate tag.
    bool snowyBank = (flags & 4) != 0;
    // Submerged sediment spans the sloping sides of the channel. The shelf threshold alone
    // would trace the triangles of a deep pool in the refracted view.
    float settled = (1.0 - smoothstep(-1.6, -.22, bankProfile.x)) * smoothstep(.08, .37, slopeNormal.z);
    float bedUp = snowyBank ? 1.0 : mix(slopeNormal.z, GRAVEL_UP, settled);
    if (gravelBed() && bankProfile.x < max(.34, waterLine) && bedUp > .32 && basalt < 1.0) {
        // The main slot names a triangle's palette. Its actual contribution can fall to zero along a bank.
        float arid = 0.0;
        if (u_aridGravel.x >= 0.0) {
            arid = dot(tint, vec4(equal(families, ivec4(int(u_aridGravel.y))))) / max(dot(tint, vec4(1.0)), .00001);
        }
        vec2 xy;
        vec3 finish;
        vec4 stones = groundDeposit(arid >= 1.0 ? u_aridGravel.x : u_gravelSlot, 1.8, wx.xy, wy.xy, finish, xy);
        if (arid > 0.0 && arid < 1.0) {
            vec2 otherXY;
            vec3 otherFinish;
            vec4 other = groundDeposit(u_aridGravel.x, 1.8, wx.xy, wy.xy, otherFinish, otherXY);
            stones = mix(stones, other, arid);
            finish = mix(finish, otherFinish, arid);
            xy = mix(xy, otherXY, arid);
        }
        float sediment = snowyBank
              ? 1.0 - smoothstep(-.16, waterLine, bankProfile.x + .12 * (base.a - stones.a))
              : 1.0 - smoothstep(-.08, .34, bankProfile.x);
        float shoreBlend = 0.0;
        if (bankProfile.y >= -1.0 && !snowyBank && bankProfile.x > GRAVEL_LINE) {
            // Coarse bars reach up flatter banks. Fine turf survives in the intervening pockets.
            float drift = biomeNoise(world.xy / (u_metre * 1.65)) * .69 + .31 * stones.a;
            vec2 bank = bankSediment(bankProfile.x, .995 * waterLine, bankFields, drift);
            // Depth-zero bars keep turf further down the bank. Dry basins retain a softer strip of fines.
            float dry = desert + dot(coverShares, vec4(equal(families, ivec4(int(MARS_FAMILY)))));
            float grass = dot(coverShares, vec4(equal(families, ivec4(0))) +
                  vec4(equal(families, ivec4(int(TROPICAL_FAMILY)))));
            float shallow = bank.x + .5 * dry * (bank.y - bank.x) + grass * (bank.x * bank.x * bank.x - bank.x);
            float turfEdge = grass * smoothstep(.27, .67, .58 * drift + .42 * bankFields.x);
            // Keep gravel over the turf until the soil beneath it is exposed. Scouring by slope alone
            // can uncover a ribbon of grass between the gravel and the eroded bank.
            float bare = 1.0 - remainingTurf;
            float cut = grass * cutBank(slopeNormal.z) * bare * bare;
            shoreBlend = grass * (1.0 - smoothstep(-.12, .23, bankProfile.x));
            // The eroded face holds a mix of mud and pebbles where the wash reaches it.
            float line = bankProfile.x + .21 * (base.a - stones.a) + .25 * (drift - .5);
            float wet = 1.0 - smoothstep(-.105, .225, line);
            float bar = mix(bank.x, bank.x * bank.x * bank.x, turfEdge * cut) * (1.0 - cut * (.81 - .59 * wet));
            float channel = mix(sediment, bar, smoothstep(-.21, .03, bankProfile.x));
            sediment = mix(channel, shallow, clamp(2.0 * (bankProfile.y + 1.0), 0.0, 1.0));
        }
        float wash = sediment * smoothstep(.32, GRAVEL_UP, bedUp) * (1.0 - basalt);
        // Rapids scour the face clean. Loose stones gather on the flatter shelves.
        if (!gravelOnly && !snowyBank) { wash *= 1.0 - .82 * rush * (1.0 - settled); }
        float weight = materialWeights(vec4(1.0 - wash, wash, 0.0, 0.0), vec4(base.a, stones.a, 0.0, 0.0)).y;
        weight = mix(weight, wash, snowyBank ? .78 : max(.54 * shoreBlend, .78 * settled));
        base = mix(base, stones, weight);
        orm = mix(orm, finish, weight);
        if (u_normalMaps > .5) { N = normalize(mix(N, groundNormal(slopeNormal, xy, 2) * side, weight)); }
        gravelCover = weight;
    }
    if (natural && !gravelOnly && up > .7 && texCoord.y >= 0.0) {
        float sand = dot(coverShares, vec4(equal(families, ivec4(2))));
        if (sand > 0.0) {
            float dry = sand * (1.0 - gravelCover) * smoothstep(.7, .95, up);
            if (bankProfile.y < 0.0) { dry *= smoothstep(.0, .6, bankProfile.x); }
            vec2 slope = sandDrifts(world.xy / u_metre, groundFields, dry, pixelMetres, base.a, base.rgb);
            if (u_normalMaps > .5) { N = normalize(N + vec3(slope, 0.0) * side); }
        }
    }
    if (hasShore && natural && u_beachMaterial.x >= 0.0 && texCoord.y >= 0.0) {
        loadBeach(objectID);
        beachSurface(families, desert, gravelCover, slopeNormal, wx.xy, wy.xy, base, orm, N);
    }
    // Apply mud over the bank and carry a muddy natural deck's cover down its rim.
    if ((hasTundra && natural) || (hasBiomes && natural && (mixed || (flags & 2) != 0 || bankProfile.y != 0.0
          || (u_mudMaterial.x >= 0.0 && families.x != 4)))) {
        float sand = (flags & 8) != 0 ? 1.0 : 0.0;
        float mud = !mixed && tint.g < 0.0 ? 1.0 - smoothstep(.35,
              mix(1.3, 2.9, dot(groundFields.xy, vec2(.35, .65))), -1.0 - tint.g) : 0.0;
        vec3 p = world / u_metre;
        vec3 dx = wx / u_metre, dy = wy / u_metre;
        vec2 soil = soilSurface(p, dx, dy, slopeNormal, V, sand, families, mud, base, orm, N);
        if (mud > 0.0) { mudSurface(p.xy, dx.xy, dy.xy, slopeNormal, mud, base, orm, N, soil); }
        film = soil.x;
        damp = soil.y;
    }
    float meadow = turf.a;
    if (natural && bankProfile.y > 0.0 && texCoord.y >= 0.0 && tint.r >= 0.0) {
        float grass = dot(coverShares, vec4(equal(families, ivec4(0))));
        base.rgb *= bankTone(base.rgb, grass, meadow);
    }
#endif
#if defined(THIN_LIGHTING) && !defined(CRYSTAL_PASS)
    if (!projected && surface.y >= 16777216.0) { emission = fungalLight(uv.xy, lod, base.rgb, N, V); }
#endif
#ifdef CRUST_PASS
    volcanic = min(volcanic, 1.0);
    emission = heat;
#endif
#ifdef SOIL_PASS
    if (hasFungus && natural && fungus > 0.0) {
        // Scanned lichen lacks luminous tissue. Trace its relief and pale tips, leaving the low felt violet.
        // Colonies broaden uphill. Keep the shape in world space through changes of camera and daylight.
        float grade = clamp(world.z / u_levelHeight, -1.0, 1.0);
        float skin = .54 * base.a + .32 * groundFields.y + .14 * groundFields.x + .40 * base.g;
        float veins = smoothstep(.552, .616, skin + grade * .08) * smoothstep(-.85, -.10, grade);
        base.rgb *= mix(vec3(1.0), vec3(.50, 1.73, 1.13), fungus * veins);
        // Cliff faces carry isolated luminous growth. Follow the pale tips there so a solid
        // patch of light cannot hide the rock grain. The upper surface keeps its broader colonies.
        float veinLight = max(veins, smoothstep(.012, .16, base.g - base.r));
        float tips = .035 + .62 * smoothstep(.02, .23, base.g);
        veinLight *= mix(tips, 1.0, smoothstep(.65, .97, slopeNormal.z));
        emission += vec3(.0006, .0046, .0064) * (fungus * (.035 + veinLight));
    }
#endif
    // Only terrain and road coats receive ground marks. Use the continuous world gradients computed above
    // even at sparse tile boundaries, where adjacent fragments may sample different layers.
    if ((projected || coat) && (u_groundDamageSize.x > 0.0 || u_groundScorch.x > 0.0 || burned > 0.0)) {
        float exposed = 1.0;
#ifdef CRUST_PASS
        exposed -= volcanic;
#endif
#ifdef SOIL_PASS
        if (bankProfile.y < 0.0) { exposed *= smoothstep(-.25 * u_levelHeight, 0.0, bankProfile.x * u_metre); }
#endif
        if (slopeNormal.z > .35 && u_groundDamageSize.x > 0.0) {
            mat2 gradient = mat2(wx.xy * vec2(1, -1), wy.xy * vec2(1, -1));
            vec4 scar = groundDamageAt(world.xy, gradient) * exposed;
            vec3 substrate = base.rgb;
#ifdef SOIL_PASS
            if (scar.r > 0.0 && turf.a > .5 && u_mantleSlot >= 0.0) {
                vec4 soil = u_terrain[int(u_mantleSlot)];
                float scale = soil.y / u_metre;
                vec3 at = vec3(world.xy * vec2(scale, -scale), soil.x);
                substrate = patchRead(albedoMap, groundPatch(at), gradient * scale).rgb;
            }
#endif
            scarMaterial(scar, face, substrate, u_normalMaps, base.rgb, N, orm.r, orm.g);
            orm.b *= 1.0 - scar.r;
        }
        vec2 scorch = groundScorches(world.xy) * exposed;
        float severity = max(max(scorch.x, scorch.y), burned);
        if (severity > 0.0) {
            float top = smoothstep(.35, .65, face.z);
            float height = .5, referenceRoughness = .28, ao = 1.0;
            vec3 sites = SCORCH_SITES;
            vec2 detail = vec2(.5);
            float charLight = 1.0;
            if (top > 0.0 && u_boardScale.w >= 0.0) {
                vec4 entry = u_terrain[int(u_boardScale.w)];
                vec2 scale = vec2(entry.y, -entry.y) / u_boardScale.z;
                GroundPatch burn = groundPatch(vec3(world.xy * scale, entry.x));
                mat2 grad = mat2(wx.xy * scale, wy.xy * scale);
                vec4 reference = patchRead(albedoMap, burn, grad);
                vec4 referenceFinish = patchBlend(finishMap, burn, grad, true);
                // The large procedural pattern locates heat and fused ground. Follow its slopes with
                // the original one-metre scan at close range. Fade it out before the grain aliases.
                float pixel = max(length(wx.xy), length(wy.xy)) / u_boardScale.z;
                float close = 1.0 - smoothstep(.055, .20, pixel);
                if (close > 0.0) {
                    vec2 fine = vec2(entry.w, -entry.w) / u_boardScale.z;
                    GroundPatch soil = groundPatch(vec3(world.xy * fine, entry.z));
                    mat2 stepUV = mat2(wx.xy * fine, wy.xy * fine);
                    vec3 earth = patchRead(albedoMap, soil, stepUV).rgb;
                    vec4 grain = patchBlend(finishMap, soil, stepUV, true);
                    float light = dot(earth, vec3(.2126, .7152, .0722));
                    charLight = mix(1.0, clamp(3.1 * sqrt(light), .35, 1.85), close * top);
                    reference.rgb *= mix(1.0, charLight, .55);
                    referenceFinish.r *= mix(1.0, grain.r, .65 * close);
                    referenceFinish.ba += (grain.ba - .5) * close;
                }
                sites = mix(sites, scorchSites(reference.rgb, referenceFinish.g), top);
                height = mix(height, reference.a, top);
                referenceRoughness = sqrt(mix(.28 * .28, referenceFinish.g * referenceFinish.g, top));
                ao = mix(ao, referenceFinish.r, top);
                detail = referenceFinish.ba;
            }
            Scorched deposit = scorched(severity, sites, referenceRoughness, height);
            float amount = deposit.coverage;
            base.rgb = mix(base.rgb, charLight * deposit.albedo, amount);
            orm.r = mix(orm.r, ao, amount);
            orm.g = sqrt(mix(orm.g * orm.g, deposit.roughness * deposit.roughness, amount));
            orm.b *= 1.0 - amount;
            if (u_normalMaps > .5) {
                vec3 bump = groundNormal(face, mix(vec2(.5), detail, deposit.detail), 2);
                N = normalize(mix(N, normalize(bump), amount * smoothstep(.12, .75, severity) * top));
            }
            float heat = u_groundScorch.y;
            emission += amount * smoothstep(.78, .97, scorch.x) * top * (1.0 - smoothstep(.04, .12, height))
                  * heat * heat * 1.1 * vec3(1.0, .12, .01);
        }
    }
#ifndef ROAD_PASS
    // The static road range receives ground marks above, never sparse structure damage.
    if (!foliageOnly && u_groundDamageSize.y > 0.0 && surfaceOwner != 0) {
        vec4 scar = surfaceDamage(gl_FrontFacing ? face : -face, wx, wy);
        vec3 substrate = base.rgb;
        scarMaterial(scar, face, substrate, u_normalMaps, base.rgb, N, orm.r, orm.g);
        orm.b *= 1.0 - scar.r;
        emission *= 1.0 - scar.r;
    }
#endif
    float absorption = 0.0;
#ifdef SOIL_PASS
    vec2 wash = vec2(0.0);
    if (bankProfile.y < 0.0) {
        float margin = .65 * waterLine;
        absorption = .65 * (1.0 - smoothstep(0.0, margin, bankProfile.x))
              * (1.0 - smoothstep(0.0, .20, damp));
    }
    if (hasShore && !topOnly && projected && texCoord.y < 0.0 && bankProfile.y > -1.5) {
        // Both sides of the clipped waterline store the height above the same local surface.
        // Water clings higher in recesses, with a narrow glossy film inside the damp fringe.
        float spray = bankProfile.y < 0.0 ? .68 + .16 * rush : 0.0;
        float height = bankProfile.x + .29 * (base.a - .5) - spray * (1.0 + .76 * (base.a - .5));
        absorption = max(absorption, .84 * (1.0 - smoothstep(.11, .51, height)));
        film = max(film, .69 * (1.0 - smoothstep(.04, .27, height)));
    }
    if (hasShore && u_wavePixels > 0.0 && bankProfile.y != 0.0 && bankProfile.y > -1.5 && !topOnly) {
        vec4 wetEdge = shoreWetting(world, bankProfile.y < 0.0 ? slopeNormal : face, bankProfile.xy, surfaceOwner, waterLine,
              max(length(wx), length(wy)) / u_metre, u_detail, N);
        // The beach dries out at its upper edge. Keep spray on the wall as the bank meets that shelf.
        if (bankProfile.y > 0.0 && texCoord.x < 0.0 && texCoord.y >= 0.0) {
            wetEdge *= 1.0 - bankShelf(slopeNormal.z);
        }
        absorption = max(absorption, wetEdge.x);
        film = max(film, wetEdge.y);
        wash = wetEdge.zw;
    }
#endif
    if (u_wetness > 0.0 && (projected || coat)) {
#ifdef ROAD_PASS
        rain = vec2(roadResponse, smoothstep(.2, .8, slopeNormal.z));
#endif
        float wet = u_wetness * rain.y;
#ifdef SOIL_PASS
        if (bankProfile.y < 0.0) { wet *= 1.0 - smoothstep(0.0, 1.0, -bankProfile.x); }
#endif
        float saturated, retention;
        float coating = rainCoating(wet, rain.x, damp, saturated, retention);
        // Use the continuous world footprint from before projection, cutout tests and the wetness branch.
        if (wet > 0.0 && face.z > .97) {
            vec2 p = world.xy / u_boardScale.x;
            vec2 dx = wx.xy / u_boardScale.x, dy = wy.xy / u_boardScale.x;
            float pixels = inversesqrt(max(1e-10, min(dot(dx, dx), dot(dy, dy))));
            float detail = clamp((pixels - 12.0) / 28.0, 0.0, 1.0);
            if (detail > 0.0) {
                float pool = rainPuddle(p, wet, rain.x);
#ifdef ROAD_PASS
                pool = max(pool, roadWater * smoothstep(.1, .8, wet));
#endif
                pool *= smoothstep(.97, .999, face.z) * detail;
                if (pool > 0.0) {
                    vec2 rings = rainRippleField(p, rainRippleDetail(dx, dy)).xy;
                    N = normalize(mix(N, normalize(vec3(rings, 1.0)), pool * retention));
                    coating = mix(coating, 1.0, pool);
                }
            }
        }
        film = max(film, coating * retention);
        absorption = max(absorption, groundAbsorption(wet * (1.0 - saturated), rain.x));
    }
#ifdef THIN_LIGHTING
    if (canopy) {
        // The envelope already averages many individual leaf normals. Snow retains its dry finish.
        float wet = surface.y == -2.0 ? u_wetness : 0.0;
        if (surface.y == -3.0) {
            // The winter sprig shares its summer silhouette. A light dusting clings to the darker
            // undersides, with thicker snow on the upper faces. Keep the veins visible in the coat.
            base.rgb = snowOnSpray(base.rgb, N.z);
        }
        absorption = .2 * wet;
        film = .15 * wet;
    }
#endif
    if (absorption > 0.0) { base.rgb = wetAlbedo(base.rgb, absorption); }
#ifdef SOIL_PASS
    // Sand remains visible through the running sheet. Stranded bubbles scatter
    // light above the wet grains and break up their otherwise continuous highlight.
    base.rgb = mix(base.rgb, base.rgb * vec3(.28, .93, .83) + vec3(.007, .091, .064), wash.x);
    base.rgb = mix(base.rgb, vec3(.78, .88, .87), wash.y);
    film *= 1.0 - .72 * wash.y;
#endif
    if (projected) {
        float gridWeight = smoothstep(.15, .35, face.z);
#ifdef SOIL_PASS
        if (bankProfile.y < 0.0) {
            gridWeight *= smoothstep(-.25 * u_levelHeight, 0.0, bankProfile.x * u_metre);
        }
#endif
#ifdef CRUST_PASS
        gridWeight *= 1.0 - volcanic;
#endif
        base.rgb *= mix(1.0, terrainGrid(world.xy / u_boardScale.x), gridWeight);
#ifdef CRUST_PASS
        vec3 ungraded = base.rgb;
#endif
        float level = world.z / u_boardScale.y;
#ifdef SOIL_PASS
        float dry = 1.0;
        if (bankProfile.y < 0.0) {
            // The bed follows the fractional stream level. Exposed ground above it
            // keeps its actual elevation across the join to the dry hex.
            float above = bankProfile.x * u_metre;
            level = max(level, (world.z - above + u_boardScale.x / BOARD_HEX.x) / u_levelHeight);
            dry = 1.0 - smoothstep(0.0, .25, -above / u_levelHeight);
        }
        float snow = (flags & 4) != 0 ? smoothstep(.45, .7, dot(base.rgb, vec3(.2126, .7152, .0722))) : 0.0;
        // Higher turf dries out. Dust also makes the lunar highlands paler than the low plains.
        float extraStops = .14 * meadow + .34 * lunar;
        vec3 graded = levelGrade(base.rgb, level, extraStops, dry);
        base.rgb = snow > 0.0 ? mix(graded, snowLevelGrade(base.rgb, level), snow) : graded;
        // Only the clipped bed receives the sediment and submerged colour treatment.
        if (hasShore && bankProfile.y < 0.0 && bankProfile.x < 0.0) {
            bedDepth = -bankProfile.x * u_metre / u_levelHeight;
            float grains = bankProfile.y < -1.75 ? 1.0 : gravelCover;
            base.rgb *= washedGravel(bedDepth, 1.0 - grains * (1.0 - .86 * rush));
        }
        if (hasShore && !topOnly && u_wavePixels > 0.0 && abs(bankProfile.y + 1.5) > .25) {
            waterLight(u_detail, face, wx, wy, bankProfile.xy);
        }
#else
        base.rgb = levelGrade(base.rgb, level);
#endif
#ifdef CRUST_PASS
        base.rgb = mix(base.rgb, ungraded, volcanic);
#endif
    }
#ifdef CRYSTAL_PASS
    bool traceRuby = ruby();
    if (traceRuby) {
        vec2 pixel = vec2(length(wx), length(wy));
        float gap;
        N = crystalPolish(N, face, min(pixel.x, pixel.y), gap);
        // Keep silhouette samples and helper quads. A closed prism hides the rest of its far side.
        traceRuby = dot(direction, V) > 0.0 || gap <= max(pixel.x, pixel.y);
    }
#endif
    N = shadingNormal(N, face, V);
    float variance = specularVariance(N);
#endif
#ifndef OPAQUE_GROUND
    if (coat) {
        if (any(lessThan(tint.zw, vec2(0.0))) || any(greaterThan(tint.zw, vec2(1.0)))) { discard; }
#ifdef ROAD_PASS
        if (roadOpacity <= 0.0 || (!blendRoad && roadOpacity < .5)) { discard; }
#else
        // A loose track's mask contains its whole working width. Only roadCoat resolves the gaps
        // in it. These films lie flush with their receiver and cast no shadow of their own.
        int finish = (int(round(fract(-1.0 - surface.z) * 64.0)) & 15) - 8;
        if (finish == -5 || finish == -7) { discard; }
        if (textureLod(u_mask, vec3(tint.xy, floor(-1.0 - surface.z)), 0.0).r < .5) { discard; }
#endif
    } else if (!mixed && surface.z > 0.0) {
        if (!earlyCutout) { rejectCutout(base, lod); }
    }
#if !defined(SHADOW_PASS) && !defined(ROAD_PASS)
    levelDissolve(u_detailTime);
#endif
#endif
#endif
#if !defined(SHADOW_PASS) && !defined(CAMERA_DEPTH)
#ifdef THIN_LIGHTING
    // Evaluate the leaf finish only on surviving fragments. Its UV footprint was taken before cutout.
    if (branch) {
        branchSurface(texCoord, du, dv, base.a, -orm.b, base.rgb, orm.g);
        base.rgb = materialReflectance(base.rgb);
    }
#endif
#ifdef IMPOSTOR_PASS
    // The atlas packs the solid fraction in green. Keep the same wet leaf response as the mesh.
    float leaves = 1.0 - tint.g;
    float wet = u_wetness * leaves;
    float film = .15 * wet;
#endif
    orm.g = mix(orm.g, .06, film);
    float rough = boardRoughness(clamp(orm.g, MIN_ROUGHNESS, 1.0), variance);
#ifdef IMPOSTOR_PASS
    vec3 L = normalize(-u_light[2].xyz);
    float NoL = max(dot(N, L), 0.0);
    vec3 f0 = vec3(mix(.04, .02037, film));
    vec3 diffuse = wetAlbedo(base.rgb, .2 * wet);
    vec3 specular = surfaceReflectance(N, L, V, rough, f0);
    // As in terrain-foliage.frag, widen the lobe of a texel averaging many different leaf directions.
    float wrap = 0.76 * clamp(5.0 * (1.0 - coherence), 0.0, 1.0);
    float wrapped = max(0.0, (dot(N, L) + wrap) / (1.0 + wrap));
    vec3 through = min(diffuse * (leaves * tint.a), max(1.0 - diffuse, vec3(0.0)));
    vec3 matte = diffuse * mix(NoL, wrapped, wrap) + through * max(0.0, -dot(N, L));
    vec2 localLight = screenVisibility(gl_FragDepth);
    contactVisibility = localLight.y;
    vec3 sunlight = sunlightAt(point.xyz);
    vec3 sun = ((1.0 - f0) * matte + specular) * coherence * directLight(sunlight, NoL);
    vec3 ground = groundBounce(sunlight, L);
    vec3 sky = shelteredSky(point.xyz, N, ground, environmentRadiance(N, 1.0, ground, u_illumination[1].rgb));
    // Match branch cards at full leaf coverage. Only the needles and leaves transmit ground bounce.
    float skyAccess = 1.0 - leaves * .15 * (1.0 - N.z);
    vec3 ambient = (sky * diffuse + ground * through) * (1.0 - f0);
    vec3 linear = sun + (skyAccess * ambient + f0 * sky) * (orm.r * localLight.x);
    if (surface.y >= 16777216.0 && address >= 0) { linear += fungalLight(leafUV, lod, base.rgb, N, V); }
#else
    // Fetch only for surviving fragments, after cutouts and LOD dithering. No implicit derivatives here.
    vec2 localLight = screenVisibility(gl_FragCoord.z);
    contactVisibility = localLight.y;
#ifdef SOIL_PASS
    if (projected) { terrainCavity = orm.r; }
#endif
    // Projected terrain carries independent microcavities. Model AO estimates the same shade as the screen.
    if (projected) { orm.r *= min(surfaceOcclusion, localLight.x); }
    else { skyOcclusion = localLight.x; }
    float metal = clamp(orm.b, 0.0, 1.0);
#ifdef THIN_LIGHTING
    if (canopy || scatteringModel()) {
        metal = orm.b;
    } else if (!foliageOnly && !projected && !coat && surface.y < 0.0) {
        // Doubled fabric at the hem transmits less sunlight. Filter the narrow band at distance.
        vec2 edge = min(texCoord, 1.0 - texCoord) * vec2(1.6, 1.0);
        vec2 pixel = max((abs(du) + abs(dv)) * vec2(1.6, 1.0), vec2(.0001));
        vec2 hem = clamp((.016 - edge) / pixel + .5, 0.0, 1.0) * min(.032 / pixel, 1.0);
        metal = surface.y * (1.0 - .72 * max(hem.x, hem.y));
    }
#endif
    vec3 linear = boardSurface(base.rgb, N, face, V, rough, metal, orm.r, film) + emission;
    if (!topOnly && projected && texCoord.y > 1.5) {
        float light = smoothstep(0.0, .9, texCoord.y - 2.0);
        linear *= light * light;
    }
#ifdef THIN_LIGHTING
    // Attenuate the whole lighting response once, including reflections at grazing angles.
    if (tunnel) { linear *= tint.r; }
#endif
#ifdef CRYSTAL_PASS
    if (traceRuby) { linear += .4 * crystalTransport(base.rgb, face, V, rough); }
#endif
#endif
#ifdef FADE_PASS
    outColor = vec4(exposed(linear) * base.a, base.a);
#else
    // The editor composites card cutouts later. Opaque materials may carry height in the same channel.
    outColor = vec4(toDisplay(exposed(linear)), editorCard && surface.z > 0.0 ? base.a : 1.0);
#endif
#ifdef ROAD_PASS
    if (blendRoad) { outColor.a = roadOpacity; }
#endif
    outID = objectID;
#endif
}
