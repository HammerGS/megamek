// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The clear lip grows threads of entrained air. Farther down, a thinning sheet separates into
// ropes and breaks into tumbling foam. Its broad channels drive spray at the same arrival time.
struct FallingWater {
    float cover;
    float spill;
    float air;
    float white;
    float light;
    float volume;
    vec2 ripple;
};

// Multiple scattering in the foam softens the rock's shadow. Direct reflections
// on clear streaks still use the local visibility of the light.
vec3 fallIrradiance(vec3 light, vec3 ambient, vec3 sunlight) {
    return mix(light, ambient + .58 * sunlight, .76);
}

// Break up the smooth reflection as the water rolls over the lip. The horizontal
// tangent vanishes at the upstream seam, where the pool still owns the normal.
vec3 fallNormal(vec3 n, vec2 ripple) {
    vec3 across = vec3(-n.y, n.x, 0.0);
    return normalize(n + across * ripple.x + cross(across, n) * ripple.y);
}

vec3 fallNoise(sampler2DArray detail, float layer, vec2 uv, vec2 scale, vec2 dx, vec2 dy) {
    return textureGrad(detail, vec3(uv * scale, layer), dx * scale, dy * scale).rgb - .5;
}

FallingWater fallingWater(sampler2DArray detail, float layer, vec2 uv, vec2 dx, vec2 dy, vec3 channel) {
    float drop = channel.r, rate = channel.b;
    float travel = uv.y;
    float flight = max(0.0, travel);
    uv.y -= u_fallTime;
    float volume = waterDischarge(uv.x, uv.y, channel.g);
    vec3 sweep = fallNoise(detail, layer, uv, vec2(1.0, .085), dx, dy);
    vec3 eddy = fallNoise(detail, layer, uv, vec2(1.0, .84), dx, dy);
    vec2 warp = uv + vec2(.075 * sweep.x, .08 * sweep.y) + (.011 + .028 * drop) * eddy.xy;
    float ribbons = fallNoise(detail, layer, warp, vec2(2.0, .21), dx, dy).b;
    float threads = fallNoise(detail, layer, warp + .022 * sweep.yz, vec2(6.0, .56), dx, dy).b;
    float clumps = fallNoise(detail, layer, warp, vec2(2.0, 1.24), dx, dy).b;
    float froth = fallNoise(detail, layer, warp + .046 * eddy.zx, vec2(5.0, 3.25), dx, dy).b;
    float foot = smoothstep(.48, 1.0, drop);
    // The flat approach belongs to the river. Individual tongues turn clear or frothy
    // at slightly different places as the same moving water rolls over the crest.
    float turbulence = .15 * eddy.y + .27 * ribbons + .12 * threads;
    float spill = smoothstep(-.15, .15, travel + turbulence * smoothstep(-.15, -.03, travel));
    // The shallow edges break into streaks as they turn over the rock. A deeper tongue
    // travels farther before it fills with air.
    float turn = smoothstep(-.16, .13, travel + .14 * eddy.y);
    float bubbles = turn * (.59 - .22 * rate + .28 * ribbons + .22 * threads);
    float air = mix(bubbles, 1.0, smoothstep(.0, .98, flight + .26 * rate));
    float detailFlow = mix(.57 * ribbons + .43 * threads, .56 * clumps + .44 * froth, .17 + .57 * foot);
    float mass = volume + .58 * ribbons + .38 * threads + .26 * eddy.z + foot * .34 * clumps;
    // Negative travel is the last stretch of river upstream of the crest. Gather it into
    // the fed channels here, so the dry shoulders never spill a full-width film down the wall.
    float thickness = channel.g;
    float neck = mass + .44 * thickness * (1.0 - smoothstep(.0, .42, flight));
    float rim = smoothstep(.02, .40, neck) * smoothstep(.04, .27, thickness);
    float cover = mix(1.0, rim, smoothstep(-.16, .0, travel + .06 * abs(eddy.x)));
    // The last bend dives into the churning pool. Break up the end along the same
    // moving clumps so a stream seen edge-on has no straight, bright bottom edge.
    cover *= 1.0 - smoothstep(.946 + .035 * clumps, 1.0, drop);
    float white = smoothstep(.18, .84, .76 * air + .22 * mass + .14 * sweep.b + .95 * detailFlow);
    float light = clamp(.48 + .38 * volume + .38 * sweep.b + .32 * eddy.z + 1.14 * detailFlow + .32 * froth, .24, 1.36);
    vec2 ripple = (.46 * eddy.xy + vec2(.24 * threads, .32 * froth)) * (1.0 - air);
    return FallingWater(cover, spill, air, white, light, volume, ripple);
}
