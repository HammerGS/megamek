// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Value noise and its analytic slope. Hash the four corners together, with the same integers on each GPU.
vec3 backdropNoise(vec2 p) {
    uvec2 cell = uvec2(ivec2(floor(p)));
    uvec4 key = cell.x * 1597334677u + cell.y * 3812015801u
          + uvec4(0u, 1597334677u, 3812015801u, 1114383182u);
    key = (key ^ (key >> 16u)) * 2246822519u;
    key = (key ^ (key >> 13u)) * 3266489917u;
    vec4 corners = vec4(key >> 8u) * (1.0 / 16777216.0);
    vec2 f = fract(p);
    vec2 t = f * f * (3.0 - 2.0 * f);
    vec2 rows = mix(corners.xz, corners.yw, t.x);
    vec2 slope = vec2(mix(corners.y - corners.x, corners.w - corners.z, t.y), rows.y - rows.x);
    return vec3(mix(rows.x, rows.y, t.y) - .5, slope * (6.0 * f * (1.0 - f)));
}

vec3 backdropClouds(vec2 board, float footprint, vec3 light) {
    // BoardClouds advances .18 noise cells per second at full wind, with 1.6 hex widths per cell.
    // Advect the density and its lighting together, leaving the picking plane anchored to the board.
    board -= u_waterDrift * (.18 * 1.6);
    vec2 p = board * .58 + vec2(12.3, 41.7);
    mat2 turn = mat2(.8, -.6, .6, .8);
    mat2 basis = mat2(1.0);
    float density = .44;
    vec2 slope = vec2(0.0);
    float weight = .74;
    for (int i = 0; i < 6; i++) {
        float visible = 1.0 - smoothstep(.36, .88, footprint);
        if (visible == 0.0) { break; }
        vec3 layer = backdropNoise(p);
        density += layer.x * (visible * weight);
        slope += (layer.yz * basis) * visible;
        p = turn * p * 2.07 + 7.1;
        basis = turn * basis * .78;
        weight *= .53;
        footprint *= 2.07;
    }
    float cover = smoothstep(.34, .63, density);
    float facing = dot(normalize(vec3(-slope * 1.25, 1.0)), light);
    vec3 sky = mix(vec3(.105, .255, .52), vec3(.27, .48, .72), smoothstep(.10, .48, density));
    vec3 cloud = mix(vec3(.40, .54, .69), vec3(.92, .95, .98),
          smoothstep(.0, 1.0, facing * .65 + density * .6));
    return mix(sky, cloud, cover);
}
