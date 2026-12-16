// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
struct Crest {
    vec4 shading;
    float compression;
    vec2 displacement;
};

Crest crest(ivec2 at, int cascade, float texel, float choppiness) {
    vec3 here = oceanSample(cascade, at).xyz; // height, displacement X, displacement Y
    // Fourth-order central differences retain about 93% of a five-texel sinusoid's analytic derivative.
    // The precision tests measure this stencil approximation separately from half-float rounding.
    vec3 dx = (8.0 * (oceanSample(cascade, at + ivec2(1, 0)).xyz - oceanSample(cascade, at - ivec2(1, 0)).xyz)
          - (oceanSample(cascade, at + ivec2(2, 0)).xyz - oceanSample(cascade, at - ivec2(2, 0)).xyz)) / (12.0 * texel);
    vec3 dy = (8.0 * (oceanSample(cascade, at + ivec2(0, 1)).xyz - oceanSample(cascade, at - ivec2(0, 1)).xyz)
          - (oceanSample(cascade, at + ivec2(0, 2)).xyz - oceanSample(cascade, at - ivec2(0, 2)).xyz)) / (12.0 * texel);
    // Tangents of the displaced surface: each rest point moves by the choppy offset and rises by the height.
    vec3 alongX = vec3(1.0 + choppiness * dx.y, choppiness * dx.z, dx.x);
    vec3 alongY = vec3(choppiness * dy.y, 1.0 + choppiness * dy.z, dy.x);
    // Below zero the surface folds over itself: a breaking crest.
    float jacobian = alongX.x * alongY.y - alongX.y * alongY.x;
    vec3 normal = cross(alongX, alongY);
    return Crest(vec4(-normal.xy / max(normal.z, .3), here.x, 0.0), clamp(1.0 - jacobian, 0.0, 1.0),
          here.yz * choppiness);
}
