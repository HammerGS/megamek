#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// OCEAN_SPECTRUM
uniform sampler2D u_from;    // h0(k) in red and green, conj(h0(-k)) in blue and alpha: the sea a change of wind
uniform sampler2D u_to;      // left, and the one it is heading for
uniform float u_blend;       // eased progress from one to the other; every wave keeps its phase throughout
uniform float u_time;
uniform float u_loop;        // every frequency is a multiple of this, so the clock can wrap without a jump
uniform float u_gravity;     // scenario acceleration, metres per second squared
uniform vec3 u_patches;      // metres each cascade repeats over
uniform int u_size;          // texels along a side of one cascade
uniform bool u_water;

void main() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    int cascade = texel.x / u_size;
    float extent = cascade == 0 ? u_patches.x : cascade == 1 ? u_patches.y : u_patches.z;
    vec4 initial = mix(texelFetch(u_from, texel, 0), texelFetch(u_to, texel, 0), u_blend);
    vec2 k = 6.2831853 * (vec2(texel.x - cascade * u_size, texel.y) - 0.5 * float(u_size)) / extent;
    fragColor = oceanSpectrum(initial, k, u_gravity, u_loop, u_time, u_water);
}
