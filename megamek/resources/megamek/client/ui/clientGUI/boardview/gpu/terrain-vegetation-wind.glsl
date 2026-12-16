// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#if !defined(VK_BOARD) && !defined(INSTANCE_SWAY) && !defined(MEADOW_SURFACE)
// SHOCKS
uniform vec3 u_wind;
uniform vec2 u_prevailingDirection;
uniform float u_worldMetre;
uniform float u_metre;
uniform float u_vegetationPhase;
#endif

// All vegetation shares the same travelling gust. The renderer integrates speed so changing strength cannot jump phase.
float windWave(vec2 metres, vec2 prevailing, float phase) {
    // Propagate along the prevailing bearing. Rotating the wavefront on each gust would whip
    // distant plants back and forth about the board origin. The bend follows the local wind.
    float wave = dot(metres, prevailing) * .13 - phase;
    // A shorter oblique front breaks up long, parallel bands. The second harmonic meets the
    // main wave at the same speed downwind and stays continuous across the phase wrap.
    float crosswind = dot(metres, vec2(-prevailing.y, prevailing.x));
    return .72 * sin(wave) + .28 * sin(2.0 * wave + .68 * crosswind);
}

// The broad front moves the whole crown. Stiffer stems travel at most three percent of their height.
vec2 treeLean(vec2 metres, vec2 prevailing, float phase, vec2 wind) {
    return wind * (.018 + .012 * windWave(metres, prevailing, phase));
}

// Faster fronts travel with the broad gust. Integer harmonics keep the phase wrap continuous.
// The direction here is in inverse world metres. Keep local coordinates independent of camera and LOD.
vec4 crownWaves(vec2 root, vec2 bearing, float phase, float strength) {
    float wave = dot(root, bearing) * .13 - phase;
    float side = dot(root, vec2(-bearing.y, bearing.x));
    return vec4(3.0 * wave + .47 * side, 5.0 * wave - .91 * side, strength, length(bearing));
}

#ifdef MEADOW_SURFACE
// The same front tips the unresolved blades and the grass mesh. Fade before the short
// wave (about nine metres between crests) is too narrow for two samples per cycle.
float canopyWind(vec2 metres, float pixelMetres) {
    float strength = u_wind.z * (1.0 - smoothstep(1.5, 4.0, pixelMetres));
    if (strength <= 0.0) { return 0.0; }
    return strength * windWave(metres, u_prevailingDirection, u_vegetationPhase);
}

vec3 meadowNormal(vec3 normal, vec2 metres, float pixelMetres, float grass) {
    if (grass <= 0.0) { return normal; }
    float wave = canopyWind(metres, pixelMetres);
    if (wave == 0.0) { return normal; }
    return normalize(normal + vec3(u_wind.xy * (.12 * grass * wave), 0.0));
}
#elif !defined(INSTANCE_SWAY)
float vegetationGust(vec2 root) {
    return windWave(root / u_metre, u_prevailingDirection, u_vegetationPhase);
}
#endif
