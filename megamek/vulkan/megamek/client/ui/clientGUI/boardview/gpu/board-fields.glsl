// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=8) in vec4 profileData; // rim or water distance, wall/shore tag, distance to foot, authored blend
vec4 bankProfile;
const float GRAVEL_LINE = -.28; // in metres, where gravel can completely cover the soil
layout(location=10) in vec4 lowerCover;
layout(binding=7) uniform sampler2DArray u_detail;

// Current scours the steep bank and leaves a gravel bar on the gentler side of a bend.
float cutBank(float up) {
    return 1.0 - smoothstep(.925, .996, up);
}

vec3 groundNormal(vec3 n, vec2 xy, int axis);

// Read the second layer only where its tallest grains can reach the surface. At lower quality the board
// has no mantle slot and the entire draw skips this work. Both layers use the same world-space projection.
float wornSoil(vec3 worldMetres, mat2 grad, vec3 fields, float weight, vec3 face, float wear, inout vec4 base,
      inout vec3 orm, inout vec3 N, inout vec3 color) {
    float soil = wornTurf(fields.x, fields.y, fields.z, face.z);
    // Expose earth where the lower floor rolls into a bank. Fade into the same soil on a wet slope.
    float slope = 1.0 - smoothstep(.68, .96, face.z + .18 * (fields.y - .5));
    float reach = 1.0 - smoothstep(.2, 3.0 + 4.0 * fields.x, bankProfile.z);
    soil = max(soil, slope * (.64 + .36 * reach));
    if (bankProfile.y >= -1.0 && bankProfile.y < 0.0) {
        float height = u_boardScale.x / (BOARD_HEX.x * u_metre);
        float cut = cutBank(face.z) * (1.0 - smoothstep(.025, height, bankProfile.x));
        soil = max(soil, cut * (.70 + .30 * fields.y));
    }
    // The sediment reaches full cover below the surface. Keep the exposed soil through the wash
    // so the waterline never opens a strip of grass between the bank and the submerged gravel.
    if (bankProfile.y < 0.0) { soil *= smoothstep(GRAVEL_LINE, -.07, bankProfile.x); }
    float exposed = soil;
    soil = max(soil, wear);
    float fade = bankProfile.y > 0.0 ? 2.4 * slope * (1.0 - slope) : 0.0;
    float best = 2.0 * soil - 1.0 + 1.52 * soil * (1.0 - soil) * (1.0 - base.a);
    if (soil <= .02 || (fade <= 0.0 && best <= -materialBlendWidth() - 1e-4)) { return 0.0; }
    vec4 entry = u_terrain[int(u_mantleSlot)];
    vec3 uv = vec3(worldMetres.xy * vec2(entry.y, -entry.y), entry.x);
    mat2 soilGrad = grad * entry.y;
    GroundPatch soilUVs = groundPatch(uv);
    vec4 ground = patchRead(albedoMap, soilUVs, soilGrad);
    float share = materialWeights(vec4(1.0 - soil, soil, 0.0, 0.0), vec4(base.a, ground.a, 0.0, 0.0)).y;
    // At a dry cut mix some exposed earth through the turf before the bare bank.
    share = mix(share, heightFeather(soil, ground.a, base.a), fade);
    // Fade back into trampled grass between exposed stones along walls and kerbs.
    share *= 1.0 - 1.7 * (soil - exposed) * (1.0 - soil);
    if (share > 0.0) {
        color = mix(color, ground.rgb * weight, share);
        float amount = share * weight;
        base.a = mix(base.a, ground.a, amount);
        vec2 xy;
        orm = mix(orm, patchFinish(soilUVs, soilGrad, xy) * vec3(1.0, entry.zw), amount);
        if (u_normalMaps > .5) {
            N = normalize(mix(N, normalize(groundNormal(face, xy, 2)), amount));
        }
    }
    return share;
}

// Per-family fraction of loose sand exposing the base material. Compute once for all projections.
vec4 scour = vec4(0.0);
vec4 coverShares = vec4(0.0);
vec3 groundFields = vec3(.5);

// Colour, relief, roughness and normals must agree on both projections, including along
// mixed edges. Evaluate the dry earth once, before the palette competes by height.
struct DesertSample {
    vec4 pigment;
    vec4 finish;
};
DesertSample desertSample;

