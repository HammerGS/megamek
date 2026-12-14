// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=8) in vec4 bankProfile; // rim or water distance, wall/shore tag, distance to foot, authored blend
layout(location=10) in vec4 lowerCover;
layout(binding=7) uniform sampler2DArray u_detail;

// Read the second layer only where its tallest grains can reach the surface. At lower quality the board
// has no mantle slot and the entire draw skips this work. Both layers use the same world-space projection.
float wornSoil(vec3 worldMetres, mat2 grad, vec3 fields, float weight, vec3 face, inout vec4 base,
      inout vec3 orm, inout vec3 N, inout vec3 color) {
    float soil = wornTurf(fields.x, fields.y, fields.z, face.z);
    // Expose earth where the lower floor rolls into a bank. Fade into the same soil on a wet slope.
    float slope = 1.0 - smoothstep(.68, .96, face.z + .18 * (fields.y - .5));
    float reach = 1.0 - smoothstep(.2, 3.0 + 4.0 * fields.x, bankProfile.z);
    soil = max(soil, slope * (.64 + .36 * reach));
    float best = 2.0 * soil - 1.0 + 1.52 * soil * (1.0 - soil) * (1.0 - base.a);
    if (soil <= .02 || best <= -materialBlendWidth() - 1e-4) { return 0.0; }
    vec4 entry = u_terrain[int(u_mantleSlot)];
    vec3 uv = vec3(worldMetres.xy * vec2(entry.y, -entry.y), entry.x);
    mat2 soilGrad = grad * entry.y;
    vec4 ground = textureGrad(u_groundAlbedo, uv, soilGrad[0], soilGrad[1]);
    float share = materialWeights(vec4(1.0 - soil, soil, 0.0, 0.0), vec4(base.a, ground.a, 0.0, 0.0)).y;
    if (share > 0.0) {
        color = mix(color, ground.rgb * weight, share);
        float amount = share * weight;
        base.a = mix(base.a, ground.a, amount);
        vec2 xy;
        orm = mix(orm, groundFinish(uv, soilGrad, xy) * vec3(1.0, entry.zw), amount);
        if (u_normalMaps > .5) {
            xy = xy * 2.0 - 1.0;
            vec3 soilNormal = vec3(face.x + xy.x, face.y - xy.y, face.z * sqrt(max(0.0, 1.0 - dot(xy, xy))));
            N = normalize(mix(N, normalize(soilNormal), amount));
        }
    }
    return share;
}

vec4 coverShares = vec4(0.0);

// A bank can carry two adjacent ground families. Keep their two strongest layers each, so
// a snow / grass contact costs at most the same four samples per plane as a mixed top.
struct Cliff {
    ivec2 indices;
    vec3 fields;
    float share;
    float gradient;
    float contactNoise;
};
Cliff cliff;

ivec2 dominantPair(vec4 shares) {
    int ab = shares.x >= shares.y ? 0 : 1;
    int cd = shares.z >= shares.w ? 2 : 3;
    if (max(shares.x, shares.y) >= max(shares.z, shares.w)) {
        return ivec2(ab, min(shares.x, shares.y) >= max(shares.z, shares.w) ? 1 - ab : cd);
    }
    return ivec2(cd, max(shares.x, shares.y) >= min(shares.z, shares.w) ? ab : 5 - cd);
}

float coverGradient(vec4 shares, ivec4 ids) {
    float tropical = dot(shares, vec4(equal(ids, ivec4(int(TROPICAL_FAMILY)))));
    return mix(.55, 1.0, bankProfile.w) * (1.0 - bankProfile.w * smoothstep(0.0, .15, tropical));
}

