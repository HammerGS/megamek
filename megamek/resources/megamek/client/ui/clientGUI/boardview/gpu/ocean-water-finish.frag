#version 330 core
layout(location = 0) out vec4 fragColor; // longest cascade: slope XY, height in metres, persistent foam
layout(location = 1) out vec4 chop;      // middle cascade, the same channels
layout(location = 2) out vec4 ripple;    // shortest cascade: slope XY, height in metres; A: open sea's whiteness
layout(location = 3) out vec4 shape;     // longest cascade: choppy displacement XY and height in metres, compression
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Water's cascades after the transform: the displaced surface's slopes, where crests fold, and the foam they leave.
// OCEAN_FINISH
uniform sampler2D u_previous0; // last frame's result of the foaming cascades
uniform sampler2D u_previous1;
uniform vec3 u_texels;         // metres per texel of each cascade
uniform vec3 u_patches;        // metres each cascade repeats over
uniform vec3 u_choppiness;
uniform float u_delta;         // seconds since the last frame
uniform vec2 u_drift;          // metres the foam travels downwind this frame
uniform vec2 u_downwind;       // unit direction of the eased wind
uniform sampler2D u_foam;      // R, G: compression at which the swell's and the chop's foam seeds (ocean-foam.frag)

// OCEAN_CREST

// Foam drifts downwind and thins over several seconds after the crest has passed. It spreads mostly along the wind,
// drawing out the streaks a sea leaves behind its breakers; as the wind turns, new streaks follow it. Whitecaps seed
// on crests compressed beyond the seeding level, which keeps the cover this wind calls for.
float foam(Crest crest, sampler2D previous, float extent, float seeding) {
    vec2 uv = (gl_FragCoord.xy / float(u_size)) - u_drift / extent;
    vec2 along = u_downwind / float(u_size), across = vec2(-along.y, along.x) * .5;
    float old = textureLod(previous, uv, 0.0).a;
    float spread = (textureLod(previous, uv + along, 0.0).a + textureLod(previous, uv - along, 0.0).a) * .35
          + (textureLod(previous, uv + across, 0.0).a + textureLod(previous, uv - across, 0.0).a) * .15;
    float breaking = smoothstep(seeding, seeding + .23, crest.compression);
    return max(breaking, mix(old, spread, min(u_delta * 1.4, .35)) * exp(-u_delta / 4.0));
}

// How white the open sea shows where the foam is this dense, up close: water-pool.glsl's lace, averaged over its
// noise, to within 0.03.
float whiteness(float foam) {
    return smoothstep(.36, 1.42, foam);
}

void main() {
    Crest longest = crest(ivec2(gl_FragCoord.xy), 0, u_texels.x, u_choppiness.x);
    Crest middle = crest(ivec2(gl_FragCoord.xy), 1, u_texels.y, u_choppiness.y);
    Crest shortest = crest(ivec2(gl_FragCoord.xy), 2, u_texels.z, u_choppiness.z);
    vec2 seeding = texelFetch(u_foam, ivec2(0), 0).rg;
    fragColor = vec4(longest.shading.xyz, foam(longest, u_previous0, u_patches.x, seeding.x));
    chop = vec4(middle.shading.xyz, foam(middle, u_previous1, u_patches.y, seeding.y));
    // The two independent fields combine as the surface combines them over open water; their mean, the smallest
    // mipmap level, is the share of the sea showing whitecaps (ocean-foam.frag).
    ripple = vec4(shortest.shading.xyz, whiteness(max(fragColor.a, chop.a * .8)));
    shape = vec4(longest.displacement, longest.shading.z, longest.compression);
}
