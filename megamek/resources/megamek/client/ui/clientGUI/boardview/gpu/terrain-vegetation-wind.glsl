// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifndef VK_BOARD
// SHOCKS
uniform vec3 u_wind;
uniform vec2 u_prevailingDirection;
uniform float u_worldMetre;
uniform float u_vegetationPhase;
#endif

// All vegetation shares the same travelling gust. The renderer integrates speed so changing strength cannot jump phase.
float vegetationGust(vec2 root) {
    // Propagate along the prevailing bearing. Rotating the wavefront on each gust would whip
    // distant plants back and forth about the board origin. The bend follows the local wind.
    vec2 metres = root / u_worldMetre;
    float wave = dot(metres, u_prevailingDirection) * .13 - u_vegetationPhase;
    // A shorter oblique front breaks up long, parallel bands. The second harmonic meets the
    // main wave at the same speed downwind and stays continuous across the phase wrap.
    float crosswind = dot(metres, vec2(-u_prevailingDirection.y, u_prevailingDirection.x));
    return .72 * sin(wave) + .28 * sin(2.0 * wave + .68 * crosswind);
}
