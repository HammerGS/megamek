// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Adjacent triangles share both projections on their edge. The third weight reaches zero
// there. Quarter turns preserve scale and hand the filter an unbroken gradient, even where
// an exposed rock face or a sweep of dust would otherwise give away the source direction.
struct PatchView {
    vec3 uv;
    mat2 turn;
};

struct GroundPatch {
    PatchView a, b, c;
    vec3 weight;
};

PatchView patchUV(vec3 uv, ivec2 cell, bool sand) {
    float bits = biomeHash(cell);
    float direction = fract(64.0 * bits);
    vec2 axis = fract(2.0 * direction) < .5 ? vec2(1, 0) : vec2(0, 1);
    if (direction >= .5) { axis = -axis; }
    // Wind ripples vary in phase and bearing but share a prevailing direction.
    if (sand) { axis = normalize(vec2(1.0, .29 + .15 * (direction - .5))); }
    mat2 turn = mat2(axis, vec2(-axis.y, axis.x));
    return PatchView(vec3(turn * uv.xy + vec2(bits, fract(bits * 4096.0)), uv.z), turn);
}

GroundPatch groundPatch(vec3 uv, bool sand) {
    // Vary the boundaries only. Applying this displacement to the maps stretches round
    // stones into streaks and makes the sampling gradients disagree with their footprint.
    vec2 grain = uv.xy * 6.17;
    vec2 edge = vec2(biomeNoise(grain), biomeNoise(grain + vec2(37, -23))) - .5;
    vec2 grid = mat2(1.0, 0.0, -.57735027, 1.15470054) * (uv.xy * 1.52 + .38 * edge);
    ivec2 cell = ivec2(floor(grid));
    vec2 f = fract(grid);
    float side = 1.0 - f.x - f.y;
    bool upper = side < 0.0;
    vec3 w = vec3(abs(side), upper ? 1.0 - f.yx : f);
    // Keep one projection dominant so blades, gravel and fissures retain their contrast.
    w *= w;
    w *= w;
    w *= w * w;
    return GroundPatch(patchUV(uv, cell + ivec2(upper ? 1 : 0), sand),
          patchUV(uv, cell + ivec2(1, 0), sand), patchUV(uv, cell + ivec2(0, 1), sand), w / dot(w, vec3(1.0)));
}

GroundPatch groundPatch(vec3 uv) { return groundPatch(uv, false); }

vec4 patchSample(texture2DArray image, PatchView p, mat2 grad, bool slopes) {
    vec4 data = textureGrad(sampler2DArray(image, groundFilter), p.uv, p.turn * grad[0], p.turn * grad[1]);
    if (slopes) { data.ba = (data.ba - .5) * p.turn + .5; }
    return data;
}

vec4 patchBlend(texture2DArray image, GroundPatch p, mat2 grad, bool slopes) {
    return patchSample(image, p.a, grad, slopes) * p.weight.x + patchSample(image, p.b, grad, slopes) * p.weight.y
          + patchSample(image, p.c, grad, slopes) * p.weight.z;
}

vec4 patchRead(texture2DArray image, GroundPatch p, mat2 grad) {
    return patchBlend(image, p, grad, false);
}
