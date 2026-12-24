// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
float materialBlendWidth() { return .13 + min(.2, pixelMetres * .16); }

// Raised features break through first. Keep both ends of a soft transition exact.
float heightFeather(float share, float layer, float bed) {
    return clamp(share + (layer - bed) * 1.5 * share * (1.0 - share), 0.0, 1.0);
}

// Keep the colour, height and finish of translated top layers on the same pair of samples.
vec2 materialOffset(vec2 cell) {
    return fract(sin(vec2(dot(cell, vec2(127.1, 311.7)), dot(cell, vec2(269.5, 183.3)))) * 43758.5453) * 8.0;
}

void translatedTop(vec2 uv, float variation, out vec2 a, out vec2 b, out float blend) {
    float choice = variation * 8.0, index = floor(choice);
    a = uv + materialOffset(vec2(index, 0.0));
    b = uv + materialOffset(vec2(index + 1.0, 0.0));
    blend = smoothstep(.2, .8, fract(choice));
}

// Competing covers retain their texture rather than becoming a muddy colour crossfade. All channels use the same
// weights; filtering broadens the contact only when its detail becomes subpixel.
vec4 materialWeights(vec4 coverage, vec4 height) {
    vec4 present = step(vec4(.0001), coverage);
    vec4 score = coverage + height * .38 * (4.0 * coverage * (1.0 - coverage)) - (1.0 - present) * 2.0;
    float highest = max(max(score.x, score.y), max(score.z, score.w));
    float width = materialBlendWidth();
    vec4 weights = max(score - highest + width, vec4(0.0)) * present;
    return weights / max(dot(weights, vec4(1.0)), .00001);
}
