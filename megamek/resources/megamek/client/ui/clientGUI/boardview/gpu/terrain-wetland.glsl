// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Both backends sample their own soil projection and water ripples. Only exposed pools receive a water film.
struct WetlandFloor {
    float amount;
    float pool;
    float damp;
    float bare;
    vec3 slope;
};

// Caller checks fringe.y + fringe.z > 0.0. Gradients are in world metres, captured before the biome branch.
WetlandFloor wetlandFloor(vec3 world, vec3 worldDx, vec3 worldDy, vec3 face, bool shore, float above, float rim,
      float sand, vec4 cover, vec4 fringe, float broad, float grain, float materialHeight, float soilHeight,
      inout vec3 color, inout float roughness, inout float cavity) {
    float wetland = fringe.y + fringe.z;
    vec3 wetness = biomeWetnessGradient(world.xy);
    float wet = wetness.x;
    float quick = fringe.z / wetland;
    float bare = quick;
    float aa = max(.003, abs(dot(wetness.yz, worldDx.xy)) + abs(dot(wetness.yz, worldDy.xy)));
    float emerged = shore ? smoothstep(-.10, -.01, above) : 1.0;
    float supported = clamp((cover.y + cover.z) / wetland, 0.0, 1.0);
    // Moss can anchor to saturated banks between marsh levels; reflecting pools still need level support.
    float anchored = max(supported, smoothstep(.15, .80, face.z) * .9);
    float hummock = smoothstep(.50, .67, wet) * (1.0 - bare) * emerged * anchored;
    float water = (1.0 - smoothstep(.39 - aa, .43 + aa, wet)) * (1.0 - bare * .45 - quick * .2);
    water *= supported * smoothstep(.94, .995, face.z);
    // A draining lip breaks into peat shelves before the drop. Leave uphill/shore waterlines level.
    if (!shore) {
        // Low-step rim distances refer to the original seam through the bank, not its receded plateau lip.
#ifdef lighterGroundFlag
        float retreat = mix(2.5, 7.0, broad);
#else
        float retreat = mix(2.5, 7.0, biomeNoise(world.xy / 2.0 + 19.0));
#endif
        water *= smoothstep(retreat * .2, retreat, rim);
    }
    // Use the same texture-height competition as grass/soil contacts, preserving the native slope's detail.
    float deposits = materialWeights(vec4(1.0 - wetland, wetland, 0.0, 0.0),
          vec4(materialHeight, soilHeight, 0.0, 0.0)).y;
    // A bank drains into a damp apron before peat replaces its turf. Keep texture-height detail within
    // that gradual saturation change, rather than cutting a dark, solid tongue into dry grass.
    float draining = 1.0 - smoothstep(.82, .98, face.z);
    float saturation = smoothstep(0.0, .75, wetland) * draining;
    wetland = mix(deposits, wetland, draining * .55);
    float crumbs = mix(.60, 1.38, soilHeight) * mix(.80, 1.20, grain);
    vec3 peat = mix(toLinear(vec3(.20, .16, .105)), toLinear(vec3(.32, .275, .185)), broad) * crumbs;
    vec3 silt = mix(toLinear(vec3(.29, .25, .175)), toLinear(vec3(.40, .345, .245)), broad) * crumbs;
    vec3 moss = mix(toLinear(vec3(.20, .225, .085)), toLinear(vec3(.33, .315, .16)), broad) * crumbs;
    vec3 mud = mix(peat, silt, quick);
    // SAND can coexist with swamp/mud. Keep damp mineral grains and ripples on its exposed margins.
    mud = mix(mud, color * .68, sand);
    float depth = 1.0 - smoothstep(.22, .455, wet);
    vec3 shallow = mix(mud * .82, toLinear(vec3(.13, .16, .13)), depth * .83);
    float algae = smoothstep(.52, .66, broad) * smoothstep(.39, .44, wet) * (1.0 - bare);
    // Small duckweed rafts follow the sheltered margins, leaving the centres visibly open.
    algae *= smoothstep(.48, .64, grain) * .72;
    shallow = mix(shallow, moss, algae);
    vec3 marsh = mix(mix(mud, moss, hummock), shallow, water);
    color *= 1.0 - saturation * (1.0 - wetland) * .25;
    color = mix(color, marsh, wetland);
    float pool = water * (1.0 - algae) * wetland * emerged;
    float damp = max(saturation * .60, wetland * mix(.85, .28, hummock));
    // Saturated peat is porous and fibrous, not a continuous glossy water coating. Moss and duckweed
    // retain their rough surface; only the exposed pool mask below receives the water BRDF.
    float peatRoughness = mix(.80, .72, quick) + (grain - .5) * .06;
    roughness = mix(roughness, mix(peatRoughness, .93, max(hummock, algae * water)), wetland);
    vec3 slope = vec3(0.0);
    // A completely open pool uses the ripple normal alone.
    if (pool != 1.0) {
        // Low hummocks alter the shading normal without moving the shared picking/support surface.
        float bumpT = clamp((wet - .45) / (.64 - .45), 0.0, 1.0);
        vec2 bumpGradient = wetness.yz * (.23 * 6.0 * bumpT * (1.0 - bumpT) / (.64 - .45));
        float area = dot(worldDx, cross(worldDy, face));
        vec3 gradient = (cross(worldDy, face) * dot(bumpGradient, worldDx.xy)
              + cross(face, worldDx) * dot(bumpGradient, worldDy.xy)) / max(abs(area), .00001) * sign(area);
        slope = gradient * wetland * (1.0 - bare);
    }
    cavity = mix(mix(cavity, .78 + .22 * soilHeight, wetland), 1.0, pool);
    return WetlandFloor(wetland, pool, damp, bare, slope);
}

// Swell keeps its world direction as the wind changes. Detail is the signed slope at the drifting sample.
// A slow capillary ripple travels along the same axis as the broad crests even in still air.
// The short ripples ride the integrated wind without rotating the whole pool on a change of bearing.
const vec2 WETLAND_AXIS = vec2(.8, .6);
vec2 wetlandDrift(vec2 travel, float time) {
    return (travel + WETLAND_AXIS * (.18 * time)) * .015;
}

vec2 wetlandRipple(vec2 world, float bare, float wind, float time, vec2 detail) {
    float windStrength = wind * mix(.35, 1.0, bare);
    return detail * (.012 + windStrength * .035)
          + WETLAND_AXIS * sin(dot(world, WETLAND_AXIS) * 5.0 - time * 1.6) * windStrength * .012;
}
