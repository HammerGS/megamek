// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The root mat a meadow's turf lip leaves on its two-level bank, lipDepth metres deep: a band of dark organic topsoil,
// half a metre to a metre, where the turf ends and before the paler subsoil of the face. Its share at belowRim metres.
const vec3 ROOT_MAT = vec3(.45, .41, .37);
float rootMat(float belowRim, float lipDepth, float fray) {
    float edge = .52 * lipDepth, depth = u_levelHeight / u_metre * mix(.08, .16, fray);
    return 1.0 - smoothstep(edge + .4 * depth, edge + depth, belowRim);
}

const float FUNGAL_DEBRIS = .3;

// Each family's cliff roles as data, from the role formulas of naturalMaterialFor.
// ramp: the ledge-cover smoothstep (low, high), its jitter, and how much a foot deposit raises it.
// trim: how much rim scour, thin cover (times a rock crest when z is 1) and an arid crest shoulder remove from the cover.
// kind: x the mantle (0 none, 1 meadow soil, 2 bank soil, 3 arid cap plates), y the foot deposit share, z 1 for a
// meadow's turf lip and shoulder on two-level banks.
void cliffFamily(float familyId, out vec4 ramp, out vec4 trim, out vec3 kind) {
    // Rock and lunar.
    ramp = vec4(.4, .96, .55, 0.0); trim = vec4(0.0, .92, 0.0, 0.0); kind = vec3(0.0, 1.0, 0.0);
    if (isFamily(familyId, 0.0) || isFamily(familyId, TROPICAL_FAMILY)) {
        trim = vec4(0.0); kind = vec3(1.0, 1.0, 1.0);
    } else if (isFamily(familyId, 1.0)) { // dirt
        ramp = vec4(.28, .9, .16, 0.0); trim = vec4(0.0, .9, 0.0, 0.0); kind = vec3(2.0, .6, 0.0);
    } else if (isFamily(familyId, 2.0)) { // sand
        ramp = vec4(.38, .94, .45, .15); trim = vec4(.92, 0.0, 0.0, 0.0); kind = vec3(0.0, .55, 0.0);
    } else if (isFamily(familyId, 5.0)) { // snow
        ramp = vec4(.36, .92, .5, .18); trim = vec4(.85, .88, 1.0, 0.0); kind = vec3(0.0, .35, 0.0);
    } else if (isFamily(familyId, DESERT_FAMILY) || isFamily(familyId, MARS_FAMILY)
          || isFamily(familyId, VOLCANO_FAMILY)) {
        ramp = vec4(.38, .96, .22, 0.0); trim = vec4(.9, .92, 0.0, .85); kind = vec3(3.0, .55, 0.0);
    } else if (isFamily(familyId, FUNGUS_FAMILY)) {
        ramp = vec4(.76, .97, 0.0, 0.0); trim = vec4(0.0, .9, 0.0, 0.0); kind = vec3(2.0, FUNGAL_DEBRIS, 0.0);
    }
}

vec4 cliffCoating(float cover, float mantle, float deposit) {
    vec4 roles = vec4(cover, clamp(mantle, 0.0, 1.0 - cover), deposit, 0.0);
    roles.xy *= 1.0 - deposit;
    roles.w = max(0.0, 1.0 - roles.x - roles.y - roles.z);
    return roles;
}