void sampleDesert(vec4 ground, vec3 fields, mat2 metres) {
    vec2 p = world.xy * vec2(1, -1) / u_metre;
    mat2 grad = metres * ground.y;
    vec3 uv = vec3(p * ground.y, ground.x);
    GroundPatch dust = groundPatch(uv);
    vec4 fine = patchRead(albedoMap, dust, grad);
    vec4 grain = patchBlend(finishMap, dust, grad, true);
    // Gently veil the fine grains in dust. Retain the high frequency grit in the roughness map.
    fine.rgb = mix(fine.rgb, vec3(.453, .236, .104), .079);
    fine.rgb *= authoredPigmentGain(vec3(.956, .952, .941));
    float grit = grain.g - .91;
    fine.rgb *= clamp(1.0 + grit * 1.38, .84, 1.16);
    desertSample.pigment = fine;
    desertSample.finish = grain;
    if (desertLayers < 2) { return; }

    // Expose the basin floor in shallow drifts on the plateau. Where the bed is
    // completely buried in dust, skip both of its texture reads.
    float low = 1.0 - smoothstep(-u_levelHeight, 0.0, world.z);
    float cover = dot(fields, vec3(.37, .17, .46));
    float share = mix(.70 * (1.0 - smoothstep(.316, .67, cover)), .75, low);
    vec4 wide = u_terrain[int(u_hardpanSlot)];
    if (share >= .01) {
        float frequency = wide.y / 3.26;
        mat2 footprint = TURN * metres * frequency;
        vec3 b = vec3(TURN * p * frequency + .31, wide.x);
        GroundPatch hardpan = groundPatch(b);
        vec4 plate = patchRead(albedoMap, hardpan, footprint);
        vec4 crust = patchBlend(finishMap, hardpan, footprint, true);
        plate.rgb *= authoredPigmentGain(mix(vec3(1.042, 1.045, 1.060), vec3(1.0), low));
        // Retain fractures in the thin dust and rotate the plate slopes back to the ground basis.
        share = clamp(share + (fine.a - plate.a + .115) * (1.78 * share * (1.0 - share)), 0.0, 1.0);
        vec2 slope = crust.ba * 2.0 - 1.0;
        float z = sqrt(max(1e-5, 1.0 - dot(slope, slope)));
        crust.ba = .5 + .5 * normalize(vec3((slope * TURN) * .67, z)).xy;
        desertSample.pigment = mix(fine, plate, share);
        float pores = desertSample.pigment.a - mix(.41, .50, share);
        desertSample.pigment.rgb *= 1.0 + pores * (.69 * share * (1.0 - share));
        desertSample.finish = mix(grain, crust, share);
    }

    // A thin scattering of gravel survives on the dust and the exposed plates. Use the authored
    // hardpan occlusion and normals together, fading the smaller grains before they become subpixel.
    if (pixelMetres < .081) {
        float strength = 1.0 - smoothstep(.025, .081, pixelMetres);
        const float gritPeriod = 10.3;
        vec3 gritUV = vec3(p / gritPeriod, wide.x);
        vec4 gritFinish = patchBlend(finishMap, groundPatch(gritUV), metres / gritPeriod, true);
        desertSample.pigment.rgb *= 1.0 + max(gritFinish.r - .903, -.46) * (.84 * strength);
        desertSample.finish.ba += (gritFinish.ba - .5) * (.425 * strength);
        desertSample.finish.g += (gritFinish.g - .9) * (.4 * strength);
    }
}

vec3 desertFinish(out vec2 xy) {
    xy = desertSample.finish.ba;
    return vec3(mix(.55, 1.0, desertSample.finish.r), desertSample.finish.g, 0.0);
}

