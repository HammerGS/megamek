// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#define GROUND_NOISE(uv) textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0)

#ifdef SOIL_PASS
vec3 patchSurface(PatchView p, mat2 grad, out vec2 normal, bool mud) {
    vec3 finish;
    if (mud) {
        // Wet mud retains its full cavity shadow and mixes squared roughness with the soil below.
        finish = materialAt(p.uv, 0.0, p.turn * grad, true, normal);
        finish.y *= finish.y;
    } else {
        finish = groundFinish(p.uv, p.turn * grad, normal);
    }
    normal = (normal - .5) * p.turn + .5;
    return finish;
}

vec3 patchFinish(GroundPatch p, mat2 grad, out vec2 normal, bool mud) {
    vec2 a, b, c;
    vec3 finish = patchSurface(p.a, grad, a, mud) * p.weight.x
          + patchSurface(p.b, grad, b, mud) * p.weight.y + patchSurface(p.c, grad, c, mud) * p.weight.z;
    normal = mat3x2(a, b, c) * p.weight;
    return finish;
}

vec3 patchFinish(GroundPatch p, mat2 grad, out vec2 normal) {
    return patchFinish(p, grad, normal, false);
}

// The contour varies by up to .28 of a level. Keep dry plateaus and steep banks out
// of the transition, and save both noise samples below the first full sublevel.
float sunkenShare(vec3 world, float up) {
    if (world.z >= 0.0 || up <= .55) return 0.0;
    float slope = smoothstep(.55, .85, up);
    float depth = -world.z * u_metre / u_levelHeight;
    if (depth >= 1.0) return slope;
    float contour = .36 * (GROUND_NOISE(world.xy / 384.0 + .63).b - .5)
          + .2 * (GROUND_NOISE(world.xy / 128.0 + .29).g - .5);
    return smoothstep(.3, .72, contour + depth) * slope;
}

// Feather ground into the family's floor across a wider band than ordinary material contacts.
float floorRoleWeight(float ground, float floorHeight, float share) {
    float spread = .25 * 4.0 * share * (1.0 - share);
    float wa = 1.0 - share + ground * spread, wb = share + floorHeight * spread;
    float width = 1.6 * materialBlendWidth();
    float ka = max(wa - max(wa, wb) + width, 0.0), kb = max(wb - max(wa, wb) + width, 0.0);
    return kb / max(ka + kb, .00001);
}
#endif

// Use two overlapping scales for the broad color patches, plus fine detail and regional variation.
vec3 groundPatches(vec3 world) {
    vec3 broad = GROUND_NOISE(world.xy / 700.0).rgb;
    vec3 middle = GROUND_NOISE(world.xy / 430.0 + .19).rgb;
    vec3 region = GROUND_NOISE(world.xy / 2600.0 + .73).rgb;
    return vec3(broad.g * .6 + middle.b * .4, GROUND_NOISE(world.xy / 160.0 + .41).b, region.r);
}

// Exposed riverbank and near-water sediment, measured in metres above the local waterline.
// Break up the edge using the existing world fields while keeping both ends of the bank fixed.
vec2 bankSediment(float above, float margin, vec2 fields, float scatter) {
    float progress = clamp((margin - above) / max(margin - .01, .001), 0.0, 1.0);
    float sorting = .33 * fields.x + .26 * fields.y + .41 * scatter;
    float bar = smoothstep(.30, .71, sorting);
    progress += 1.94 * (bar - .5) * progress * (1.0 - progress);
    return vec2(progress, 1.0 - smoothstep(-.25, .05, above));
}

// Natural wear follows the existing relief, modulated by continuous world fields instead of repeated stamps.
// Channels are recesses, low grains, chipped edges and high grains. Loose/organic covers favour the height
// channels; stone favours cavities and normal-map edges.
vec4 terrainWear(vec3 fields, float height, float cavity, vec3 face, vec3 normal) {
    float exposure = smoothstep(.30, .67, fields.x * .65 + fields.z * .35);
    float abrasion = smoothstep(.32, .73, fields.y * .7 + fields.z * .3);
    float low = (1.0 - smoothstep(.24, .53, height)) * .75;
    float recess = max(low, clamp((1.0 - cavity) * 2.2, 0.0, 1.0));
    float high = smoothstep(.40, .65, height);
    float edge = clamp((1.0 - dot(face, normal)) * 5.0, 0.0, 1.0) * high;
    return vec4(recess * exposure, low * exposure, edge * abrasion, high * abrasion);
}