// World distances are metres. The four weights select ground, mantle, foot debris and exposed wall.
// Resolve the landform independently of the renderer's texture packing and projection.
vec4 cliffRoles(float familyId, bool fungus, vec3 world, float up, float aboveFoot, float belowRim, float rock, vec3 fields,
      float sediment, float beach, bool sides, float floorMix, float altitude,
      out float variation, out float foot, out float rim, out float sod, out float capPlates) {
    float broad = fields.x, fine = fields.y, region = fields.z;
    float pockets = textureLod(u_surfaceNoise, rainNoiseAt((world.xy + world.z * vec2(.43, .27)) / 92.0 + .57), 0.0).g;
    variation = broad * .4 + fine * .25 + pockets * .35;
    foot = exp(-max(aboveFoot, 0.0) / (1.5 + 6.0 * variation));
    float deposit = foot * smoothstep(.28, .64, variation) * smoothstep(.1, .6, up);
    // Banks (rock 0) keep their mantle; rock cliffs (rock 1) expose the wall; a contact breaks into patches.
    float exposure = clamp(rock + (variation - .5) * 1.2 * (4.0 * rock * (1.0 - rock)), 0.0, 1.0);
    // Exposed shoulders lose loose cover at the rim; sheltered patches keep it. A bank's mantle wears open.
    rim = 0.0;
    float scour = 0.0, shoulder = 0.0;
    IF_MEDIUM(belowRim < 7.0) {
        rim = 1.0 - smoothstep(.1, 1.0 + 2.0 * broad, belowRim);
        scour = (1.0 - smoothstep(.1, 3.0 + 4.0 * broad, belowRim)) * exposure
              * smoothstep(.30, .65, broad * .6 + pockets * .4);
        shoulder = (1.0 - smoothstep(.1, 1.3 + 1.6 * broad, belowRim)) * smoothstep(.28, .65, pockets)
              * smoothstep(.55, .94, up);
    }
    float coverUp = up;
    IF_MEDIUM(up < .985) {
        float bank = (1.0 - exposure) * (1.0 - smoothstep(.87, .985, up));
        coverUp -= .2 * bank * smoothstep(.32, .68, fine * .65 + pockets * .35);
    }
    float thin = smoothstep(.50, .72, region * .6 + broad * .3 + fine * .1) * smoothstep(.82, .97, up)
          * (1.0 - deposit) * (1.0 - .75 * foot);
    // Organic weathering opens a meadow's level cover onto its soil and thins fungal crust.
    float aged = smoothstep(.45, .68, broad * .5 + region * .35 + fine * .15) * smoothstep(.88, .98, up)
          * (1.0 - sediment);
    if (fungus) {
        // Mauve lowlands; cyan crust colonies above level zero and along raised rims.
        float levelMetres = u_levelHeight / u_metre;
        float rise = smoothstep(.25, .9, (aboveFoot + belowRim) / levelMetres);
        float raised = smoothstep(.15, 1.3, altitude / u_levelHeight);
        float lip = 1.0 - smoothstep(.1, 1.4 + 1.6 * pockets, belowRim);
        float growth = max(raised, lip * rise);
        float colonies = smoothstep(.28, .69, region * .5 + broad * .3 + pockets * .2);
        deposit = max(deposit * FUNGAL_DEBRIS, smoothstep(.48, .88, up) * mix(.10 * colonies, .28 + .70 * colonies, growth)
              * (1.0 - aged * .55));
        float cover = smoothstep(.76, .97, up) * (1.0 - .90 * thin * (1.0 - growth));
        float mantle = (1.0 - cover) * (1.0 - exposure) * (1.0 - smoothstep(.90, .99, up));
        sod = 0.0;
        capPlates = 0.0;
        return cliffCoating(cover, mantle, deposit);
    }
    vec4 ramp, trim;
    vec3 kind;
    cliffFamily(familyId, ramp, trim, kind);
    float cover = smoothstep(ramp.x, ramp.y, coverUp + (variation - .5) * ramp.z + deposit * ramp.w);
    cover *= 1.0 - max(trim.x * scour, max(trim.y * thin * mix(1.0, rim * exposure, trim.z), trim.w * shoulder));
    if (isFamily(familyId, 5.0) && sides) {
        // Snow caps a bank's crest as a ragged cornice; rock breaks out only below it. Rock cliffs keep their edge.
        float lip = mix(.5, 2.2, fine * .4 + pockets * .6);
        cover = max(cover, (1.0 - smoothstep(lip * .4, lip, belowRim)) * (1.0 - exposure));
    }
    sod = 0.0;
    if (kind.z > 0.0) {
        // A meadow's two-level bank keeps a ragged turf lip and broken turf on its intermediate shoulder.
        float levelMetres = u_levelHeight / u_metre;
        float twoLevels = 1.0 - smoothstep(.05, .3, abs((aboveFoot + belowRim) / levelMetres - 2.0));
        IF_MEDIUM(twoLevels > 0.0) {
            float fray = textureLod(u_surfaceNoise, rainNoiseAt((world.xy + world.z * vec2(.29, .41)) / 28.0 + .217), 0.0).r;
            float lipDepth = levelMetres * (mix(.2, .65, fine * .45 + pockets * .55) + .14 * (fray - .5));
            float lip = 1.0 - smoothstep(.05, lipDepth, belowRim);
            float middle = abs(aboveFoot / levelMetres - 1.0 - (pockets - .5) * .18);
            float width = mix(.1, .24, fine) * mix(.55, 1.45, fray);
            float turf = (1.0 - smoothstep(width * .25, width, middle)) * smoothstep(.35, .73, up)
                  * smoothstep(.22, .55, pockets * .7 + fine * .3);
            cover = max(cover, max(lip, turf) * twoLevels * (1.0 - exposure));
            sod = rootMat(belowRim, lipDepth, fray) * twoLevels * (1.0 - exposure) * (1.0 - smoothstep(.85, .97, up));
        }
        // The strip between a beach and a steep meadow bank exposes the bank's own soil below the turf.
        cover *= 1.0 - beach;
        deposit *= mix(.25, 1.0, rock);
    }
    float worn = kind.z > 0.0 ? cover * aged * .48 : 0.0;
    cover -= worn;
    float mantle = 0.0;
    if (kind.x > .5 && kind.x < 1.5) {
        mantle = (1.0 - cover) * ((1.0 - exposure) * .9 + rim * .5 * smoothstep(.25, .7, variation));
    } else if (kind.x > 1.5 && kind.x < 2.5) {
        mantle = (1.0 - cover) * (1.0 - exposure) * (1.0 - smoothstep(.90, .99, up));
    } else if (kind.x > 2.5) {
        mantle = (1.0 - cover) * max(smoothstep(.82, .97, up), rim * smoothstep(.25, .90, up));
    }
    mantle = max(mantle, worn);
    deposit *= kind.y;
#ifdef sublevelFloorFlag
    // Sediment half fills a sunken mineral floor: broad bare patches shrink to plates, soil and stones breaking through.
    // Fungal felt grows over its weathering instead.
    float settled = floorMix * smoothstep(.82, .97, up);
    cover = mix(cover, 1.0, .5 * settled);
    deposit *= 1.0 - .5 * settled;
#endif
    capPlates = step(2.5, kind.x);
    vec4 roles = cliffCoating(cover, mantle, deposit);
    // Concrete carried onto another surface is loose aggregate, never a second paved slab.
    if (isFamily(familyId, 4.0)) roles = vec4(0.0, 0.0, 1.0, 0.0);
    return roles;
}
