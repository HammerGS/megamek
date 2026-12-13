// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Dry land tops. The caller supplies world derivatives before any material branches or coverage tests.
void fieldSurface(vec3 worldMetres, vec3 dx, vec3 dy, vec3 face, vec3 V,
      inout vec4 base, inout vec3 orm, inout vec3 N) {
    if (face.z <= .65) { return; }
    vec4 cover, fringe;
    float tundra;
    biomeCover(worldMetres, face, false, 99.0, 0.0, length(abs(dx.xy) + abs(dy.xy)), cover, fringe, tundra);
    if (fringe.x < .0001) { return; }

    pixelMetres = max(max(length(dx), length(dy)), 1e-4);
    float broad, grain;
    fieldNoise(worldMetres.xy, pixelMetres, broad, grain);

    // Match biomePlanar and planarFinish. Height and finish share two rotated repeats and their mip levels.
    const mat2 turn = mat2(.8253, .5646, -.5646, .8253);
    vec4 soil = u_terrain[int(u_soilSlot)];
    vec3 uv = vec3(worldMetres.xy * vec2(soil.y, -soil.y), soil.x);
    vec3 wide = vec3(turn * uv.xy / 2.37 + .31, soil.x);
    float texels = soil.y * float(textureSize(u_albedo, 0).x);
    float lod = .5 * log2(max(1.0, max(dot(dx.xy, dx.xy), dot(dy.xy, dy.xy)) * texels * texels));
    float wideLod = max(0.0, lod - log2(2.37));
    float height = mix(textureLod(u_albedo, uv, lod).a, textureLod(u_albedo, wide, wideLod).a, broad);
    FieldFloor field = fieldFloor(worldMetres.xy, dx.xy, dy.xy, pixelMetres, V.z,
          cover.x, fringe.x, broad, grain, base.a, height);
    if (field.amount > 0.0) {
        base.rgb = mix(base.rgb, field.color, field.amount);
        vec3 finish = mix(textureLod(u_finish, uv, lod).rgb, textureLod(u_finish, wide, wideLod).rgb, broad);
        orm = mix(orm, finish * vec3(1.0, soil.zw), field.amount);
        // Only the first repeat contributes relief. Its tangent axes are world +X and -Y.
        vec2 xy = textureLod(u_normal, uv, lod).rg * 2.0 - 1.0;
        float z = sqrt(max(0.0, 1.0 - dot(xy, xy)));
        vec3 soilNormal = normalize(vec3(face.x + xy.x, face.y - xy.y, face.z * z));
        N = normalize(mix(N, soilNormal, field.amount));
    }
    N = normalize(N + vec3(field.slope, 0.0));
    orm.r *= field.cavity;
}
