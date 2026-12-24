// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
const float FUNGAL_DEBRIS = .3;
const float SNOW_DEBRIS = .35;

// Each family's cliff roles as data, from the role formulas of naturalMaterialFor.
// ramp: the ledge-cover smoothstep (low, high), its jitter, and how much a foot deposit raises it.
// trim: how much rim scour, thin cover (times a rock crest when z is 1) and an arid crest shoulder remove from the cover.
// kind: x the mantle (0 none, 1 meadow soil, 2 bank soil, 3 arid cap plates), y the foot deposit share, z 1 for a
// meadow's turf lip on earthen banks.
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
        ramp = vec4(.36, .92, .5, .18); trim = vec4(.85, .88, 1.0, 0.0); kind = vec3(0.0, SNOW_DEBRIS, 0.0);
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

// Wind strips the convex shoulder, leaving tongues of snow between exposed spurs.
// Evaluate the same field on both sides of the rim, including shallow earthen steps.
float snowScour(vec3 p, float below, vec3 fields, float pockets) {
    if (below >= 6.0) { return 0.0; }
    vec2 swept = TURN * (p.xy + p.z * vec2(.43, .27));
    float wind = biomeNoise(swept / vec2(5.7, 2.8) + .57 * fields.xy);
    float chips = GROUND_NOISE(swept / 19.0 + .317).r;
    float rock = .45 * wind + .28 * pockets + .17 * fields.x + .10 * chips;
    float reach = 1.4 + 4.6 * smoothstep(.34, .78, rock);
    return smoothstep(.432, .747, rock) * (1.0 - smoothstep(.1, reach, below));
}

// The face and the shelf below it share the same pattern of fallen stone.
// Soil banks retain their mantle. Weathered rock and lunar dust collect chips in pockets.
float bankScatter(float id, float rock, float pockets) {
    if (isFamily(id, 0.0) || isFamily(id, 1.0) || isFamily(id, TROPICAL_FAMILY)) { return rock; }
    if (isFamily(id, 3.0) || isFamily(id, LUNAR_FAMILY)) {
        return mix(.86 * smoothstep(.34, .68, pockets), 1.0, rock);
    }
    return 1.0;
}

