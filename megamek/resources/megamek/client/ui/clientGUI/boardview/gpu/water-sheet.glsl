// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The clear lip grows threads of entrained air. Farther down, a thinning sheet separates into
// ropes and breaks into tumbling foam. Its broad channels drive spray at the same arrival time.
struct FallingWater {
    float cover;
    float air;
    float white;
    float light;
    float volume;
};

vec3 fallNoise(sampler2DArray detail, float layer, vec2 uv, vec2 scale, vec2 dx, vec2 dy) {
    return textureGrad(detail, vec3(uv * scale, layer), dx * scale, dy * scale).rgb - .5;
}

FallingWater fallingWater(sampler2DArray detail, float layer, vec2 uv, vec2 dx, vec2 dy, vec3 channel) {
    float drop = channel.r, rate = channel.b;
    float flight = max(0.0, uv.y);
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
    float air = smoothstep(.0, .98, flight + .26 * rate);
    float detailFlow = mix(.57 * ribbons + .43 * threads, .56 * clumps + .44 * froth, .17 + .57 * foot);
    float mass = volume + .58 * ribbons + .38 * threads + .26 * eddy.z + foot * .34 * clumps;
    float rim = smoothstep(.02, .40, mass) * smoothstep(.0, .21, channel.g);
    float cover = mix(1.0, rim, smoothstep(.0, .13, drop));
    float white = smoothstep(.18, .84, .76 * air + .22 * mass + .14 * sweep.b + .95 * detailFlow);
    float light = clamp(.48 + .38 * volume + .38 * sweep.b + .32 * eddy.z + 1.14 * detailFlow + .32 * froth, .24, 1.36);
    return FallingWater(cover, air, white, light, volume);
}
