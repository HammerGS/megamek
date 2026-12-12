// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// GpuTerrain.beachShore: edge centre in metres, water level, sign of the edge's slope in plan view.
uniform vec4 u_beachShore[48];
uniform float u_beachShoreCount;

// X is the dry margin (also for meadow roots), Y the broader fade into loose sand or river gravel.
// Measure the surface against each water level, even when the owner of a slope is a whole level higher.
vec2 beachCover(vec2 point, float level) {
    const float limit = 12.0;
    const float halfHeight = 7.5 * BOARD_HEX.y / BOARD_HEX.x;
    float nearest = 1e6;
    for (int i = 0; i < int(u_beachShoreCount + .5); i++) {
        vec4 edge = u_beachShore[i];
        bool horizontal = edge.w == 0.0;
        vec2 span = vec2(horizontal ? 7.5 : 3.75, edge.w * halfHeight);
        float scale = horizontal ? 1.0 / (7.5 * 7.5) : 1.0 / (3.75 * 3.75 + halfHeight * halfHeight);
        vec2 offset = point - edge.xy;
        offset -= span * clamp(dot(offset, span) * scale, -1.0, 1.0);
        // The beach climbs at most a quarter level. Include the rise in the distance before choosing the edge.
        float rise = (level - edge.z) * (limit / .25);
        nearest = min(nearest, dot(offset, offset) + rise * rise);
        if (nearest <= 1.5 * 1.5) return vec2(1.0);
    }
    if (nearest >= limit * limit) return vec2(0.0);
    float distance = sqrt(nearest);
    // Broad meanders on land. Over loose SAND the fine grain gives way to wind ripples across a wider band.
    // The same broad fade rounds the end of the sandy shelf into the river's pebbles.
    float reach = 4.0 + 4.0 * biomeNoise(point / 8.0) + 1.5 * biomeNoise(point / 3.0 + 17.0);
    float margin = 1.0 - smoothstep(reach - 2.5, reach + 2.5, distance);
    float drift = 1.0 - smoothstep(3.5, limit, distance);
    return vec2(margin, drift);
}

float sandOnSlope(float up) {
    return smoothstep(.25, .78, up);
}
