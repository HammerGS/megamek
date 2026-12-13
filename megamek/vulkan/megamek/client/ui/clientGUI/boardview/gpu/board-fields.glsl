// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=8) in vec2 bankProfile;
layout(binding=7) uniform sampler2DArray u_detail;

// Work on the grass contribution alone. The blended height and normal supply the wear without more texture reads.
vec3 grassPigment(vec3 worldMetres, vec3 turf, float height, vec3 face, vec3 normal, inout vec3 orm) {
    vec3 fields = compactFields(worldMetres, u_toneScales > 1.0);
    float rim = bankProfile.y < 0.0 ? 0.0 : 1.0 - smoothstep(.1, 1.0 + 2.0 * fields.x, bankProfile.x);
    vec3 color = groundToneOf(bvec4(false, false, false, true), turf, worldMetres,
          fields.x, fields.y, fields.z, rim, 0.0);
    vec3 pigment = grassWeathering(terrainWear(fields, height, orm.r, face, normal));
    orm.g = mix(orm.g, .98, max(max(abs(pigment.r), abs(pigment.g)), abs(pigment.b)));
    return color * authoredPigmentGain(vec3(1.0) + pigment);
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
