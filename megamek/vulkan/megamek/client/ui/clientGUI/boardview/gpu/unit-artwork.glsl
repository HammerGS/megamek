// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(std430, binding=14) readonly buffer UnitMaterials { vec4 u_unitMaterials[]; };
layout(binding=8) uniform sampler2DArray u_paint;

vec4 paintLevel(vec2 uv, float layer, ivec2 size, int level) {
    vec2 extent = vec2(max(size >> level, ivec2(1)));
    vec2 texel = clamp(uv * extent, vec2(0.5), extent - 0.5);
    return textureLod(u_paint, vec3(texel / vec2(textureSize(u_paint, level).xy), layer), float(level));
}

// Compute the footprint before mirroring. Each image has its own mip extents, including non-square camo.
vec4 mirroredArtwork(vec2 uv, float layer) {
    ivec2 size = ivec2(u_unitMaterials[int(u_unitMaterials[0].x + layer)].xy);
    vec2 du = dFdx(uv) * vec2(size), dv = dFdy(uv) * vec2(size);
    vec2 mirrored = 1.0 - abs(mod(uv, 2.0) - 1.0);
    int last = findMSB(max(size.x, size.y));
    float lod = min(float(last), 0.5 * log2(max(1.0, max(dot(du, du), dot(dv, dv)))));
    int level = int(lod);
    return mix(paintLevel(mirrored, layer, size, level),
               paintLevel(mirrored, layer, size, min(level + 1, last)), fract(lod));
}
