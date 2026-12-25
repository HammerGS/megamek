// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// VulkanScene.beachEdges: centre in metres, water level, edge slope.
int beachFirst;
float u_beachShoreCount;

void loadBeach(uint owner) {
    u_beachShoreCount = 0.0;
    if (owner == 0u || u_beachMaterial.x < 0.0) { return; }
    ivec2 range = groundRange(u_beachDirectory, owner);
    beachFirst = range.x;
    u_beachShoreCount = float((range.y - range.x) / 4);
}

// Offset from a shoreline segment in metres, including the rise away from its water level.
vec3 beachOffset(vec2 point, float level, vec4 edge) {
    const float halfHeight = 7.5 * BOARD_HEX.y / BOARD_HEX.x;
    bool horizontal = edge.w == 0.0;
    vec2 span = vec2(horizontal ? 7.5 : 3.75, edge.w * halfHeight);
    float scale = horizontal ? 1.0 / (7.5 * 7.5) : 1.0 / (3.75 * 3.75 + halfHeight * halfHeight);
    vec2 offset = point - edge.xy;
    offset -= span * clamp(dot(offset, span) * scale, -1.0, 1.0);
    // A beach can climb a quarter level over its 12 m reach.
    return vec3(offset, (level - edge.z) * 48.0);
}

// X is the dry margin (also for meadow roots), Y the broader fade into loose sand or river gravel.
vec2 beachCover(vec2 point, float level) {
    const float limit = 12.0;
    float nearest = 1e6;
    for (int i = 0; i < int(u_beachShoreCount + .5); i++) {
        vec4 edge = groundRecord(beachFirst + 4 * i);
        vec3 offset = beachOffset(point, level, edge);
        nearest = min(nearest, dot(offset, offset));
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

float beachShelf(float depth, vec2 fields) {
    return 1.0 - smoothstep(.25, .6, depth + (dot(fields, vec2(.35, .65)) - .5) * .15);
}

// Open sand keeps a common wind direction across hex edges. Perturb the phase
// of the broad drifts in metres without bending or stretching the scanned grain.
// Sand collects on a long windward face with a shorter, steeper lee.
vec2 sandDrifts(vec2 p, vec3 fields, float dry, float footprint, float grain, inout vec3 tone) {
    float strength = dry * (1.0 - smoothstep(.28, .82, footprint));
    if (strength <= 0.0) { return vec2(0.0); }
    const vec2 wind = vec2(.2249, .9744);
    float phase = 2.22 * dot(wind, p) + dot(fields, vec3(6.8, 1.5, 4.7))
          + 4.87 * biomeNoise(p * .094) + .63 * biomeNoise(p * .42);
    strength *= 1.37 + .77 * fields.x;
    float crest = sin(phase);
    float trough = smoothstep(.22, 1.0, -crest + (.5 - grain) * 1.5);
    tone *= 1.0 + strength * (.081 - .29 * trough);
    return -.26 * wind * (strength * cos(phase) * (.9 + crest * .62));
}
