#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The ground map's ground (GpuGroundMap): how much grows on the drawn ground, by what it is drawn as. Red is the
// meadow's share, green earth tundra's sward's, blue the ground a tundra tussock can stand on, alpha a field's crops.
// Its depth is the ground's height.

// The board hex holding a point, in metres: its column's, or the previous column's where that one's corner reaches in.
ivec2 boardHexAt(vec2 point) {
    const float width = 30.0, height = 30.0 * BOARD_HEX.y / BOARD_HEX.x;
    float across = point.x / (width * .75);
    int column = int(floor(across));
    ivec2 hex = ivec2(column, int(floor(-point.y / height - mod(float(column), 2.0) * .5)));
    if (fract(across) < 1.0 / 3.0) {
        ivec2 left = ivec2(column - 1, int(floor(-point.y / height - mod(float(column - 1), 2.0) * .5)));
        if (biomeHexDistance(point - boardHexCenter(left.x, left.y)) < biomeHexDistance(point - boardHexCenter(hex.x, hex.y))) {
            hex = left;
        }
    }
    return hex;
}

// World coordinates in metres, and the shares of grass, earth and snow at this point.
vec4 groundGrowth(vec3 world, vec3 normal, vec3 land) {
    // Its hex's ground may grow none (the table's blue, GpuBiomeSurface): frozen land is a coat of ice over it (1, or
    // black ice's 3), and bit 2 marks where a building stands or stood and scorched, airless or new-formed ground.
    ivec2 hex = boardHexAt(world.xy);
    if (all(greaterThanEqual(hex, ivec2(0))) && all(lessThan(hex, u_board))
          && (int(boardHex(hex).b * 255.0 + .5) & 7) != 0) {
        return vec4(0.0);
    }
    // The turf's own thresholds: cover thins where another ground mixes in and on steep faces.
    float up = normalize(normal).z, slope = smoothstep(.6, .95, up);
    float grass = land.x;
    // A biome's ground lies over the turf: fields, marsh and mud grow their own cover, tundra its sward.
    vec4 cover, fringe;
    float tundra;
    biomeCoverage(world, 14.0, 0.0, cover, fringe, tundra);
    float meadow = grass * smoothstep(.55, .9, grass) * slope * (1.0 - clamp(dot(cover, vec4(1.0)) + tundra, 0.0, 1.0));
    if (meadow > 0.0) {
        meadow *= 1.0 - woodlandCover(owner, world, up).x;
        meadow *= 1.0 - foundationWear(foundationDistance(owner, world.xy), world.xy);
        loadBeach(owner);
    }
    float level = world.z * u_metre / u_levelHeight;
    if (meadow > 0.0 && u_beachShoreCount > 0.0) {
        meadow *= 1.0 - beachCover(world.xy, level).x * sandOnSlope(up);
    }
    // Earth tundra: its carpets where no pavement lies, clear of the Snow theme's remnants.
    float earth = tundra * land.y * (1.0 - land.z * smoothstep(.55, .72, biomeNoise(world.xy / 8.0 + 29.0)));
    float sward = earth * tundraSward(world.xy);
    // A field's plants stand where it is cultivated and level.
    return vec4(meadow, sward * smoothstep(0.0, .6, sward) * slope, earth * slope, cover.x * smoothstep(.90, .94, up));
}
