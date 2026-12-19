// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The live blasts' shock fronts (GpuArtilleryBlast#shocks): ground zero, the blast area's radius (negative for a
// conventional explosion's, which moves the plants alone and spreads no scorch) and the front's
// clock, on which every front reaches R (sqrt(1 + 3 t / SHOCK_SECONDS) - 1) (GpuArtilleryBlast#shockReach): plants bend,
// survivors sway and the scorch spreads as it passes.
#ifndef SHOCKS_DECLARED
#define SHOCKS_DECLARED
// SHOCK_SECONDS
#ifndef VK_BOARD
uniform vec4 u_shocks[4];
uniform int u_shockCount;
#endif
#ifndef SHOCK_FRONT
#define SHOCK_FRONT(i) u_shocks[i]
#endif

// When the front of a blast of this radius reaches this distance, on its clock (GpuArtilleryBlast#shockArrival).
float shockArrival(float distanceAway, float radius) {
    float share = clamp(distanceAway / radius, 0.0, 1.0);
    return SHOCK_SECONDS * share * (2.0 + share) / 3.0;
}

// 0 where live blasts cover this point and none of their fronts has reached it yet, whose scorch is not there yet; else
// 1: an earlier blast's scorch stays once its front has passed.
float shockReached(vec2 world) {
    float reached = 1.0;
    for (int i = 0; i < u_shockCount; i++) {
        vec4 front = SHOCK_FRONT(i);
        float d = distance(world, front.xy);
        if (d >= front.z) { continue; }
        if (front.w >= shockArrival(d, front.z)) { return 1.0; }
        reached = 0.0;
    }
    return reached;
}

// The blast wind here, horizontal: away from each ground zero within its area, strongest near it, a gust that rises
// within a tenth of a second of its front passing, swings back once toward ground zero and dies down over two seconds
// of the front's clock (sooner for a smaller blast).
// Its length is the share of a full flattening, about 3 near ground zero.
vec2 shockWind(vec2 world) {
    vec2 wind = vec2(0.0);
    for (int i = 0; i < u_shockCount; i++) {
        vec4 front = SHOCK_FRONT(i);
        vec2 away = world - front.xy;
        float d = length(away);
        if (d >= abs(front.z) || d < 1e-3) { continue; }
        float since = front.w - shockArrival(d, abs(front.z));
        if (since <= 0.0) { continue; }
        float near = 1.0 - d / abs(front.z);
        float gust = (1.0 - exp(-since / .04)) * exp(-since / .9) * cos(since * 2.6);
        wind += away / d * 3.0 * near * near * gust;
    }
    return wind;
}
#endif
