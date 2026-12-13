// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=8) in vec2 bankProfile;
layout(binding=7) uniform sampler2DArray u_detail;

// Read the second layer only where its tallest grains can reach the surface. At lower quality the board
// has no mantle slot and the entire draw skips this work. Both layers use the same world-space projection.
float wornSoil(vec3 worldMetres, vec3 fields, float weight, vec3 face, inout vec4 base, inout vec3 orm,
      inout vec3 N, inout vec3 color) {
    float soil = wornTurf(fields.x, fields.y, fields.z, face.z);
    float best = 2.0 * soil - 1.0 + 1.52 * soil * (1.0 - soil) * (1.0 - base.a);
    if (soil <= .02 || best <= -materialBlendWidth() - 1e-4) { return 0.0; }
    vec4 entry = u_terrain[int(u_mantleSlot)];
    vec3 uv = vec3(worldMetres.xy * vec2(entry.y, -entry.y), entry.x);
    float lod = log2(max(1.0, pixelMetres * entry.y * float(textureSize(u_albedo, 0).x)));
    vec4 ground = textureLod(u_albedo, uv, lod);
    float share = materialWeights(vec4(1.0 - soil, soil, 0.0, 0.0), vec4(base.a, ground.a, 0.0, 0.0)).y;
    if (share > 0.0) {
        color = mix(color, ground.rgb * weight, share);
        float amount = share * weight;
        base.a = mix(base.a, ground.a, amount);
        orm = mix(orm, textureLod(u_finish, uv, lod).rgb * vec3(1.0, entry.zw), amount);
        vec2 xy = textureLod(u_normal, uv, lod).rg * 2.0 - 1.0;
        vec3 soilNormal = vec3(face.x + xy.x, face.y - xy.y, face.z * sqrt(max(0.0, 1.0 - dot(xy, xy))));
        N = normalize(mix(N, normalize(soilNormal), amount));
    }
    return share;
}

void grassSurface(vec3 worldMetres, vec4 turf, vec3 face, inout vec4 base, inout vec3 orm, inout vec3 N) {
    vec3 fields = compactFields(worldMetres, abs(u_toneScales) > 1.0);
    vec3 color = turf.rgb;
    float share = 0.0;
    if (u_mantleSlot >= 0.0 && bankProfile.y >= 0.0) {
        share = wornSoil(worldMetres, fields, turf.a, face, base, orm, N, color);
    }
    if (u_toneScales > 0.0) {
        float rim = bankProfile.y < 0.0 ? 0.0 : 1.0 - smoothstep(.1, 1.0 + 2.0 * fields.x, bankProfile.x);
        vec3 tone = groundToneOf(bvec4(false, false, false, true), color, worldMetres,
              fields.x, fields.y, fields.z, rim, 0.0);
        color = mix(tone, color, share);
    }
    vec3 pigment = grassWeathering(terrainWear(fields, base.a, orm.r, face, N));
    orm.g = mix(orm.g, .98, turf.a * max(max(abs(pigment.r), abs(pigment.g)), abs(pigment.b)));
    base.rgb = base.rgb - turf.rgb + color * authoredPigmentGain(vec3(1.0) + pigment);
}

// World derivatives are captured before the coverage tests. Only open pools receive a water film.
float soilSurface(vec3 worldMetres, vec3 dx, vec3 dy, vec3 face, vec3 V, float sand,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    vec4 cover, fringe;
    float tundra;
    bool shore = bankProfile.y < 0.0;
    float above = shore ? bankProfile.x : 99.0;
    float rim = shore ? 99.0 : bankProfile.x;
    biomeCover(worldMetres, face, shore, above, max(bankProfile.y - 1.0, 0.0),
          length(abs(dx.xy) + abs(dy.xy)), cover, fringe, tundra);
    if (max(fringe.x, fringe.y + fringe.z) < .0001) { return 0.0; }

    pixelMetres = max(max(length(dx), length(dy)), 1e-4);
    float broad, grain;
    fieldNoise(worldMetres.xy, pixelMetres, broad, grain);

    // Match biomePlanar and planarFinish. Height and finish share two rotated repeats and their mip levels.
    vec4 soil = u_terrain[int(u_soilSlot)];
    vec3 uv = vec3(worldMetres.xy * vec2(soil.y, -soil.y), soil.x);
    vec3 wide = vec3(TURN * uv.xy / 2.37 + .31, soil.x);
    float texels = soil.y * float(textureSize(u_albedo, 0).x);
    float lod = .5 * log2(max(1.0, max(dot(dx.xy, dx.xy), dot(dy.xy, dy.xy)) * texels * texels));
    float wideLod = max(0.0, lod - log2(2.37));
    float height = mix(textureLod(u_albedo, uv, lod).a, textureLod(u_albedo, wide, wideLod).a, broad);
    // Each material uses the same first repeat for relief, with world +X and -Y as tangent axes.
    vec2 xy = textureLod(u_normal, uv, lod).rg * 2.0 - 1.0;
    float z = sqrt(max(0.0, 1.0 - dot(xy, xy)));
    vec3 soilNormal = normalize(vec3(face.x + xy.x, face.y - xy.y, face.z * z));
    if (fringe.x > 0.0) {
        FieldFloor field = fieldFloor(worldMetres.xy, dx.xy, dy.xy, pixelMetres, V.z,
              cover.x, fringe.x, broad, grain, base.a, height);
        if (field.amount > 0.0) {
            base.rgb = mix(base.rgb, field.color, field.amount);
            vec3 finish = mix(textureLod(u_finish, uv, lod).rgb, textureLod(u_finish, wide, wideLod).rgb, broad);
            orm = mix(orm, finish * vec3(1.0, soil.zw), field.amount);
            N = normalize(mix(N, soilNormal, field.amount));
        }
        N = normalize(N + vec3(field.slope, 0.0));
        orm.r *= field.cavity;
    }
    if (fringe.y + fringe.z <= 0.0) { return 0.0; }
    WetlandFloor wet = wetlandFloor(worldMetres, dx, dy, face, shore, above, rim, sand, cover, fringe,
          broad, grain, base.a, height, base.rgb, orm.g, orm.r);
    orm.b *= 1.0 - wet.amount;
    if (wet.pool < 1.0) {
        N = normalize(mix(N, soilNormal, wet.amount * (1.0 - sand)));
        N = normalize(N - wet.slope);
    }
    if (wet.pool > 0.0) {
        vec2 ripple = vec2(0.0);
        float visible = 1.0 - smoothstep(.15, .55, pixelMetres);
        if (visible > 0.0) {
            vec2 drift = u_waterWind.xy * (u_levelClock * .015);
            vec2 detail = textureGrad(u_detail, vec3(worldMetres.xy * .20 - drift, 0.0), dx.xy * .20, dy.xy * .20).rg - .5;
            ripple = wetlandRipple(worldMetres.xy, wet.bare, u_waterWind.z, u_levelClock, detail) * visible;
        }
        N = normalize(mix(N, normalize(vec3(-ripple, 1.0)), wet.pool));
    }
    return wet.pool;
}