// Each bank family uses two roles. Project the strongest two families first and
// reuse the same four layer slots for the rest at a three- or four-way contact.
struct Cliff {
    ivec2 indices;
    float share;
    vec4 rock;
    vec4 exposed;
    vec4 extraShares;
    float extraWeight;
    bool extraDesert;
    vec3 faults;
    vec2 first;
    vec2 second;
    float blend;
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

// Authored substrate gradients can otherwise leave a broad grey wash at a snowline.
// Displace the thaw front in metres. Only snow competes with the ground as a whole,
// keeping the local ratio of grass to rock on both sides of the foot.
vec4 snowFringe(ivec4 ids, vec4 raw) {
    if (bankProfile.w <= 0.0 || bankProfile.y < 0.0 || !any(equal(ids, ivec4(5)))) { return raw; }
    vec4 snow = vec4(equal(ids, ivec4(5)));
    vec4 shares = raw / max(dot(raw, vec4(1.0)), .00001);
    float cover = dot(shares, snow);
    if (cover <= .0001 || cover >= .9999) { return raw; }
    // A single painted substrate has its own fixed proportions. Only vary snow on a mixed bed.
    vec4 ground = shares * (1.0 - snow);
    float second = 1.0 - cover - max(max(ground.x, ground.y), max(ground.z, ground.w));
    if (second < .0001) { return raw; }
    vec2 p = (world.xy + world.z * vec2(.37, .23)) / u_metre;
    float thaw = .53 * biomeNoise(p / 2.4) + .29 * biomeNoise(p / .79 + vec2(15, -7))
          + .18 * biomeNoise(p / .26 + vec2(-19, 17));
    float grains = (biomeNoise(p / .093) - .5) * (1.0 - smoothstep(.03, .12, pixelMetres));
    float shift = (thaw - .5) * 1.05 + .14 * grains;
    float edge = smoothstep(.33, .63, cover + 4.0 * cover * (1.0 - cover) * shift);
    float kept = mix(cover, edge, .92 * smoothstep(0.0, .26, min(bankProfile.w, 2.0 * second)));
    return raw * mix(vec4((1.0 - kept) / (1.0 - cover)), vec4(kept / cover), snow);
}

vec4 groundFringe(ivec4 ids, vec4 raw) {
    raw = snowFringe(ids, raw);
    // Dry grassland breaks into clumps. Exchange only the two painted surfaces,
    // preserving the other layers and the total weight on both sides of a bank.
    vec4 grassMask = vec4(equal(ids, ivec4(0)));
    vec4 soilMask = vec4(equal(ids, ivec4(int(DESERT_FAMILY))));
    float grass = dot(raw, grassMask), soil = dot(raw, soilMask);
    if (min(grass, soil) <= .0001) { return raw; }
    float amount = meadowShift(world.xy / u_metre, grass, soil);
    return raw + amount * raw * (grassMask / grass - soilMask / soil);
}

float coverGradient(vec4 shares, ivec4 ids) {
    float tropical = dot(shares, vec4(equal(ids, ivec4(int(TROPICAL_FAMILY)))));
    return mix(.55, 1.0, bankProfile.w) * (1.0 - bankProfile.w * smoothstep(0.0, .15, tropical));
}

#ifdef CRUST_PASS
void crustFamilies(ivec4 family);
#endif

// The wall UV carries the share of exposed rock through bank-to-cliff corners.
float cliffExposure() { return clamp(-1.0 - texCoord.x, 0.0, 1.0); }

// The same grains and shoreline wash continue across the rounded foot of a slope.
float bankShelf(float up) {
    if (texCoord.x >= 0.0) { return 1.0; }
    return (1.0 - cliffExposure()) * smoothstep(.67, .94, up);
}

void prepareCliffPair(ivec4 ids, vec3 n, vec3 p, vec4 raw) {
    cliff.indices = dominantPair(raw);
    cliff.rock = vec4(0.0);
    int a = cliff.indices.x, b = cliff.indices.y;
#ifdef CRUST_PASS
    // A material becomes two role slots. Keep heat, crust and contact with the bank aligned.
    crustFamilies(ivec2(ids[a], ids[b]).xxyy);
#endif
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
            cliff.rock.x = 1.0;
            paletteSlots.x = int(u_cliffLayers[ids[a]].w);
            return;
        }
    }
    float rock = cliffExposure();
    // An authored mix settles back into the same level ground at the rounded foot.
    // Loose debris cannot end in a straight line along the last row of triangles.
    float shelf = bankProfile.w * smoothstep(.85, .99, n.z) * (1.0 - smoothstep(0.0, .6, bankProfile.z));
    for (int i = 0; i < 2; i++) {
        if (i == 1 && cliff.share == 0.0) { break; }
        int id = ids[cliff.indices[i]];
#ifdef CRUST_PASS
        if (id >= int(u_magmaParams.x)) {
            paletteCoverage[i * 2] = 1.0;
            continue;
        }
#endif
        float variation, foot, rim, plates;
        vec4 roles = cliffRoles(float(id), hasFungus && id == int(FUNGUS_FAMILY), p,
              clamp(n.z, 0.0, 1.0), bankProfile.z, bankProfile.x, rock,
              groundFields, 0.0, 0.0, true, 0.0, world.z, variation, foot, rim, plates);
        // The lip and plateau share one fractured cap. Mars and volcano also use their
        // ground material for the debris. Resolve each role only once on the upper slope.
        if (id == int(DESERT_FAMILY) || id == int(MARS_FAMILY) || id == int(VOLCANO_FAMILY)) {
            roles.x += roles.y;
            roles.y = 0.0;
            // The horizontal grain projection takes over as the slope levels out.
            float onWall = id == int(DESERT_FAMILY) ? 1.0 - bankShelf(n.z) : 0.0;
            roles.x += roles.z * (1.0 - onWall);
            roles.z *= onWall;
        }
        if (id != 4) { roles = mix(roles, vec4(1, 0, 0, 0), shelf); }
        ivec2 pair = dominantPair(roles);
        vec4 layers = u_cliffLayers[id];
        int j = i * 2;
        cliff.rock[j] = float(pair.x == 3);
        cliff.rock[j + 1] = float(pair.y == 3);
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

// A sand deposit can straddle two different substrates. At that contact the
// owner of the triangle changes slot zero, but the exposed ground must not change.
vec4 surfaceCover(ivec4 ids, vec4 raw) {
    raw = groundFringe(ids, raw);
    if (ids.x == 2 || ids.x >= 12 || !any(equal(ids.yzw, ivec3(2)))) { return raw; }
    vec4 sand = vec4(equal(ids, ivec4(2)));
    vec4 ground = raw * (1.0 - sand);
    float support = dot(ground, vec4(1.0));
    float dry = bankProfile.y < 0.0 ? smoothstep(-.4, 0.0, bankProfile.x) : 1.0;
    float exposure = sandExposure(world.xy / u_metre) * smoothstep(0.0, .06, support) * dry;
    if (dot(step(vec4(.0001), ground), vec4(1.0)) > 1.0) {
        // Resolve the opening before the bank groups layers into pairs.
        vec4 exposed = raw * sand * exposure;
        return raw - exposed + ground * (dot(exposed, vec4(1.0)) / support);
    }
    if (raw.x > 0.0) { scour = sand * exposure; }
    return raw;
}

vec4 scouredGround(vec4 weights) {
    vec4 exposed = weights * scour;
    weights -= exposed;
    weights.x += dot(exposed, vec4(1.0));
    return weights;
}

void prepareCliff(ivec4 ids, vec3 n, vec4 raw) {
    vec3 p = world / u_metre;
    if (dot(lowerCover, vec4(1.0)) > 0.0) {
        float tongue = .7 * biomeNoise(p.xy / 5.3 + vec2(37, -23)) + .3 * biomeNoise(p.xy / 1.7 + vec2(-11, 29));
        raw -= min(raw, lowerCover) * smoothstep(0.0, FOOT_METRES * (.2 + .8 * tongue), bankProfile.z);
    }
    raw = surfaceCover(ids, raw);
    bool crowded = dot(step(vec4(.0001), raw), vec4(1.0)) > 2.0;
    groundFields = groundPatches(p);
    prepareCliffPair(ids, n, p, raw);
    vec4 shares = raw / max(dot(raw, vec4(1.0)), .00001);
    groundGradient = coverGradient(shares, ids);
    cliff.extraWeight = 0.0;
    if (crowded) {
        vec4 rest = shares;
        rest[cliff.indices.x] = 0.0;
        rest[cliff.indices.y] = 0.0;
        cliff.extraShares = rest;
        cliff.extraDesert = dot(rest, vec4(equal(ids, ivec4(int(DESERT_FAMILY))))) > 0.0;
        cliff.extraWeight = dot(rest, vec4(1.0));
        // At a tie either family can change pairs. Fade the two-way height contrast
        // into the continuous authored shares before that exchange.
        float third = max(max(rest.x, rest.y), max(rest.z, rest.w));
        groundGradient = mix(groundGradient, 1.0, smoothstep(0.0, max(.0001, shares[cliff.indices.y]), third));
    }
    if (cliff.share > 0.0 && groundGradient < 1.0) {
        // Keep the ground's world-space patches as the two leading families change order on a bank.
        vec4 patches = contactPatches(shares, ids, n);
        groundContact = vec4(patches[cliff.indices.x], patches[cliff.indices.y], 0.0, 0.0);
    }
}

vec4 cliffWeights(vec4 height, float axisWeight) {
    vec4 raw = paletteCoverage;
    vec4 score = raw + height * 1.52 * raw * (1.0 - raw);
    vec4 weights = max(score - max(score.xxzz, score.yyww) + materialBlendWidth(), vec4(0.0))
          * step(vec4(.0001), raw);
    weights /= max(weights.xxzz + weights.yyww, vec4(.00001));
    float t = cliff.share;
    if (t > 0.0 && groundGradient < 1.0) {
        // Each family's pair of layers contributes one height to the same contact as on level ground.
        vec4 relief = vec4(dot(weights.xy, height.xy), dot(weights.zw, height.zw), 0.0, 0.0);
        t = contactWeights(vec4(1.0 - t, t, 0.0, 0.0), relief).y;
    }
    if (cliff.share > 0.0) {
        // Continue the same openings across the rounded lip into the cut.
        if (cliff.indices.y == 0) { t += (1.0 - t) * scour[cliff.indices.x]; }
        if (cliff.indices.x == 0) { t *= 1.0 - scour[cliff.indices.y]; }
    }
    coverShares[cliff.indices.x] += axisWeight * (1.0 - t);
    coverShares[cliff.indices.y] += axisWeight * t;
    weights *= vec4(1.0 - t, 1.0 - t, t, t);
    cliff.exposed[cliff.indices.x] += axisWeight * dot(weights.xy, cliff.rock.xy);
    cliff.exposed[cliff.indices.y] += axisWeight * dot(weights.zw, cliff.rock.zw);
    return weights;
}

void cliffStone(vec3 p) {
    cliff.faults = cliffFaults(p);
    cliffOffsets(p, cliff.faults, cliff.first, cliff.second, cliff.blend);
}

const float CHIP_SCALE = 3.4;

vec3 cliffChips(vec3 uv) {
    return vec3(uv.xy * CHIP_SCALE + cliff.faults.rg * .31, uv.z);
}

// Fade chips by the footprint on the projected plane. An oblique shelf
// can still resolve detail across the view even when it recedes sharply.
float cliffGrain(mat2 grad) {
    return 1.0 - smoothstep(.0018, .0062, sqrt(abs(determinant(grad))));
}

vec4 cliffPigment(vec3 uv, mat2 grad, out float blend) {
    vec4 a = textureGrad(u_groundAlbedo, vec3(uv.xy + cliff.first, uv.z), grad[0], grad[1]);
    blend = cliff.blend;
    if (blend > 0.0) {
        vec4 b = textureGrad(u_groundAlbedo, vec3(uv.xy + cliff.second, uv.z), grad[0], grad[1]);
        // Let raised plates win the contact. Apply their share to every channel of the finish.
        blend = smoothstep(.15, .85, blend + (b.a - a.a) * 1.65 * blend * (1.0 - blend));
        a = mix(a, b, blend);
    }
    float grain = cliffGrain(grad);
    if (grain > 0.0) {
        // Keep only the fine contrast so the second scale cannot tint an entire bed.
        vec3 at = cliffChips(uv);
        vec4 chips = textureGrad(u_groundAlbedo, at, grad[0] * CHIP_SCALE, grad[1] * CHIP_SCALE);
        vec3 mean = textureLod(u_groundAlbedo, at, 4.0).rgb;
        vec3 contrast = clamp((chips.rgb + .028) / (mean + .028), .34, 1.76);
        a.rgb *= mix(vec3(1.0), contrast, .74 * grain);
    }
    return a;
}

vec3 cliffFinish(vec3 uv, mat2 grad, float blend, out vec2 normal) {
    vec3 a = groundFinish(vec3(uv.xy + cliff.first, uv.z), grad, normal);
    if (blend > 0.0) {
        vec2 other;
        vec3 b = groundFinish(vec3(uv.xy + cliff.second, uv.z), grad, other);
        normal = mix(normal, other, blend);
        a = mix(a, b, blend);
    }
    // Resolve small chips within the larger plates only when close enough to see them.
    float grain = cliffGrain(grad);
    if (grain > 0.0) {
        vec4 detail = textureGrad(u_groundFinish, cliffChips(uv), grad[0] * CHIP_SCALE, grad[1] * CHIP_SCALE);
        normal += (detail.ba - .5) * (.67 * grain);
        a.r *= 1.0 - .36 * grain * (1.0 - detail.r);
    }
    return a;
}

// Short shadows under the clumps. Both sizes use their blades' own root placement.
float tuftShadow(vec2 p, float stand, bool small) {
    vec3 tuft = meadowTuft(ivec2(floor(p)), small);
    vec2 d = fract(p) - tuft.xy;
    float height = meadowVigour(stand, tuft.z);
    vec2 shade = normalize(u_light[2].xyz).xy * (.10 + .29 * height);
    vec2 relative = d - shade * clamp(dot(d, shade) / max(.001, dot(shade, shade)), 0.0, 1.0);
    float contact = 1.0 - smoothstep(.016, .29, length(relative));
    vec2 edge = abs(fract(p) - .5);
    return contact * (1.0 - smoothstep(.38, .50, max(edge.x, edge.y))) * (.19 + .56 * height);
}

float grassSurface(vec3 worldMetres, mat2 grad, vec4 turf, vec3 face, vec3 fields, float foot, float wear,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    // Light catches the raised tips above overlapping leaves. Shade only the turf
    // contribution, then lay the individual bent blades over it at close range.
    float lit = smoothstep(.845, .988, orm.r) - .523;
    float layer = (1.0 - smoothstep(.045, .18, pixelMetres)) * smoothstep(.54, .96, face.z);
    vec2 meadow = meadowCover(worldMetres.xy);
    float stand = meadow.y;
    vec3 color = turf.rgb * (1.0 + layer * .82 * lit);
    // Resolve the flattened stems below the clumps with the photograph's own normals and finish.
    if (pixelMetres < .034 && u_coverParams.w >= 0.0 && face.z > .54) {
        vec4 entry = u_terrain[int(u_coverParams.w)];
        float weight = (1.0 - smoothstep(.008, .034, pixelMetres)) * smoothstep(.54, .96, face.z);
        float scale = 2.62 * entry.y;
        vec3 uv = vec3(worldMetres.xy * vec2(scale, -scale), entry.x);
        mat2 nearGrad = grad * scale;
        GroundPatch under = groundPatch(uv);
        vec3 stems = patchRead(albedoMap, under, nearGrad).rgb;
        vec2 xy;
        vec3 finish = patchFinish(under, nearGrad, xy) * vec3(1.0, entry.zw);
        color = mix(color, stems * turf.a * (1.0 + 1.01 * (smoothstep(.76, .988, finish.r) - .603)), weight);
        orm = mix(orm, finish, weight * turf.a);
        if (u_normalMaps > .5) { N = normalize(mix(N, normalize(groundNormal(face, xy, 2)), weight * turf.a)); }
    }
    color *= meadowTint(meadow);
    if (pixelMetres < .13 && face.z > .54) {
        float detail = (1.0 - smoothstep(.032, .13, pixelMetres)) * smoothstep(.54, .96, face.z);
        vec2 p = worldMetres.xy;
        float contact = tuftShadow(p, stand, false) + .49 * tuftShadow(2.0 * p, stand, true);
        color *= 1.0 - detail * min(.76, contact);
    }
    float share = 0.0;
    if (texCoord.x >= 0.0 && u_mantleSlot >= 0.0 && (bankProfile.y >= 0.0 || bankProfile.x > GRAVEL_LINE)) {
        share = wornSoil(worldMetres, grad, fields, turf.a, face, wear, base, orm, N, color);
    }
    float rim = bankProfile.y < 0.0 ? 0.0 : 1.0 - smoothstep(.1, 1.0 + 2.0 * fields.x, bankProfile.x);
    vec3 tone = groundToneOf(bvec4(false, false, false, true), color, worldMetres,
          fields.x, fields.y, fields.z, rim, foot);
    color = mix(tone, color, share);
    float remainingTurf = turf.a * (1.0 - share);
    if (bankProfile.y == 0.0) {
        N = meadowNormal(N, worldMetres.xy, pixelMetres, remainingTurf);
    }
    base.rgb += color - turf.rgb;
    return remainingTurf;
}

// A dry shoulder grades into damper soil downhill. Only the bank carries
// this change in colour. Both ends meet level ground at its original tone.
float bankTone(vec3 albedo, float grass, inout float meadow) {
    float rise = bankProfile.z / max(bankProfile.x + bankProfile.z, .01);
    float interior = smoothstep(0.0, .15, min(rise, 1.0 - rise));
    float shoulder = smoothstep(.28, .72, rise + .16 * (groundFields.x - .5));
    float peak = max(albedo.r, max(albedo.g, albedo.b));
    float tone = mix(-.12, .24 * max(0.0, 1.0 - peak), shoulder);
    float bank = (1.0 - cliffExposure()) * interior;
    // Exposed soil dries with the turf on the shoulder and stays damp at the foot.
    meadow = mix(meadow, grass, shoulder * bank);
    return 1.0 + bank * tone;
}

// Snow caught in low drifts is colder in the hollows. Use the same height fields for the
// windrow's colour and lighting so the ridges respond to the sun at every board bearing.
vec3 snowDrifts(vec2 p, vec3 fields, float weight, inout vec3 normal) {
    vec2 q = TURN * p + .83 * fields.xy;
    const vec2 span = vec2(6.7, 2.4);
    const vec2 grain = vec2(2.7, .83);
    vec3 drift = biomeNoiseGradient(q / span);
    vec3 crust = biomeNoiseGradient(q / grain + vec2(3.2, 1.7));
    float detail = 1.0 - smoothstep(.16, .50, pixelMetres);
    vec2 tilt = .34 * drift.yz / span + detail * .066 * crust.yz / grain;
    if (u_normalMaps > .5) {
        float lay = weight * smoothstep(.65, .95, normal.z) * (1.0 - smoothstep(.52, 1.26, pixelMetres));
        normal = normalize(normal - lay * vec3(tilt * TURN, 0.0));
    }
    float hollow = clamp(1.0 - drift.x + .26 * detail * (.5 - crust.x), 0.0, 1.0);
    return -weight * (vec3(.015) + hollow * vec3(.134, .102, .065));
}

// Compute relief wear once. Mix the pigment response of the families that survived the height blend.
void naturalGround(vec3 p, vec3 fields, vec3 face, inout vec3 normal, ivec4 family, int count, float fungus,
      inout vec4 base, inout vec3 orm) {
    float amount = bankProfile.y > 0.0 ? smoothstep(.75, .97, face.z) : 1.0;
    if (bankProfile.y < 0.0) { amount *= 1.0 - smoothstep(0.0, 1.0, -bankProfile.x); }
    if (amount <= 0.0) { return; }
    vec4 wear = terrainWear(fields, base.a, orm.r, face, normal);
    // Group common families by their surviving shares, even when the first layer has no coverage.
    // Only the remaining covers need the loop. Turf already received its color patches in grassSurface.
    vec3 tone = vec3(0.0);
    vec4 grass = vec4(equal(family, ivec4(0))) * coverShares;
    vec4 other = coverShares - grass;
    vec3 pigment = dot(grass, vec4(1.0)) * grassWeathering(wear);
    if (hasDesert) {
        vec4 dry = vec4(equal(family, ivec4(int(DESERT_FAMILY)))) * coverShares;
        float desert = dot(dry, vec4(1.0));
        pigment += desert * desertWeathering(wear);
        const bvec4 arid = bvec4(false, true, false, false);
        tone = desert * (groundToneOf(arid, vec3(1.0), p, fields.x, fields.y, fields.z, 0.0, 0.0) - 1.0);
        other -= dry;
    }
    if (hasFungus) {
        // The same colony share also controls the raised crust and emissive veins.
        pigment += fungus * fungalWeathering(wear);
        tone += fungus * (groundToneOf(bvec4(false), vec3(1.0), p, fields.x, fields.y, fields.z, 0.0, 0.0) - 1.0);
        other *= vec4(notEqual(family, ivec4(int(FUNGUS_FAMILY))));
    }
    if (any(greaterThan(other, vec4(0.0)))) {
        for (int i = 0; i < count; i++) {
            float share = other[i];
            if (share <= 0.0) { continue; }
            int id = family[i];
            vec3 response = share * materialWeathering(float(id), wear, fields, orm.r);
            if (id == 5) {
                float powder = bankProfile.y > 0.0 ? max(share - cliff.exposed[i], 0.0) : share;
                pigment += .75 * response + snowDrifts(p.xy, fields, powder, normal);
                continue;
            }
            // Only the actual crater mesh has ejecta. A slope or rock can cross many levels without a rim.
            if (id == int(LUNAR_FAMILY) && bankProfile.y == 0.0 && lowerCover.y != 0.0) {
                float h = lowerCover.y;
                float lip = smoothstep(.0, .146, h);
                float bed = smoothstep(.003, .248, -h);
                response += share * vec3(.225 * lip - .132 * bed) * (.21 + fields.x + .57 * fields.z);
            }
            pigment += response;
            bvec4 tests = bvec4(id == 2, id == int(DESERT_FAMILY), id == int(MARS_FAMILY), false);
            tone += share * (groundToneOf(tests, vec3(1.0), p, fields.x, fields.y, fields.z, 0.0, 0.0) - 1.0);
        }
    }
    base.rgb *= (1.0 + tone * amount) * authoredPigmentGain(vec3(1.0) + amount * pigment);
    vec3 strength = abs(pigment) * amount;
    orm.g = mix(orm.g, .98, max(max(strength.r, strength.g), strength.b));
}

// The sward and the blades sample the same stands and openings in metres. As the blades
// thin, their tones are left over the local lichen and sedge, even without a planting map.
void tundraGround(vec2 p, vec2 dx, vec2 dy, vec3 face, ivec4 families, float amount,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    amount *= smoothstep(.08, .65, face.z);
    if (amount < .0001) { return; }
    vec3 kinds = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        kinds += tundraFamily(float(families[i])) * coverShares[i];
    }
    float concrete = dot(coverShares, vec4(equal(families, ivec4(4))));
    float snow = dot(coverShares, vec4(equal(families, ivec4(5))));
    float earth = kinds.x;
    float sward = 0.0;
    if (earth > .0001) {
        amount *= 1.0 - snow * smoothstep(.55, .72, biomeNoise(p / 8.0 + 29.0));
        float pixels = u_bladePixels * gl_FragCoord.w;
        amount *= 1.0 - max(earth - concrete, 0.0) * sqrt(u_coverParams.x)
              * smoothstep(SWARD_START, SWARD_FULL, pixels);
        if (amount < .0001) { return; }
        sward = max(earth - concrete, 0.0) * tundraSward(p);
    }
    tundraLandform = bankProfile.xz;
    float wet = earth * tundraWetness();
    vec4 shares = vec4(earth - wet, kinds.yz, wet);
    vec3 pigment = vec3(0.0), finish = vec3(0.0);
    vec2 relief = vec2(0.0);
    const vec3 luma = vec3(.2126, .7152, .0722);
    float light = dot(base.rgb, luma);
    float lichen = 0.0;
    for (int i = 0; i < 4; i++) {
        if (shares[i] < .0001) { continue; }
        vec4 mat = u_tundraLayers[i];
        if (mat.x < 0.0) { return; }
        vec2 scale = vec2(mat.y, -mat.y);
        vec3 uv = vec3(p * scale, mat.x);
        mat2 grad = mat2(dx * scale, dy * scale);
        GroundPatch matUVs = groundPatch(uv);
        vec3 color = patchRead(albedoMap, matUVs, grad).rgb;
        vec2 xy;
        finish += patchFinish(matUVs, grad, xy) * vec3(1.0, mat.zw) * shares[i];
        relief += (xy * 2.0 - 1.0) * shares[i];
        if (i == 1) {
            color = mix(base.rgb, color, .88);
        } else if (i == 2) {
            vec3 tint = clamp(base.rgb / max(light, .02), vec3(.65), vec3(1.35));
            color = mix(base.rgb, color * tint * 1.12, .75);
        } else {
            mat2 turned = TURN * grad / 2.37;
            vec3 wide = vec3(TURN * uv.xy / 2.37 + .31, uv.z);
            color = mix(color, patchRead(albedoMap, groundPatch(wide), turned).rgb, .5 * groundFields.x);
            if (concrete > 0.0) {
                float warmth = (color.r - color.b) / max(color.r + color.b, .001);
                lichen += smoothstep(.073, .196, dot(color, luma)) * (1.0 - smoothstep(.25, .55, warmth)) * shares[i];
                color = mix(color, color * toLinear(vec3(.72, .82, .64)), concrete);
            }
        }
        pigment += color * shares[i];
    }
    amount *= mix(1.0, lichen / max(earth, .0001), concrete);
    if (sward > .0001) {
        vec3 stands = tundraSwardStands(p) * vec3(.85, .85, 1.0);
        float grain = clamp(dot(pigment, luma) / .21, .45, 1.7);
        vec3 thatch = tundraSwardColor(stands, .59, .5) * mix(1.0, grain, .49);
        pigment = mix(pigment, thatch, sward * .9);
    }
    base.rgb = mix(base.rgb, pigment, amount);
    float carpet = amount * (1.0 - .8 * sward);
    orm = mix(orm, finish, carpet);
    if (u_normalMaps > .5) {
        float z = sqrt(max(.001, 1.0 - dot(relief, relief)));
        vec3 detail = normalize(vec3(face.x + relief.x, face.y - relief.y, face.z * z));
        N = normalize(mix(N, detail, carpet));
    }
}

