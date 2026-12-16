#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Generate the wind's initial spectrum or freeze a wind transition part-way through.
uniform sampler2D u_gauss;  // RG: two independent standard normal deviates per texel, fixed for the session
uniform sampler2D u_from;   // blending: the spectra a transition runs between
uniform sampler2D u_to;
uniform float u_blend;      // 0..1 mixes from and to; negative generates the wind's spectrum
uniform int u_size;         // texels along a side of one cascade
uniform vec3 u_patches;     // metres each cascade repeats over
uniform vec2 u_directions;  // radians the wind sea and the swell travel toward
uniform vec4 u_sea;         // wind sea's JONSWAP peak (rad/s) and alpha, then the swell's
uniform float u_storm;      // art-directed amplitude of a storm sea
uniform float u_gravity;    // scenario acceleration, metres per second squared

vec2 gaussian(ivec2 texel) {
    return texelFetch(u_gauss, texel, 0).rg;
}

// OCEAN_INITIAL

void main() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    if (u_blend >= 0.0) {
        fragColor = mix(texelFetch(u_from, texel, 0), texelFetch(u_to, texel, 0), u_blend);
        return;
    }
    int cascade = texel.x / u_size;
    ivec2 index = ivec2(texel.x - cascade * u_size, texel.y);
    fragColor = oceanInitial(cascade, index);
}
