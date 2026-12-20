// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Material detail is finer than the silhouette. Keep the coverage mip identical for colour, shadow and depth.
const float BRANCH_DETAIL_BIAS = -.95;

// Each card is one spray, with the stem at v = 1. Its smooth normal describes the whole crown.
// Bend the sides away from the midrib. The normal map adds finer relief until mip filtering takes over.
vec3 branchRelief(vec2 detail, vec2 uv, vec2 dx, vec2 dy) {
    vec2 slope = (uv - .5) * vec2(1.35, 1.0);
    float size = max(dot(dx, dx), dot(dy, dy));
    float relief = mix(5.5, 14.0, smoothstep(.0, .0009, size));
    return vec3(slope + relief * detail, 1.0);
}

// Waxy, translucent young growth is concentrated at the exposed ends. Keep the woody stem matte.
// As a pixel covers more of a spray, broaden the lobe towards the diffuse crown seen on impostors.
void branchSurface(vec2 uv, vec2 dx, vec2 dy, float coverage, float transmission,
                   inout vec3 pigment, inout float roughness) {
    float tip = 1.0 - uv.y;
    float open = clamp(tip + abs(uv.x - .5) * .7, 0.0, 1.0);
    float tissue = smoothstep(.04, .38, transmission);
    vec3 growth = mix(vec3(.55, .76, 1.45), vec3(1.60, 1.55, 1.62), open);
    // The deepest green needles have baked self-shading. Avoid applying the same loss a second time.
    float dense = 1.0 - smoothstep(.02, .125, pigment.g);
    growth *= mix(vec3(1.0), vec3(2.55, 1.85, 1.28), dense);
    float footprint = max(dot(dx, dx), dot(dy, dy));
    float resolved = 1.0 - smoothstep(.003, .080, footprint);
    // Filtered gaps show light through the exposed ends of overlapping sprays. Keep dense cores cool.
    float edge = (1.0 - smoothstep(.48, .96, coverage)) * open;
    growth *= mix(vec3(.87, .89, .96), vec3(1.56, 1.44, 1.28), edge);
    // The transmission map resolves thin needles and denser tufts inside the same spray.
    // Let the thinner growth catch more light without changing cutout coverage or its mip.
    float thin = smoothstep(.27, .53, transmission);
    growth *= mix(vec3(.48, .65, .84), vec3(1.51, 1.29, 1.24), thin);
    float leaf = tissue * resolved;
    pigment *= mix(vec3(1.0), growth, leaf);
    roughness = mix(1.0, max(.31, roughness - .15 - .08 * open), leaf);
}
