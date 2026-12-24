// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Dry seed heads collect in broad stands. Shorter clumps break up their edges.
// The same patches colour the turf and the blades without shading them as hills.
vec2 meadowCover(vec2 metres) {
    vec2 p = vec2(dot(metres, vec2(.76, -.65)), dot(metres, vec2(.65, .76)));
    vec3 region = textureLod(u_surfaceNoise, rainNoiseAt(p / 1970.0), 0.0).rgb;
    vec3 tuft = textureLod(u_surfaceNoise, rainNoiseAt((p + 5.0 * region.xy) / 52.0), 0.0).rgb;
    vec2 uv = (metres + 13.0 * region.xy + 1.8 * tuft.xy) / 284.0;
    vec3 growth = textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0).rgb;
    vec3 grass = textureLod(u_surfaceNoise, rainNoiseAt((metres + .38 * growth.xy) / 22.0), 0.0).rgb;
    float straw = smoothstep(.30, .76, .59 * region.z + .25 * growth.g + .11 * tuft.b + .05 * grass.b);
    float stand = smoothstep(.30, .71, .31 * growth.r + .23 * tuft.g + .27 * region.r + .19 * grass.r);
    return vec2(straw, stand);
}

// Group the warmer seed heads with the older grass. Leave open pockets between stands.
vec3 meadowTint(vec2 meadow) {
    return mix(vec3(.53, .89, 1.05), vec3(1.86, 1.29, 1.63), meadow.x) * mix(.54, 1.43, meadow.y);
}

float meadowVigour(float stand, float tuft) {
    return smoothstep(.29, .89, .40 * stand + .60 * tuft);
}

// Local position and vigour in the metre cells of the tall grass and the half-metre cells beneath.
vec3 meadowTuft(ivec2 cell, bool small) {
    float seed = biomeHash(small ? cell + ivec2(71, 59) : cell);
    return vec3(.5 + .79 * (fract(seed * vec2(23.41, 356.7)) - .5), seed);
}