// Puddle height, soil and reflections share the same patches, even across a muddy natural bridge.
void mudSurface(vec2 p, vec2 dx, vec2 dy, vec3 face, float cover, inout vec4 base,
      inout vec3 orm, inout vec3 N, inout vec2 wet) {
    vec2 scale = vec2(1.0, -1.0) * u_mudMaterial.y;
    mat2 grad = mat2(dx * scale, dy * scale);
    GroundPatch patches = groundPatch(vec3(p * scale, u_mudMaterial.x));
    vec4 mud = patchRead(albedoMap, patches, grad);
    float amount = materialWeights(vec4(1.0 - cover, cover, 0.0, 0.0), vec4(base.a, mud.a, 0.0, 0.0)).y;
    if (amount <= 0.0) { return; }
    vec2 normal;
    vec3 finish = patchFinish(patches, grad, normal, true);
    float rough2 = finish.y * u_mudMaterial.z * u_mudMaterial.z;
    orm = vec3(mix(orm.x, finish.x, amount), sqrt(mix(orm.y * orm.y, rough2, amount)),
          mix(orm.z, finish.z * u_mudMaterial.w, amount));
    if (u_normalMaps > .5) {
        vec2 xy = (normal * 2.0 - 1.0) * vec2(1.0, -1.0);
        vec3 detail = normalize(vec3(face.xy + xy, face.z * sqrt(max(.001, 1.0 - dot(xy, xy)))));
        N = normalize(mix(N, detail, amount));
    }
    base = mix(base, mud, amount);
    float puddle = (1.0 - smoothstep(.14, .20, mud.a)) * smoothstep(.94, .995, face.z);
    wet = vec2(mix(wet.x, puddle, amount), max(wet.y, amount));
}

