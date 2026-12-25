// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec4 weights;
layout(location=3) flat in vec2 maskRegion;
layout(location=4) flat in uint owner;
layout(location=5) in float drySoil;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=6) uniform sampler2DArray u_mask;
layout(binding=15) uniform sampler meshFilter;
layout(location=0) out vec4 growth;
layout(location=1) out uint outID;

// MAP_GROWTH

void main() {
    // Match the visible road coat's coverage, including the limits of its atlas cell.
    float maskLayer = maskRegion.x;
    if (maskLayer == -2.0) {
        // A world-anchored threshold thins soft edges while preserving the owner's integer attachment.
        vec2 cell = floor(world.xy / u_groundMap.w);
        float threshold = fract(52.982 * fract(dot(cell, vec2(.06711056, .00583715))));
        float alpha = textureLod(sampler2DArray(albedoMap, meshFilter), vec3(weights.xy, maskRegion.y), 0.0).a;
        if (alpha * weights.w <= threshold) { discard; }
    } else if (maskLayer >= 0.0) {
        if (any(lessThan(weights.zw, vec2(0.0))) || any(greaterThan(weights.zw, vec2(1.0)))) { discard; }
        vec3 at = vec3(weights.xy, floor(maskLayer));
        float cleared = textureLod(u_mask, at, 0.0).r;
        int tag = int(round(fract(maskLayer) * 64.0));
        if ((tag & 15) == 3) {
            float across = roadAcross(at, maskRegion.y);
            cleared = trackClearing(across, cleared, (tag & 16) == 0);
        }
        if (cleared < .5) { discard; }
    }
    outID = owner;
    if (owner == 0u) {
        growth = vec4(0.0);
    } else {
        vec3 shares = weights.xyz;
        if (min(shares.x, drySoil) > .0001) {
            shares.x += meadowShift(world.xy / u_metre, shares.x, drySoil);
        }
        growth = groundGrowth(world / u_metre, direction, shares / max(weights.w, .00001));
    }
}