// World distances are metres. The four weights select ground, mantle, foot debris and exposed wall.
// Resolve the landform independently of the renderer's texture packing and projection.
vec4 cliffRoles(float familyId, bool fungus, vec3 world, float up, float aboveFoot, float belowRim, float rock, vec3 fields,
      float sediment, float beach, bool sides, float floorMix, float altitude,
      out float variation, out float foot, out float rim, out float capPlates) {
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
        capPlates = 0.0;
        return cliffCoating(cover, mantle, deposit);
    }
    vec4 ramp, trim;
    vec3 kind;
    cliffFamily(familyId, ramp, trim, kind);
    float cover = smoothstep(ramp.x, ramp.y, coverUp + (variation - .5) * ramp.z + deposit * ramp.w);
    cover *= 1.0 - max(trim.x * scour, max(trim.y * thin * mix(1.0, rim * exposure, trim.z), trim.w * shoulder));
    if (isFamily(familyId, 5.0) && sides) {
        // Snow curls over the sheltered parts of a bank.
        float lip = mix(.5, 2.2, fine * .4 + pockets * .6);
        cover = max(cover, (1.0 - smoothstep(lip * .4, lip, belowRim)) * (1.0 - exposure));
        cover *= 1.0 - snowScour(world, belowRim, fields, pockets);
    }
    if (kind.x > 2.5 || isFamily(familyId, 2.0) || isFamily(familyId, 3.0)
          || isFamily(familyId, LUNAR_FAMILY)) {
        // A loose surface coats a bank. Solid stone shows through on steeper faces.
        cover = max(cover, (1.0 - exposure) * smoothstep(.25, .79, up + .65 * (variation - .5)));
    }
    if (kind.z > 0.0) {
        // Grasses can trail down a convex lip, with pockets of turf surviving on gentler banks.
        // Keep the steep middle as a single face even on a two-level rise.
        IF_MEDIUM(sides && exposure < 1.0) {
            float fray = GROUND_NOISE((world.xy + world.z * vec2(.29, .41)) / 28.0 + .217).r;
            float growth = .50 * pockets + .24 * fine + .26 * fray;
            float depth = mix(.27, 1.95, smoothstep(.25, .75, growth));
            float lip = 1.0 - smoothstep(.06, depth, belowRim);
            float turf = smoothstep(.54, 1.03, up + .60 * (growth - .5));
            cover = mix(max(lip, turf), cover, exposure);
        }
        // The strip between a beach and a steep meadow bank exposes the bank's own soil below the turf.
        cover *= 1.0 - beach;
    }
    if (kind.z > 0.0 || isFamily(familyId, 3.0)) {
        // A ledge halfway up a rock wall is too narrow for turf or gravel. Its foot and rim keep theirs.
        cover *= 1.0 - exposure * smoothstep(2.8, 5.2, aboveFoot) * smoothstep(.8, 2.4, belowRim)
              * (1.0 - smoothstep(.94, .99, up));
    }
    float worn = kind.z > 0.0 ? cover * aged * .48 : 0.0;
    cover -= worn;
    float mantle = 0.0;
    if (kind.x > .5 && kind.x < 1.5) {
        mantle = (1.0 - cover) * (1.0 - exposure + rim * .5 * smoothstep(.25, .7, variation));
    } else if (kind.x > 1.5 && kind.x < 2.5) {
        mantle = (1.0 - cover) * (1.0 - exposure) * (1.0 - smoothstep(.90, .99, up));
    } else if (kind.x > 2.5) {
        mantle = (1.0 - cover) * max(smoothstep(.82, .97, up), rim * smoothstep(.25, .90, up));
    }
    mantle = max(mantle, worn);
    deposit *= kind.y * bankScatter(familyId, rock, pockets);
    capPlates = step(2.5, kind.x);
    vec4 roles = cliffCoating(cover, mantle, deposit);
    // Concrete carried onto another surface is loose aggregate, never a second paved slab.
    if (isFamily(familyId, 4.0)) roles = vec4(0.0, 0.0, 1.0, 0.0);
    return roles;
}

// Which deposits can accumulate on exposed stone, in sandstone and vegetated terrain respectively.
vec2 cliffDeposits(float id) {
    if (isFamily(id, 2.0) || isFamily(id, DESERT_FAMILY) || isFamily(id, MARS_FAMILY)) { return vec2(1.0, 0.0); }
    if (isFamily(id, 0.0) || isFamily(id, TROPICAL_FAMILY)) { return vec2(0.0, 1.0); }
    if (isFamily(id, 1.0) || isFamily(id, 3.0)) { return vec2(0.0, .65); }
    return vec2(0.0);
}

vec3 cliffFaults(vec3 p) {
    return GROUND_NOISE((p.xy + p.z * vec2(.61, -.47)) / 315.0).rgb - .5;
}

// Keep the horizontal offset between the two walls at the same bed height.
const vec2 CLIFF_Y_OFFSET = vec2(.37, 0.0);

// The geometric normal keeps the grain from stretching over tight folds and overhangs.
vec3 cliffPlanes(vec3 n, vec3 geometric) {
    // The area retained by each projection is the matching component of the
    // facet normal. Drop grazing projections even where vertex normals turn
    // around a corner and would pull a horizontal layer down a vertical face.
    vec3 support = smoothstep(vec3(.11), vec3(.39), abs(geometric));
    vec3 axis = max(abs(n) - .09, 0.0);
    // Keep bedding horizontal as the wall rounds over its shoulder.
    axis.z *= smoothstep(.60, .86, min(abs(n.z), abs(geometric.z) + .08));
    axis *= axis;
    axis *= axis * support;
    // At a fold all three preferred planes can be grazing. Fade to the physical face there.
    float sum = dot(axis, vec3(1.0));
    axis += max(0.0, .004 - sum) * geometric * geometric;
    return axis / max(sum, .004);
}