// Return permanent pool coverage and soil moisture separately for the transient rain film.
vec2 soilSurface(vec3 worldMetres, vec3 dx, vec3 dy, vec3 face, vec3 V, float sand,
      ivec4 families, inout float mud, inout vec4 base, inout vec3 orm, inout vec3 N) {
    vec4 cover, fringe;
    float tundra;
    bool shore = bankProfile.y < 0.0;
    float above = shore ? bankProfile.x : 99.0;
    float rim = shore ? 99.0 : bankProfile.x;
    biomeCover(worldMetres, face, shore, above, bankProfile.y > 0.0 ? bankProfile.z : 0.0,
          length(abs(dx.xy) + abs(dy.xy)), cover, fringe, tundra);
    if (hasTundra && !shore && tundra > .0001) {
        tundraGround(worldMetres.xy, dx.xy, dy.xy, face, families, tundra, base, orm, N);
    }
    mud = u_mudMaterial.x >= 0.0 && (!shore || above > -1.1) ? max(fringe.w, mud) : 0.0;
    if (!hasBiomes || max(fringe.x, fringe.y + fringe.z) < .0001) { return vec2(0.0); }

    pixelMetres = max(max(length(dx), length(dy)), 1e-4);
    float broad, grain;
    fieldNoise(worldMetres.xy, pixelMetres, broad, grain);

    // Height and finish share the translated samples of both projections and their mip levels.
    vec4 soil = u_terrain[int(u_soilSlot)];
    vec2 scale = vec2(soil.y, -soil.y);
    vec3 uv = vec3(worldMetres.xy * scale, soil.x);
    vec3 wide = vec3(TURN * uv.xy / 2.37 + .31, soil.x);
    mat2 grad = mat2(dx.xy * scale, dy.xy * scale);
    mat2 wideGrad = TURN * grad / 2.37;
    GroundPatch fineSoil = groundPatch(uv), broadSoil = groundPatch(wide);
    float height = mix(patchRead(albedoMap, fineSoil, grad).a, patchRead(albedoMap, broadSoil, wideGrad).a, broad);
    // Each material uses the same first repeat for relief, with world +X and -Y as tangent axes.
    vec2 xy;
    vec3 finish = patchFinish(fineSoil, grad, xy);
    vec3 soilNormal = u_normalMaps > .5 ? normalize(groundNormal(face, xy, 2)) : face;
    if (fringe.x > 0.0) {
        FieldFloor field = fieldFloor(worldMetres.xy, dx.xy, dy.xy, pixelMetres, V.z,
              cover.x, fringe.x, broad, grain, base.a, height);
        if (field.amount > 0.0) {
            base.rgb = mix(base.rgb, field.color, field.amount);
            vec2 unused;
            finish = mix(finish, patchFinish(broadSoil, wideGrad, unused), broad);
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