void prepareCliff(ivec4 ids, vec3 n, vec4 raw) {
    vec3 p = world / u_metre;
    if (dot(lowerCover, vec4(1.0)) > 0.0) {
        float tongue = .7 * biomeNoise(p.xy / 5.3 + vec2(37, -23)) + .3 * biomeNoise(p.xy / 1.7 + vec2(-11, 29));
        raw -= min(raw, lowerCover) * smoothstep(0.0, FOOT_METRES * (.2 + .8 * tongue), bankProfile.z);
    }
    cliff.indices = dominantPair(raw);
    int a = cliff.indices.x, b = cliff.indices.y;
    cliff.share = raw[b] / max(raw[a] + raw[b], .00001);
    paletteSlots = ivec4(0);
    paletteCoverage = vec4(0.0);
    if (cliff.share < .02) {
        cliff.share = 0.0;
        // Below the lip, a fully exposed upright face has no cover, soil or debris.
        if (texCoord.x <= -2.0 && n.z <= .1 && bankProfile.x >= 3.0 && ids[a] != 4
#ifdef CRUST_PASS
              && ids[a] < int(u_magmaParams.x)
#endif
        ) {
            paletteCoverage.x = 1.0;
            paletteSlots.x = int(u_cliffLayers[ids[a]].w);
            return;
        }
    } else {
        cliff.gradient = coverGradient(raw / max(dot(raw, vec4(1.0)), .00001), ids);
        // Orient the contact by family so swapping the leading cover does not invert its noise.
        float noise = GROUND_NOISE((p.xy + p.z * vec2(.47, .29)) / 9.5).b;
        cliff.contactNoise = (noise - .5) * (ids[a] < ids[b] ? .3 : -.3);
    }
    cliff.fields = groundPatches(p);
    float rock = clamp(-1.0 - texCoord.x, 0.0, 1.0);
    for (int i = 0; i < 2; i++) {
        if (i == 1 && cliff.share == 0.0) { break; }
        int id = ids[cliff.indices[i]];
#ifdef CRUST_PASS
        if (id >= int(u_magmaParams.x)) {
            paletteCoverage[i * 2] = 1.0;
            continue;
        }
#endif
        float variation, foot, rim, sod, plates;
        vec4 roles = cliffRoles(float(id), p, clamp(n.z, 0.0, 1.0), bankProfile.z, bankProfile.x, rock,
              cliff.fields, 0.0, 0.0, true, 0.0, world.z, variation, foot, rim, sod, plates);
        ivec2 pair = dominantPair(roles);
        vec4 layers = u_cliffLayers[id];
        int j = i * 2;
        paletteSlots[j] = int(layers[pair.x]);
        paletteSlots[j + 1] = int(layers[pair.y]);
        float first = roles[pair.x], second = roles[pair.y];
        paletteCoverage[j] = first;
        // The weaker role can only reach the contact if its tallest grains clear this threshold.
        if (second > .02 && second + 1.52 * second * (1.0 - second) > first - materialBlendWidth() - .0001) {
            paletteCoverage[j + 1] = second;
        }
    }
}

vec4 cliffWeights(vec4 height, float axisWeight) {
    vec4 raw = paletteCoverage;
    vec4 score = raw + height * 1.52 * raw * (1.0 - raw);
    vec4 weights = max(score - max(score.xxzz, score.yyww) + materialBlendWidth(), vec4(0.0))
          * step(vec4(.0001), raw);
    weights /= max(weights.xxzz + weights.yyww, vec4(.00001));
    float t = 0.0;
    if (cliff.share > 0.0) {
        float relief = dot(weights.zw, height.zw) - dot(weights.xy, height.xy);
        float contact = smoothstep(.4, .6, cliff.share + relief * .45 + cliff.contactNoise);
        t = mix(contact, cliff.share, cliff.gradient);
    }
    coverShares[cliff.indices.x] += axisWeight * (1.0 - t);
    coverShares[cliff.indices.y] += axisWeight * t;
    return weights * vec4(1.0 - t, 1.0 - t, t, t);
}

void grassSurface(vec3 worldMetres, mat2 grad, vec4 turf, vec3 face, vec3 fields, float foot,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    vec3 color = turf.rgb;
    float share = 0.0;
    if (texCoord.x >= 0.0 && u_mantleSlot >= 0.0 && (bankProfile.y >= 0.0 || bankProfile.x > 0.0)) {
        share = wornSoil(worldMetres, grad, fields, turf.a, face, base, orm, N, color);
    }
    float rim = bankProfile.y < 0.0 ? 0.0 : 1.0 - smoothstep(.1, 1.0 + 2.0 * fields.x, bankProfile.x);
    vec3 tone = groundToneOf(bvec4(false, false, false, true), color, worldMetres,
          fields.x, fields.y, fields.z, rim, foot);
    color = mix(tone, color, share);
    if (bankProfile.y == 0.0) {
        N = meadowNormal(N, worldMetres.xy, pixelMetres, turf.a * (1.0 - share));
    }
    base.rgb += color - turf.rgb;
}

// Compute relief wear once. Mix the pigment response of the families that survived the height blend.
void naturalGround(vec3 p, vec3 fields, vec3 face, vec3 normal, ivec4 family, int count,
      inout vec4 base, inout vec3 orm) {
    float amount = bankProfile.y > 0.0 ? smoothstep(.75, .97, face.z) : 1.0;
    if (bankProfile.y < 0.0) { amount *= 1.0 - smoothstep(0.0, 1.0, -bankProfile.x); }
    if (amount <= 0.0) { return; }
    vec4 wear = terrainWear(fields, base.a, orm.r, face, normal);
    vec3 pigment = vec3(0.0), tone = vec3(0.0), snow = vec3(0.0);
    for (int i = 0; i < count; i++) {
        float share = coverShares[i];
        if (share <= 0.0) { continue; }
        int id = family[i];
        vec3 response = share * materialWeathering(float(id), wear, fields, orm.r);
        if (id == 5) { snow += response; continue; }
        pigment += response;
        // Grass has its own patches. The first palette entry may have no coverage at this pixel.
        if (id != 0) {
            bvec4 tests = bvec4(id == 2, id == int(DESERT_FAMILY), id == int(MARS_FAMILY), false);
            tone += share * (groundToneOf(tests, vec3(1.0), p, fields.x, fields.y, fields.z, 0.0, 0.0) - 1.0);
        }
    }
    base.rgb *= (1.0 + tone * amount) * authoredPigmentGain(vec3(1.0) + amount * pigment);
    pigment += snow;
    vec3 strength = abs(pigment) * amount;
    orm.g = mix(orm.g, .98, max(max(strength.r, strength.g), strength.b));
}

