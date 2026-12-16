// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// GpuTerrain.beachShore: centre in metres, water level, edge slope (+4 for dry sand guidance only).
#ifdef VK_BOARD
int beachFirst;
float u_beachShoreCount;

void loadBeach(uint owner) {
    u_beachShoreCount = 0.0;
    if (owner == 0u || u_beachMaterial.x < 0.0) { return; }
    int base = int(u_beachDirectory) * 4;
    int at = base + int(owner);
    float start = intBitsToFloat(u_surfaceData[at - 1]);
    u_beachShoreCount = intBitsToFloat(u_surfaceData[at]) - start;
    beachFirst = base + int(start) * 4;
}

vec4 beachEdge(int i) {
    int at = beachFirst + 4 * i;
    return intBitsToFloat(ivec4(u_surfaceData[at], u_surfaceData[at + 1], u_surfaceData[at + 2], u_surfaceData[at + 3]));
}
#else
uniform vec4 u_beachShore[48];
uniform float u_beachShoreCount;
vec4 beachEdge(int i) { return u_beachShore[i]; }
#endif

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
        vec4 edge = beachEdge(i);
        if (edge.w > 2.0) continue;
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

// Only for exposed SAND. Blend segment offsets so the crests turn gradually around a point.
vec3 sandBank(vec2 point, float level) {
    float closest = 625.0;
    vec4 samples = vec4(0.0);
    for (int i = 0; i < int(u_beachShoreCount + .5); i++) {
        vec4 edge = beachEdge(i);
        if (edge.w > 2.0) edge.w -= 4.0;
        vec3 offset = beachOffset(point, level, edge);
        float d2 = dot(offset, offset);
        closest = min(closest, d2);
        float w = max(0.0, 1.0 - d2 / 625.0);
        w *= w;
        samples += vec4(offset.xy, d2, 1.0) * (w * w);
    }
    if (samples.w < 1e-6) return vec3(0.0, 0.0, 25.0);
    vec3 mean = samples.xyz / samples.w;
    // Flat at the wet edge and where opposing shores cancel on narrow spits.
    vec2 across = mean.xy * inversesqrt(max(dot(mean.xy, mean.xy), 36.0));
    return vec3(across * smoothstep(4.0, 42.0, closest), sqrt(mix(mean.z, closest, .25)));
}

float sandOnSlope(float up) {
    return smoothstep(.25, .78, up);
}

float beachShelf(float depth, vec2 fields) {
    return 1.0 - smoothstep(.25, .6, depth + (dot(fields, vec2(.35, .65)) - .5) * .15);
}

// Pebble crowns break through first. Keep both ends of the fade exact.
float beachWeight(float share, float grain, float bed) {
    return clamp(share + (grain - bed) * 1.5 * share * (1.0 - share), 0.0, 1.0);
}

// The cross-shore coordinate turns the crests along a bend. Grain stays fixed in world space.
void beachRidges(vec3 bank, vec3 fields, float dry, float footprint, float grain, inout vec2 xy, inout vec3 tone) {
    if (dry <= 0.0) { return; }
    float phase = 2.8 * bank.z + dot(fields, vec3(7.0, 1.5, 3.0));
    float strength = dot(bank.xy, bank.xy) * (1.0 - smoothstep(11.0, 18.0, bank.z))
          * (1.0 - smoothstep(.26, .8, footprint)) * (.5 + fields.x) * dry;
    float crest = sin(phase);
    // A short, steeper lee face and a little more dark grit in the hollows.
    xy -= bank.xy * vec2(1.0, -1.0) * (.13 * strength * cos(phase) * (.9 + crest * .62));
    float trough = smoothstep(.22, 1.0, -crest + (.5 - grain) * 1.5);
    tone *= 1.0 + strength * (.065 - .24 * trough);
}
