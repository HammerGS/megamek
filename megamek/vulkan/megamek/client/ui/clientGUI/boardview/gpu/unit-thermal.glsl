// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// COLOR_SPACE

vec3 thermalPalette(float heat) {
    // Decode authored endpoints before interpolation in linear light.
    vec3 colors[7] = vec3[7](toLinear(vec3(.025, .055, .85)), toLinear(vec3(.32, .015, 1.0)),
          toLinear(vec3(.85, .015, .58)), toLinear(vec3(1.0, .035, .06)), toLinear(vec3(1.0, .40, .015)),
          toLinear(vec3(1.0, .90, .12)), toLinear(vec3(1.0, 1.0, .94)));
    float index = clamp(heat, 0.0, 1.0) * 6.0;
    int low = min(int(index), 5);
    return mix(colors[low], colors[low + 1], smoothstep(0.0, 1.0, index - float(low)));
}

// Relative XY uses the horizontal half-extents. Z is normalized height or -1 for a flat sprite.
vec3 thermalColor(float intensity, vec3 relative, float facing) {
    float height = relative.z;
    float core = height < 0.0 ? 1.0 : smoothstep(.08, .65, height) * (1.0 - .18 * smoothstep(.82, 1.0, height));
    // Formation bounds span several bodies. Distance from their common centre says nothing about a trooper's heat.
    if (intensity > 0.0) { core *= mix(.45, 1.0, exp(-1.4 * dot(relative.xy, relative.xy))); }
    float heat = abs(intensity) * mix(.28, 1.0, core) + .035 * facing;
    return thermalPalette(heat) * mix(.78, 1.0, facing);
}
