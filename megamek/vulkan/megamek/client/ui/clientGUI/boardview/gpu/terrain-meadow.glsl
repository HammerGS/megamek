// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Shared continuous variation for the ground colour and blade shape, without cutting bare holes in a meadow.
vec2 meadowAcross(vec2 p) {
    return vec2(dot(p, vec2(.76, -.65)), dot(p, vec2(.65, .76)));
}

float meadowCover(vec2 metres, out float light) {
    // Tall swathes break into smaller tufts. The same patches shade the grass below the moving tips.
    vec2 p = meadowAcross(metres);
    vec3 warp = textureLod(u_surfaceNoise, rainNoiseAt(metres / 448.0), 0.0).rgb;
    const vec2 period = vec2(367.0, 157.0);
    vec2 uv = (p + 3.6 * warp.xy) / period;
    float field = textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0).g;
    float tuft = textureLod(u_surfaceNoise, rainNoiseAt(p / 70.0 + .317), 0.0).b;
    // The top of a swathe catches light as the neighbouring hollow falls into shade.
    vec3 sun = normalize(-u_light[2].xyz);
    float ahead = textureLod(u_surfaceNoise, rainNoiseAt(uv + meadowAcross(sun.xy) * 1.43 / period), 0.0).g;
    light = 1.0 + clamp(1.35 * (field - ahead), -.33, .32) * smoothstep(.0, .35, sun.z);
    return smoothstep(.26, .76, .23 * warp.z + .50 * field + .27 * tuft);
}

float meadowVigour(float stand, float tuft) {
    return smoothstep(.29, .89, .40 * stand + .60 * tuft);
}

// Offset from the corner of a one-metre cell, and vigour of the clump rooted there.
vec3 meadowTuft(ivec2 cell) {
    float seed = biomeHash(cell);
    return vec3(.5 + .66 * (fract(seed * vec2(23.41, 356.7)) - .5), seed);
}
