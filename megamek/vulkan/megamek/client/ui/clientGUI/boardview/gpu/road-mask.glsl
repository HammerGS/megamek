// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// GpuRoadMaskAtlas stores coverage first. A constant tint costs no additional texels.
// For variable masks the other three cells sit to the right, below, and diagonally across.
vec2 roadCell(float region) {
    int cells = int(-region);
    return vec2(cells >> 12, cells & 4095) / vec2(textureSize(u_mask, 0).xy);
}

float roadAcross(vec3 at, float region) {
    return region >= 0.0 ? float(int(region) & 255) / 255.0
          : textureLod(u_mask, at + vec3(roadCell(region), 0.0), 0.0).r;
}

vec4 roadMask(vec3 at, float region) {
    float coverage = textureLod(u_mask, at, 0.0).r;
    if (region >= 0.0) {
        int rgb = int(region);
        return vec4(vec3(rgb >> 16, (rgb >> 8) & 255, rgb & 255) / 255.0, coverage);
    }
    vec2 cell = roadCell(region);
    return vec4(textureLod(u_mask, at + vec3(cell.x, 0.0, 0.0), 0.0).r,
          textureLod(u_mask, at + vec3(0.0, cell.y, 0.0), 0.0).r,
          textureLod(u_mask, at + vec3(cell, 0.0), 0.0).r, coverage);
}
