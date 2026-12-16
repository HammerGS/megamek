// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The upper hex records only edges that actually emitted spray. Follow the same six
// compass directions as BoardGeometry, including the half-row offset of odd columns.
float cliffSpray(int owner, ivec2 pool) {
    if (owner <= 0 || textureSize(u_hexes, 0).z < 2) return 0.0;
    ivec2 high = ivec2((owner - 1) / u_board.y, (owner - 1) % u_board.y);
    ivec2 delta = pool - high;
    if (delta == ivec2(0)) return 0.0;
    int row = 2 * delta.y + (pool.x & 1) - (high.x & 1);
    if (abs(delta.x) > 1 || abs(row) != 2 - abs(delta.x)) return 0.0;
    int side = row < 0 ? 0 : 3;
    if (delta.x > 0) side = row < 0 ? 1 : 2;
    if (delta.x < 0) side = row < 0 ? 5 : 4;
    // Packed big-endian, starting with north in the low nibble.
    vec4 rates = texelFetch(u_hexes, ivec3(high, 1), 0);
    int pair = int(rates[3 - side / 2] * 255.0 + .5);
    return float((pair >> ((side & 1) * 4)) & 15) / 15.0;
}

// Pigment stays dark after the reflective film drains. Reconstruct the last wash from the same
// phase as the breakers so pause, rewind and camera motion need no persistent wetness buffer.
vec4 shoreWetting(vec3 position, vec3 normal, vec2 profile, int owner, float rim, float pixel,
      sampler2DArray waterDetail, inout vec3 N) {
    float detail = 1.0 - smoothstep(.35, 1.2, pixel);
    if (detail <= 0.0) return vec4(0.0);
    float above = profile.x;
    float spray = 0.0;
    vec2 p = position.xy / u_boardScale.x;
    if (profile.y > 0.0) {
        // Exposed concrete and rock carry cliff distances. Find the water on the outside
        // of the face, past the irregular shoreline and any overhanging lip.
        vec2 samplePoint = p + normal.xy * .29;
        ivec2 pool = ivec2(boardHex(samplePoint * vec2(1.0, -BOARD_HEX.x / BOARD_HEX.y)));
        if (any(lessThan(pool, ivec2(0))) || any(greaterThanEqual(pool, u_board))) return vec4(0.0);
        vec4 tile = boardHex(pool);
        if ((int(tile.g * 255.0 + .5) & 15) == 0) return vec4(0.0);
        float level = round(tile.a * 255.0) - 64.0;
        above = (position.z - level * u_levelHeight + u_boardScale.x / BOARD_HEX.x) / u_metre;
        spray = cliffSpray(owner, pool);
        // Taller falls throw spray higher. A wind blowing into the cliff carries more mist onto it.
        if (spray > 0.0) {
            ivec2 source = ivec2((owner - 1) / u_board.y, (owner - 1) % u_board.y);
            float drop = round(boardHex(source).a * 255.0) - 64.0 - level;
            float drift = dot(normal.xy, u_seaWind.xy) * u_seaWind.z;
            spray = clamp(spray * (.78 + .98 * smoothstep(.0, 4.0, drop) - .36 * drift), 0.0, 1.0);
        }
    }
    if (above < -.55 || above > 2.3 + 9.0 * spray) return vec4(0.0);

    vec2 grain = (position.xy + position.z * vec2(.57, -.82)) / u_metre;
    float patchiness = biomeNoise(grain * 1.6) - .5;
    float runs = biomeNoise(position.xy / u_metre * 3.2 + position.z / u_metre * .17) - .5;
    float visible = detail * smoothstep(-.55, -.04, above);
    if (profile.y < 0.0 && normal.z > .52 && above < rim) {
        vec2 seaward = normal.xy / max(.08, length(normal.xy));
        // Keep the run-up on the sloping ground. The thin submerged overlap fills
        // the translucent edge where the water column fades into the bed.
        float height = above - (.044 * patchiness + .026 * runs) * detail * smoothstep(.0, .12, above);
        ShoreWave wave = shoreWave(waterDetail, p, seaward, -RUN_PER_RISE * height, pixel, 0.0);
        visible *= 1.0 - smoothstep(.68 * rim, rim, above);
        visible *= smoothstep(.025, .21, u_seaWind.z);
        float cover = visible * smoothstep(.52, .86, normal.z) * smoothstep(-.16, -.025, above);
        float layer = cover * wave.sheet * smoothstep(.0, .30, u_seaWind.z)
              * (1.0 - smoothstep(.0, .24, above) * .57);
        vec3 ripple = vec3(seaward * (.065 + .25 * wave.slope) + .12 * vec2(patchiness, runs), 1.0);
        N = normalize(mix(N, ripple, .90 * layer));
        return vec4(visible * max(.66 * wave.sheet, .57 * wave.damp),
              visible * max(wave.sheet, .27 * wave.damp), layer * .67, cover * wave.foam);
    }
    CoastSet waves = coastSet(p, 0.0);
    float wash = coastRun(waves, 0.0);
    float reach = coastReach();
    float edge = above - (.22 * patchiness + .20 * runs) * detail;
    float blur = .075 + .55 * pixel;
    float front = .06 + reach * wash;
    if (profile.y > 0.0 && u_seaWind.z > .21) {
        float leap = max(coastImpact(normal.xy, waves.power.x) * coastSurge(waves.age - COAST_HIT),
              coastImpact(normal.xy, waves.power.y) * coastSurge(waves.age + COAST_STEP - COAST_HIT));
        front += leap * (.89 + .68 * runs + .37 * patchiness);
    }
    float film = 1.0 - smoothstep(front - blur, front + blur, edge);
    // The fast front deposits a film and then a slower capillary stain remains.
    float trail = coastRun(waves, .83);
    float damp = 1.0 - smoothstep(.12 + reach * .51, .35 + reach * (1.10 + .38 * trail) + blur, edge);
    float mist = 0.0;
    if (spray > 0.0) {
        // The wall stays soaked behind the plunge. Smaller rivulets drain down the rock between impacts.
        float trickle = biomeNoise(grain * vec2(1.7, .9) + vec2(.12, .53) * u_fallTime);
        float fringe = edge - spray * (2.7 * runs + 1.6 * patchiness + .7 * trickle);
        mist = sqrt(spray) * (1.0 - smoothstep(.72, 1.45 + 7.1 * spray, fringe));
    }
    if (profile.y < 0.0) {
        // A beach rises from the drawn water to the surrounding land datum. Even a long surge
        // must drain before the profile ends there. Walls keep their independent splash height.
        float soak = .23 + .18 * trail + .27 * runs + .31 * patchiness;
        visible *= 1.0 - smoothstep(rim * soak, rim, above);
    }
    return visible * vec4(max(.64 * damp + .18 * film, .90 * mist), max(.84 * film, .89 * mist), 0.0, 0.0);
}
