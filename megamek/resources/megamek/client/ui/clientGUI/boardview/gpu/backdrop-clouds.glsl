// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
float backdropHash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

float backdropNoise(vec2 p) {
    vec2 cell = floor(p), t = fract(p);
    t = t * t * (3.0 - 2.0 * t);
    return mix(mix(backdropHash(cell), backdropHash(cell + vec2(1, 0)), t.x),
          mix(backdropHash(cell + vec2(0, 1)), backdropHash(cell + vec2(1, 1)), t.x), t.y);
}

vec3 backdropClouds(vec2 board) {
    float cloud = backdropNoise(board * 0.22) * 0.7 + backdropNoise(board * 0.61) * 0.3;
    return mix(vec3(0.16, 0.34, 0.59), vec3(0.7, 0.77, 0.83),
          smoothstep(0.48, 0.82, cloud) * 0.75);
}