// Fraction of level turf worn down to bare soil before the two materials compete by height.
float wornTurf(float broad, float fine, float region, float up) {
    return .43 * smoothstep(.47, .73, broad * .28 + region * .36 + fine * .36) * smoothstep(.88, .98, up);
}

vec3 grassWeathering(vec4 wear) {
    // Soil in worn turf, straw-coloured tips.
    return vec3(.19, .12, .06) * mix(wear.z, wear.w, .74) - vec3(.19, .18, .14) * mix(wear.x, wear.y, .25);
}

vec3 fungalWeathering(vec4 wear) {
    // Mottled ageing tissue and pale raised skin.
    return vec3(.18, .13, .17) * mix(wear.z, wear.w, .65) - vec3(.15, .24, .17) * mix(wear.x, wear.y, .15);
}

vec3 desertWeathering(vec4 wear) {
    // Soft sandstone varnish in recesses and abraded plate edges.
    return vec3(.085, .08, .07) * wear.z - vec3(.20) * wear.x;
}

// Authored pigment-control deltas, calibrated once at the final albedo multiplication. Roughness keeps
// these original control strengths; changing pigment contrast must not change the physical surface response.
// Keep the softened desert baseline: the previous .30 darkening was too strong. These are visual material
// estimates, not simulated erosion or a second terrain layer. No new maps, geometry or sampling are needed.
vec3 materialWeathering(float familyId, vec4 wear, vec3 fields, float cavity) {
    vec3 recess, crest;
    vec2 grain;
    if (abs(familyId) < .5) { // Grass: soil in worn turf, straw-coloured tips.
        return grassWeathering(wear);
    } else if (abs(familyId - 1.0) < .5) { // Dirt: compacted pockets and dry, crumbling grains.
        recess = vec3(.21, .24, .27); crest = vec3(.18, .15, .09); grain = vec2(.15, .35);
    } else if (abs(familyId - 2.0) < .5) {
        return vec3(0.0); // SAND is a tile cover, not a theme. Only exposed substrate weathers.
    } else if (abs(familyId - 3.0) < .5) { // Rock: fissures and pale mineral edges.
        recess = vec3(.36, .34, .33); crest = vec3(.33, .32, .3); grain = vec2(.15, .41);
    } else if (abs(familyId - 4.0) < .5) {
        // Ground concrete collects a light, uneven film of grime, strongest in pores. Its height is a float finish,
        // not rocky relief: brightening its crests made false raised outlines across the pavement.
        float grime = smoothstep(.32, .70, fields.x * .5 + fields.y * .2 + fields.z * .3);
        float pores = smoothstep(.005, .08, 1.0 - cavity);
        return -vec3(.15, .135, .115) * grime * (.4 + .6 * pores);
    } else if (abs(familyId - 5.0) < .5) { // Snow: irregular grey-blue refrozen crust, without drawn wave motifs.
        recess = vec3(.16, .12, .075); crest = vec3(.025, .03, .035); grain = vec2(.30, .65);
    } else if (abs(familyId - LUNAR_FAMILY) < .5) { // Lunar: neutral dust pockets and pitted mineral rims.
        recess = vec3(.15); crest = vec3(.10); grain = vec2(.15, .20);
    } else if (abs(familyId - FUNGUS_FAMILY) < .5) {
        return fungalWeathering(wear);
    } else if (abs(familyId - DESERT_FAMILY) < .5) {
        return desertWeathering(wear);
    } else if (abs(familyId - MARS_FAMILY) < .5) { // Mars: rusty dust hollows and lighter mineral ridges.
        recess = vec3(.14, .17, .18); crest = vec3(.095, .075, .06); grain = vec2(.25, .35);
    } else if (abs(familyId - VOLCANO_FAMILY) < .5) { // Cold basalt: ash in pores, cooler exposed edges.
        recess = vec3(.17, .17, .16); crest = vec3(.11, .115, .12); grain = vec2(0.0, .05);
    } else if (abs(familyId - TROPICAL_FAMILY) < .5) { // Tropical: organic hollows and restrained dry litter.
        recess = vec3(.12, .23, .18); crest = vec3(.22, .12, .035); grain = vec2(.30, .65);
    } else {
        return vec3(0.0); // Active magma and cooling crust have their own surface treatment.
    }
    return crest * mix(wear.z, wear.w, grain.y) - recess * mix(wear.x, wear.y, grain.x);
}