// Return permanent pool coverage and soil moisture separately for the transient rain film.
vec2 soilSurface(vec3 worldMetres, vec3 dx, vec3 dy, vec3 face, vec3 V, float sand,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    vec4 cover, fringe;
    float tundra;
    bool shore = bankProfile.y < 0.0;
    float above = shore ? bankProfile.x : 99.0;
    float rim = shore ? 99.0 : bankProfile.x;
    biomeCover(worldMetres, face, shore, above, max(bankProfile.y - 1.0, 0.0),
          length(abs(dx.xy) + abs(dy.xy)), cover, fringe, tundra);
    if (max(fringe.x, fringe.y + fringe.z) < .0001) { return vec2(0.0); }

    pixelMetres = max(max(length(dx), length(dy)), 1e-4);
    float broad, grain;
    fieldNoise(worldMetres.xy, pixelMetres, broad, grain);

    // Match biomePlanar and planarFinish. Height and finish share two rotated repeats and their mip levels.
    vec4 soil = u_terrain[int(u_soilSlot)];
    vec2 scale = vec2(soil.y, -soil.y);
    vec3 uv = vec3(worldMetres.xy * scale, soil.x);
    vec3 wide = vec3(TURN * uv.xy / 2.37 + .31, soil.x);
    mat2 grad = mat2(dx.xy * scale, dy.xy * scale);
    mat2 wideGrad = TURN * grad / 2.37;
    float height = mix(textureGrad(u_groundAlbedo, uv, grad[0], grad[1]).a,
          textureGrad(u_groundAlbedo, wide, wideGrad[0], wideGrad[1]).a, broad);
    // Each material uses the same first repeat for relief, with world +X and -Y as tangent axes.
    vec2 xy;
    vec3 finish = groundFinish(uv, grad, xy);
    vec3 soilNormal = face;
    if (u_normalMaps > .5) {
        xy = xy * 2.0 - 1.0;
        float z = sqrt(max(0.0, 1.0 - dot(xy, xy)));
        soilNormal = normalize(vec3(face.x + xy.x, face.y - xy.y, face.z * z));
    }
    if (fringe.x > 0.0) {
        FieldFloor field = fieldFloor(worldMetres.xy, dx.xy, dy.xy, pixelMetres, V.z,
              cover.x, fringe.x, broad, grain, base.a, height);
        if (field.amount > 0.0) {
            base.rgb = mix(base.rgb, field.color, field.amount);
            vec2 unused;
            finish = mix(finish, groundFinish(wide, wideGrad, unused), broad);
            orm = mix(orm, finish * vec3(1.0, soil.zw), field.amount);
            if (u_normalMaps > .5) { N = normalize(mix(N, soilNormal, field.amount)); }
        }
        N = normalize(N + vec3(field.slope, 0.0));
        orm.r *= field.cavity;
    }
    if (fringe.y + fringe.z <= 0.0) { return vec2(0.0); }
    WetlandFloor wet = wetlandFloor(worldMetres, dx, dy, face, shore, above, rim, sand, cover, fringe,
          broad, grain, base.a, height, base.rgb, orm.g, orm.r);
    orm.b *= 1.0 - wet.amount;
    if (wet.pool < 1.0) {
        if (u_normalMaps > .5) { N = normalize(mix(N, soilNormal, wet.amount * (1.0 - sand))); }
        N = normalize(N - wet.slope);
    }
    if (wet.pool > 0.0) {
        vec2 ripple = vec2(0.0);
        float visible = 1.0 - smoothstep(.15, .55, pixelMetres);
        if (visible > 0.0) {
            vec2 drift = wetlandDrift(u_waterDrift, u_levelClock);
            vec2 detail = textureGrad(u_detail, vec3(worldMetres.xy * .20 - drift, 0.0), dx.xy * .20, dy.xy * .20).rg - .5;
            ripple = wetlandRipple(worldMetres.xy, wet.bare, max(CALM_BREEZE, u_wind.z), u_levelClock, detail);
            if (u_wetness > 0.0) {
                float ringDetail = rainRippleDetail(dx.xy * .03, dy.xy * .03);
                ripple += rainRippleField(worldMetres.xy * .03, ringDetail).xy * .035;
            }
            ripple *= visible;
        }
        N = normalize(mix(N, normalize(vec3(-ripple, 1.0)), wet.pool));
    }
    return vec2(wet.pool, wet.damp);
}
