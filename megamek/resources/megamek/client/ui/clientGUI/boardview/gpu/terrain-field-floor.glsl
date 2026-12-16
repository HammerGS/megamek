// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The biome cover at a face (biomeCoverage) as the stage lays it, gated by slope and water: cover where crops and pools
// stand, fringe the broader deposits round them.
void biomeCover(vec3 world, vec3 face, bool shore, float above, float foot, float footprint, out vec4 cover,
      out vec4 fringe, out float tundra) {
    biomeCoverage(world, 14.0, footprint, cover, fringe, tundra);
    cover.yzw *= min(3.0, 1.0 / max(dot(cover.yzw, vec3(1.0)), .0001));
    // Broad reach on level ground connects shore patches. On a draining face retain the graded coverage;
    // amplifying it to a solid mask makes isolated peat fingers look pasted onto the neighbouring turf.
    float spread = mix(1.4, 3.0, smoothstep(.70, .97, face.z));
    fringe.yzw *= min(spread, 1.0 / max(dot(fringe.yzw, vec3(1.0)), .0001));
    float growing = smoothstep(.55, .92, face.z);
    // At the toe, deposited earth/peat meets the neighbouring floor even on a steep face.
    float bank = max(smoothstep(.08, .80, face.z), 1.0 - smoothstep(.1, 1.1, foot));
    cover *= growing;
    fringe *= bank;
    // Cultivation belongs on the plateau. The existing grass/soil slope material remains visible as the bank turns.
    cover.x *= smoothstep(.85, .98, face.z);
    fringe.x *= smoothstep(.65, .97, face.z);
    // Only wet sediment reaches into shallow water. Crops stay on dry land, and deeper beds retain their material.
    if (shore) {
        cover.x = 0.0;
        cover *= smoothstep(-1.1, -.15, above);
        fringe.x = 0.0;
        fringe *= smoothstep(-1.1, -.15, above);
    }
    // The bank's broad sediment reach must not flood neighbouring cultivated rows.
    fringe = max(fringe, cover);
    cover.yzw *= 1.0 - cover.x;
    fringe.yzw *= (1.0 - fringe.x) * min(1.0, 1.0 / max(dot(fringe.yzw, vec3(1.0)), .0001));
}

// A field's bounce light: its earth's.
const vec3 FIELD_BOUNCE = vec3(.17, .15, .065);

// Coarse variation also mixes the two soil repeats. The grain only resolves close to the ground.
void fieldNoise(vec2 worldXY, float pixelSize, out float broad, out float grain) {
    broad = biomeNoise(worldXY / 4.7 + 13.0);
    grain = .5;
#ifndef lighterGroundFlag
    if (pixelSize < .15) {
        float fine = biomeNoise(worldXY * 12.0);
        grain = mix(fine, .5, smoothstep(.03, .15, pixelSize));
    }
#endif
}

struct FieldFloor {
    vec3 color;
    float amount;
    vec2 slope;
    float cavity;
};

// Both backends supply the soil height and the same world-space footprint in metres.
// Mix colour, finish and normal by amount, then add the row slope and multiply by cavity.
FieldFloor fieldFloor(vec2 worldXY, vec2 dx, vec2 dy, float pixelSize, float viewZ, float cover, float fringe,
      float broad, float grain, float materialHeight, float soilHeight) {
    // Each parcel has its crop and row direction. Keep a headland at least a pixel wide.
    float headland;
    int code = fieldParcel(worldXY, headland);
    float soft = max(.4, pixelSize);
    float tilled = smoothstep(1.2 - soft, 1.2 + soft, headland);
    float angle = float(code >> 1) * 1.0471976;
    vec2 direction = vec2(cos(angle), sin(angle));
    float row = dot(worldXY, direction) / 1.15;
    float rowWidth = (abs(dot(dx, direction)) + abs(dot(dy, direction))) / 1.15;
    float visible = 1.0 - smoothstep(.25, .8, rowWidth);
    float ridge = .5 + .5 * cos(row * 6.2831853);

    vec3 earth = cropEarth(soilHeight) * mix(.78, 1.20, grain);
    float amount = materialWeights(vec4(1.0 - fringe, fringe, 0.0, 0.0),
          vec4(materialHeight, soilHeight, 0.0, 0.0)).y * tilled;
    // Across the screen the view's tilt does not foreshorten the ground. Use the plants' own fade there.
    float thinned = 1.0 - cropPlants(CROP_HEX_METRES / max(length(dx), 1e-4));
    float canopy = thinned * smoothstep(1.6 - soft, 2.8 + soft, headland) * cover / max(fringe, .0001) * .95;
    vec2 slope = direction * sin(row * 6.2831853) * .3 * visible * cover * tilled;
    if (canopy > 0.0) {
        float tilt = sqrt(max(0.0, 1.0 - viewZ * viewZ));
        bool maize = (code & 1) == 1;
        earth = mix(earth, cropCanopy(maize, broad, tilt), canopy);
        // As the stalks thin out, carry their gust through the canopy highlights. The soil and headlands stay still.
        float bend = maize ? .055 : .16;
        slope += u_wind.xy * (bend * amount * canopy * canopyWind(worldXY, pixelSize));
    }
    float cavity = 1.0 - cover * tilled * (1.0 - ridge) * .30 * visible;
    return FieldFloor(earth, amount, slope, cavity);
}