// Choose neighbouring patches once in world space. A bed wraps around a corner
// at the same height, without starting over at the next hex or vertical repeat.
void cliffOffsets(vec3 p, vec3 mass, out vec2 first, out vec2 second, out float blend) {
    float field = .47 + .35 * mass.b + dot(p, vec3(.0047, -.0061, .012));
    translatedTop(mass.rg * vec2(.16, .07), field, first, second, blend);
    if (blend > .94) { first = second; blend = 0.0; }
    if (blend < .06) { blend = 0.0; }
}

// Colour and wear follow the beds responsible for the ledges. Use world height for
// seams and runoff so they wrap corners and survive a change of projection.
void weatherCliff(vec3 p, float up, float aboveFoot, float belowRim, float hardness, float exposed,
      vec2 deposits, vec3 mass, float reliefHeight, float cavity, inout vec3 pigment, inout float roughness) {
    float grain = reliefHeight - .5;
    vec2 q = p.xy + vec2(-.57, .83) * p.z;
    vec3 chips = GROUND_NOISE(q / 24.0).rgb - .5;
    chips *= 1.0 - smoothstep(.12, .51, pixelMetres);
    float pocket = clamp(.45 - 1.1 * grain + .6 * (1.0 - cavity) + .25 * chips.r, 0.0, 1.0);
    float pale = 1.0 - smoothstep(.2, 3.6 + 4.0 * mass.r, belowRim);
    float toe = 1.0 - smoothstep(.0, clamp((aboveFoot + belowRim) * .35, .1, 7.0), aboveFoot);
    vec3 color = pigment;
    float rough = roughness;
    float relief = .98 + .56 * (hardness - .5) + 1.04 * mass.r + .24 * chips.g + .17 * pale;
    color *= max(.34, relief + .34 * grain) * (1.0 - .22 * toe * pocket);
    color *= 1.0 + vec3(.36, -.02, -.39) * (mass.g + .14 * chips.b);
    float sand = deposits.x, soil = deposits.y;
    if (sand > 0.0) {
        // Iron-rich laminae in the softer sandstone, with pale, abraded upper edges.
        float z = p.z + .056 * p.x - .039 * p.y + .46 * mass.g + .09 * chips.r + .11 * grain;
        vec2 uv = vec2((p.x + .73 * p.y) / 170.0, z / 21.0);
        vec3 band = GROUND_NOISE(uv).rgb - .5;
        float iron = (.41 - band.g) * smoothstep(-.12, .31, band.r + .42 * pocket - .17 * hardness);
        float visible = 1.0 - smoothstep(.09, .52, pixelMetres);
        color *= 1.0 + sand * visible * (vec3(.38, .50, .60) * band.b - vec3(.22, .53, .62) * iron);
        rough += sand * .1 * band.g * visible;
    }
    if (soil > 0.0) {
        vec3 seep = GROUND_NOISE(p.xy / 45.0 + p.z * vec2(.0013, -.0017) + .015 * chips.rg).rgb - .5;
        float stain = smoothstep(.08, .46, seep.r + .35 * mass.b + .36 * pocket - .1);
        stain *= 1.0 - smoothstep(.2, .84, up);
        stain *= 1.0 - smoothstep(.24, .82, pixelMetres);
        color *= 1.0 + soil * (vec3(.09) - stain * vec3(.46, .405, .34));
        rough -= .18 * soil * stain;
        // Broken lichen, biased to sheltered ledges and recesses above the foot.
        float damp = .54 * mass.b + .44 * chips.b + .27 * pocket + .32 * toe + .24 * up + .15 * stain;
        float life = smoothstep(.30, .44, damp) * smoothstep(-.39, .15, up + .23 * toe);
        life *= soil * (1.0 - smoothstep(.2, .75, pixelMetres));
        vec3 crust = mix(vec3(.18, .19, .084), vec3(.063, .086, .024), clamp(toe + stain, 0.0, 1.0));
        color = mix(color, crust * (1.0 + grain + .52 * chips.g), life * .84);
        rough = mix(rough, .96, life);
    }
    pigment = mix(pigment, color, exposed);
    roughness = mix(roughness, clamp(rough, .3, 1.0), exposed);
}
