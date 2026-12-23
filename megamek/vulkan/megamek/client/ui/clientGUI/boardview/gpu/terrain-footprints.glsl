// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// VulkanScene.groundRanges stores a pair of adjacent vector offsets for a one-based hex ID.
// Both the soil and the grass planting pass use these records, including across chunk seams.
ivec2 groundRange(float directory, uint owner) {
    int base = int(directory) * 4;
    int at = base + int(owner);
    return base + 4 * ivec2(intBitsToFloat(u_surfaceData[at - 1]), intBitsToFloat(u_surfaceData[at]));
}

vec4 groundRecord(int at) {
    return intBitsToFloat(ivec4(u_surfaceData[at], u_surfaceData[at + 1], u_surfaceData[at + 2], u_surfaceData[at + 3]));
}

// Share of woodland floor, then the contact shade directly around the trunks.
// Height keeps a tree above the lip from painting the ground at the foot of a cliff.
vec2 woodlandCover(uint owner, vec3 point, float up) {
    if (u_rootDirectory < 0.0 || owner == 0u || up <= .60) { return vec2(0.0); }
    ivec2 range = groundRange(u_rootDirectory, owner);
    float sky = 1.0, trunk = 1.0;
    for (int i = range.x; i < range.y; i += 4) {
        vec4 root = groundRecord(i);
        vec3 delta = point - root.xyz;
        float d2 = dot(delta, delta);
        // Sparse crowns leave grassy gaps. Overlapping crowns accumulate a deeper layer.
        sky *= min(1.0, d2 * root.w * root.w);
        trunk = min(trunk, d2);
    }
    if (sky >= 1.0) { return vec2(0.0); }
    float drift = .56 * biomeNoise(point.xy / 2.8) + .44 * biomeNoise(point.xy / .67 + 13.0);
    float cover = 1.0 - sky;
    float litter = smoothstep(.01, .96, cover + 2.55 * cover * sky * (drift - .5));
    float shade = 1.0 - smoothstep(.07, .95, trunk);
    return vec2(litter, shade) * smoothstep(.60, .89, up);
}
